package org.bolusai.next.scale

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothStatusCodes
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import org.bolusai.scale.ProzisScale
import org.bolusai.scale.ScaleCodes
import java.util.UUID

/**
 * The Bluetooth side of the scale (ADR 0075), behind a port so the rules and the screen are tested without a radio.
 * Every event is delivered on the main thread, and none after [stop].
 */
internal interface ScaleRadio {
    /** Starts looking for the scale. Returns null when the search began, or the stable code of why it could not. */
    fun start(events: Events): String?

    /** Ends the search or the connection. Nothing is reported for it. */
    fun stop()

    /** Queues an order for the connected scale. */
    fun send(command: String)

    interface Events {
        fun found(deviceName: String)
        fun ready()
        fun payload(payload: ByteArray)
        fun stopped(code: String)

        /** The scale acknowledged [command]. */
        fun commandAccepted(command: String)
        fun commandRejected()
    }
}

/**
 * Android's adapter, with the sequence of bolus_ai's ProzisScaleManager at the audited SHA: search by name, connect
 * over LE, open the Nordic UART service and subscribe to its notifications. It needs Android 12 for the two «nearby
 * devices» permissions, which do not involve location; an older system is reported, not worked around.
 *
 * The radio is used only while the user has asked for the scale: nothing here runs in the background or by itself.
 */
@SuppressLint("MissingPermission") // Checked in start(); a later revocation surfaces as SecurityException, handled.
internal class AndroidProzisRadio(context: Context) : ScaleRadio {
    private val appContext = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val writes = ArrayDeque<String>()

    /** Changes on every start and stop, so a callback of an ended use is dropped. */
    private var use = 0
    private var events: ScaleRadio.Events? = null
    private var scan: ScanCallback? = null
    private var gatt: BluetoothGatt? = null
    private var writer: BluetoothGattCharacteristic? = null
    private var writing = false
    private var inFlight: String? = null
    private var open = false

    override fun start(events: ScaleRadio.Events): String? {
        stop()
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return ScaleCodes.ANDROID_UNSUPPORTED
        if (!permitted(appContext)) return ScaleCodes.PERMISSION_MISSING
        val adapter = appContext.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return ScaleCodes.BLUETOOTH_UNAVAILABLE
        val current = ++use
        return try {
            if (!adapter.isEnabled) return ScaleCodes.BLUETOOTH_OFF
            val scanner = adapter.bluetoothLeScanner ?: return ScaleCodes.BLUETOOTH_OFF
            val callback = object : ScanCallback() {
                override fun onScanResult(callbackType: Int, result: ScanResult) {
                    val name = try { result.device.name } catch (_: SecurityException) { null }
                    if (ProzisScale.named(name)) main.post { connect(current, result.device, name.orEmpty()) }
                }

                override fun onScanFailed(errorCode: Int) { main.post { fail(current, ScaleCodes.SCAN_FAILED) } }
            }
            scanner.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), callback)
            scan = callback
            this.events = events
            main.postDelayed({ if (current == use && scan != null) fail(current, ScaleCodes.NOT_FOUND) },
                ProzisScale.SCAN_TIMEOUT_MS)
            null
        } catch (_: SecurityException) {
            stop()
            ScaleCodes.PERMISSION_MISSING
        }
    }

    override fun stop() {
        use++
        events = null
        release()
    }

    override fun send(command: String) {
        writes.addLast(command)
        drain()
    }

    private fun release() {
        open = false
        writer = null
        writing = false
        inFlight = null
        writes.clear()
        try {
            scan?.let { appContext.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(it) }
        } catch (_: RuntimeException) {
            // Bluetooth went off or the permission was withdrawn: there is no scan left to stop.
        }
        scan = null
        try {
            gatt?.disconnect()
            gatt?.close()
        } catch (_: RuntimeException) {
            // Same: the connection is already gone.
        }
        gatt = null
    }

    private fun fail(current: Int, code: String) {
        if (current != use) return
        val listener = events
        stop()
        listener?.stopped(code)
    }

    private fun connect(current: Int, device: BluetoothDevice, name: String) {
        if (current != use || scan == null) return
        try {
            appContext.getSystemService(BluetoothManager::class.java)?.adapter?.bluetoothLeScanner?.stopScan(scan)
        } catch (_: RuntimeException) {
            // Nothing to stop.
        }
        scan = null
        events?.found(name)
        try {
            gatt = device.connectGatt(appContext, false, callback(current), BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) fail(current, ScaleCodes.CONNECT_FAILED)
        } catch (_: SecurityException) {
            fail(current, ScaleCodes.PERMISSION_MISSING)
        }
    }

    private fun callback(current: Int) = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            main.post {
                if (current != use) return@post
                when {
                    newState == BluetoothProfile.STATE_CONNECTED && status == BluetoothGatt.GATT_SUCCESS ->
                        guarded(current) { if (!gatt.discoverServices()) fail(current, ScaleCodes.CONNECT_FAILED) }
                    newState == BluetoothProfile.STATE_DISCONNECTED ->
                        fail(current, if (open) ScaleCodes.DISCONNECTED else ScaleCodes.CONNECT_FAILED)
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            main.post {
                if (current != use) return@post
                val service = gatt.getService(UUID.fromString(ProzisScale.SERVICE_UUID))
                    ?: return@post fail(current, ScaleCodes.SERVICE_MISSING)
                val write = service.getCharacteristic(UUID.fromString(ProzisScale.WRITE_UUID))
                val notify = service.getCharacteristic(UUID.fromString(ProzisScale.NOTIFY_UUID))
                val descriptor = notify?.getDescriptor(CLIENT_CONFIGURATION)
                if (write == null || notify == null || descriptor == null) return@post fail(current, ScaleCodes.CHANNEL_MISSING)
                writer = write
                guarded(current) {
                    val asked = gatt.setCharacteristicNotification(notify, true) && subscribe(gatt, descriptor)
                    if (!asked) fail(current, ScaleCodes.NOTIFICATIONS_FAILED)
                }
            }
        }

        override fun onDescriptorWrite(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor, status: Int) {
            main.post {
                if (current != use) return@post
                if (status != BluetoothGatt.GATT_SUCCESS) return@post fail(current, ScaleCodes.NOTIFICATIONS_FAILED)
                open = true
                events?.ready()
            }
        }

        @Deprecated("Android 12 delivers the value in the characteristic")
        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) deliver(characteristic.value?.copyOf() ?: return)
        }

        override fun onCharacteristicChanged(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray) {
            deliver(value.copyOf())
        }

        private fun deliver(value: ByteArray) {
            main.post { if (current == use && open) events?.payload(value) }
        }

        override fun onCharacteristicWrite(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
            main.post {
                if (current != use) return@post
                writing = false
                val command = inFlight
                inFlight = null
                if (status != BluetoothGatt.GATT_SUCCESS) events?.commandRejected()
                else if (command != null) events?.commandAccepted(command)
                drain()
            }
        }
    }

    private fun guarded(current: Int, block: () -> Unit) {
        try {
            block()
        } catch (_: SecurityException) {
            fail(current, ScaleCodes.PERMISSION_MISSING)
        }
    }

    private fun subscribe(gatt: BluetoothGatt, descriptor: BluetoothGattDescriptor): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeDescriptor(descriptor, BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE) == BluetoothStatusCodes.SUCCESS
        } else {
            @Suppress("DEPRECATION")
            descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            @Suppress("DEPRECATION")
            gatt.writeDescriptor(descriptor)
        }

    /** One order at a time: the next goes out when the scale has answered the one before. */
    private fun drain() {
        val current = use
        val target = writer
        val link = gatt
        if (!open || target == null || link == null) { writes.clear(); return }
        if (writing) return
        val command = writes.removeFirstOrNull() ?: return
        val bytes = command.toByteArray(Charsets.UTF_8)
        val started = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                link.writeCharacteristic(target, bytes, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
            } else {
                @Suppress("DEPRECATION")
                target.value = bytes
                @Suppress("DEPRECATION")
                link.writeCharacteristic(target)
            }
        } catch (_: SecurityException) {
            return fail(current, ScaleCodes.PERMISSION_MISSING)
        }
        if (started) {
            writing = true
            inFlight = command
        } else {
            events?.commandRejected()
            main.post { if (current == use) drain() }
        }
    }

    companion object {
        private val CLIENT_CONFIGURATION = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")

        /** The permissions the scale needs on Android 12 and later; none before, where it is not supported. */
        val PERMISSIONS: Array<String> = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
        } else emptyArray()

        fun permitted(context: Context): Boolean =
            PERMISSIONS.all { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }
    }
}
