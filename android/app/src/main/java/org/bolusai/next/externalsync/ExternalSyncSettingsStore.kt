package org.bolusai.next.externalsync

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.bolusai.externalsync.ExternalSyncCodes
import org.bolusai.externalsync.ExternalSyncSettings
import org.bolusai.externalsync.NightscoutAddress
import org.bolusai.externalsync.WriteSwitch
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * What Ajustes shows of the stored settings: the switches, the address and whether a secret is saved (never the secret).
 * [restorePending] says a restore of a copy began and its outbox was not made safe yet: every switch then reads off.
 */
internal data class StoredExternalSettings(val settings: ExternalSyncSettings, val address: String?, val secretSaved: Boolean,
                                           val restorePending: Boolean = false)

internal sealed interface ExternalSettingsRead {
    data class Loaded(val stored: StoredExternalSettings) : ExternalSettingsRead
    data class Failed(val code: String) : ExternalSettingsRead
}

/** The address and secret the outbox sends with, or why there are none. */
internal sealed interface NightscoutCredentials {
    data class Present(val address: NightscoutAddress, val secret: String) : NightscoutCredentials {
        /** Never prints the secret (ADR 0092). */
        override fun toString(): String = "Present(address=$address, secret=<hidden>)"
    }
    data object Absent : NightscoutCredentials
    data class Failed(val code: String) : NightscoutCredentials
}

/** A change of the secret in the form: keep the saved one, replace it, or remove it. */
internal sealed interface SecretChange {
    data object Keep : SecretChange
    data class Replace(val secret: String) : SecretChange {
        /** Never prints the secret (ADR 0092). */
        override fun toString(): String = "Replace(secret=<hidden>)"
    }
    data object Remove : SecretChange
}

/**
 * The settings of the external writes (ADR 0092). Every switch is off until the user turns it on and saves: turning it
 * on stores the instant, and only entries at or after it are sent on their own. The secret is write-only: it is
 * never shown again, never logged, never in the backup or the export of «Estado».
 */
internal interface ExternalSettingsStore {
    fun read(): ExternalSettingsRead
    fun credentials(): NightscoutCredentials

    /** Saves the Nightscout form; null when stored, else a stable code. */
    fun saveNightscout(address: String?, secret: SecretChange, treatments: Boolean, glucose: Boolean, nowEpochMs: Long): String?

    /** Saves the Dexcom form; null when stored, else a stable code. */
    fun saveDexcom(dexcom: Boolean, rapid: Boolean, basal: Boolean, carbs: Boolean, nowEpochMs: Long): String?

    /**
     * A restore of a copy is about to replace the outbox (ADR 0092): from now every switch reads off until
     * [clearRestore]. Null when stored; a restore must not start otherwise.
     */
    fun markRestore(): String?

    /** The restore replaced nothing: the mark goes and the switches are as they were. */
    fun cancelRestore(): String?

    /** Every switch off and its instant forgotten, as on a new phone; the mark stays until [clearRestore]. */
    fun switchAllOff(): String?

    /** The restored outbox was made safe: the mark goes (the switches stay off until the user turns them on). */
    fun clearRestore(): String?
}

internal object ExternalSettingsCodes {
    const val UNREADABLE = "external_sync.settings.unreadable"
    const val KEYSTORE = "external_sync.settings.keystore"
    const val NOT_STORED = "external_sync.settings.not_stored"
    const val ADDRESS_INVALID = ExternalSyncCodes.NS_URL_INVALID
    /** A Nightscout switch cannot be saved on without an address and a secret. */
    const val NEEDS_ADDRESS_AND_SECRET = "external_sync.settings.needs_address_and_secret"
}

/** The pure rules of a save, shared by the device store and the one tests use. */
internal object ExternalSettingsRules {
    fun nightscoutError(address: String?, secretSavedAfter: Boolean, treatments: Boolean, glucose: Boolean): String? {
        if (address != null && NightscoutAddress.parse(address) == null) return ExternalSettingsCodes.ADDRESS_INVALID
        if ((treatments || glucose) && (address == null || !secretSavedAfter)) return ExternalSettingsCodes.NEEDS_ADDRESS_AND_SECRET
        return null
    }

    /** Normalises a typed address: blank is none, otherwise the parsed text. */
    fun address(typed: String?): String? = typed?.trim()?.takeIf { it.isNotEmpty() }

    /** The settings as read while a restore is pending: every switch off, the rest as stored. */
    fun whileRestoring(stored: StoredExternalSettings): StoredExternalSettings = if (!stored.restorePending) stored
    else stored.copy(settings = ExternalSyncSettings(nightscoutConfigured = stored.settings.nightscoutConfigured))
}

/** The stored values of the settings file, as plain keys; [ExternalSettingsFile] reads them without Android. */
internal interface ExternalSettingsValues {
    fun has(key: String): Boolean
    fun flag(key: String): Boolean
    fun instant(key: String): Long
    fun text(key: String): String?
}

/**
 * How the settings file is read (ADR 0092): a switch is on only when it says on *and* has its instant; anything else,
 * a missing file included, is off. Every write is off by default.
 */
internal object ExternalSettingsFile {
    const val ON = "on."
    const val SINCE = "since."
    const val DEXCOM = "dexcom"
    const val DEXCOM_RAPID = "dexcom_rapid"
    const val DEXCOM_BASAL = "dexcom_basal"
    const val DEXCOM_CARBS = "dexcom_carbs"
    const val NS_TREATMENTS = "nightscout_treatments"
    const val NS_GLUCOSE = "nightscout_glucose"
    val SWITCHES = listOf(DEXCOM, DEXCOM_RAPID, DEXCOM_BASAL, DEXCOM_CARBS, NS_TREATMENTS, NS_GLUCOSE)
    const val ADDRESS = "nightscout_address"
    const val SECRET = "nightscout_secret"
    /** Set before a restore replaces the outbox; removed once the restored outbox was made safe. */
    const val RESTORE_PENDING = "restore_pending"

    fun switch(values: ExternalSettingsValues, name: String): WriteSwitch {
        val since = if (values.has(SINCE + name)) values.instant(SINCE + name) else null
        return if (values.flag(ON + name) && since != null) WriteSwitch(true, since) else WriteSwitch.OFF
    }

    fun read(values: ExternalSettingsValues): StoredExternalSettings {
        val address = values.text(ADDRESS)
        val secretSaved = values.has(SECRET)
        return ExternalSettingsRules.whileRestoring(StoredExternalSettings(ExternalSyncSettings(
            dexcom = switch(values, DEXCOM), dexcomRapid = switch(values, DEXCOM_RAPID),
            dexcomBasal = switch(values, DEXCOM_BASAL), dexcomCarbs = switch(values, DEXCOM_CARBS),
            nightscoutTreatments = switch(values, NS_TREATMENTS), nightscoutGlucose = switch(values, NS_GLUCOSE),
            nightscoutConfigured = address?.let(NightscoutAddress::parse) != null && secretSaved), address, secretSaved,
            values.flag(RESTORE_PENDING)))
    }
}

/** Settings that forget: used during instrumentation when no store was injected, and by JVM tests. */
internal class VolatileExternalSettingsStore(
    private var stored: StoredExternalSettings = StoredExternalSettings(ExternalSyncSettings.DEFAULT, null, false),
    private var secret: String? = null,
) : ExternalSettingsStore {
    /** Test seam: the code every write answers, to simulate a store that cannot save. */
    @Volatile var failWrites: String? = null

    override fun read(): ExternalSettingsRead = ExternalSettingsRead.Loaded(ExternalSettingsRules.whileRestoring(stored))

    override fun markRestore(): String? = failWrites ?: null.also { stored = stored.copy(restorePending = true) }
    override fun cancelRestore(): String? = failWrites ?: null.also { stored = stored.copy(restorePending = false) }
    override fun clearRestore(): String? = cancelRestore()
    override fun switchAllOff(): String? = failWrites ?: null.also {
        stored = stored.copy(settings = ExternalSyncSettings(nightscoutConfigured = stored.settings.nightscoutConfigured))
    }

    override fun toString(): String = "VolatileExternalSettingsStore(secret=<hidden>)"

    override fun credentials(): NightscoutCredentials {
        val address = stored.address?.let(NightscoutAddress::parse) ?: return NightscoutCredentials.Absent
        return NightscoutCredentials.Present(address, secret ?: return NightscoutCredentials.Absent)
    }

    override fun saveNightscout(address: String?, secret: SecretChange, treatments: Boolean, glucose: Boolean, nowEpochMs: Long): String? {
        if (stored.restorePending) return ExternalSyncCodes.RESTORE_PENDING
        val newSecret = when (secret) {
            SecretChange.Keep -> this.secret
            is SecretChange.Replace -> secret.secret
            SecretChange.Remove -> null
        }
        ExternalSettingsRules.nightscoutError(address, newSecret != null, treatments, glucose)?.let { return it }
        this.secret = newSecret
        val settings = stored.settings
        stored = stored.copy(settings = settings.copy(
            nightscoutTreatments = settings.nightscoutTreatments.saved(treatments, nowEpochMs),
            nightscoutGlucose = settings.nightscoutGlucose.saved(glucose, nowEpochMs),
            nightscoutConfigured = address != null && newSecret != null), address = address, secretSaved = newSecret != null)
        return null
    }

    override fun saveDexcom(dexcom: Boolean, rapid: Boolean, basal: Boolean, carbs: Boolean, nowEpochMs: Long): String? {
        if (stored.restorePending) return ExternalSyncCodes.RESTORE_PENDING
        val settings = stored.settings
        stored = stored.copy(settings = settings.copy(dexcom = settings.dexcom.saved(dexcom, nowEpochMs),
            dexcomRapid = settings.dexcomRapid.saved(rapid, nowEpochMs), dexcomBasal = settings.dexcomBasal.saved(basal, nowEpochMs),
            dexcomCarbs = settings.dexcomCarbs.saved(carbs, nowEpochMs)))
        return null
    }
}

/**
 * Device store: private preferences for the switches, their instants and the address; the secret encrypted with
 * AES-GCM under a key of the Android Keystore that never leaves it, as the photo keys are (ADR 0062). The file is left
 * out of the backup (ADR 0070): a restored phone starts with every write off, so two phones never write at once.
 */
internal class KeystoreExternalSettingsStore(context: Context) : ExternalSettingsStore {
    private val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    private val values = object : ExternalSettingsValues {
        override fun has(key: String) = preferences.contains(key)
        override fun flag(key: String) = preferences.getBoolean(key, false)
        override fun instant(key: String) = preferences.getLong(key, 0L)
        override fun text(key: String): String? = preferences.getString(key, null)
    }

    private fun SharedPreferences.switch(name: String): WriteSwitch = ExternalSettingsFile.switch(values, name)

    override fun read(): ExternalSettingsRead = try {
        ExternalSettingsRead.Loaded(ExternalSettingsFile.read(values))
    } catch (_: ClassCastException) {
        ExternalSettingsRead.Failed(ExternalSettingsCodes.UNREADABLE)
    }

    private fun restorePending(): Boolean = try {
        preferences.getBoolean(RESTORE_PENDING, false)
    } catch (_: ClassCastException) {
        true
    }

    @SuppressLint("UseKtx")
    private fun commit(change: SharedPreferences.Editor.() -> Unit): String? =
        if (preferences.edit().apply(change).commit()) null else ExternalSettingsCodes.NOT_STORED

    override fun markRestore(): String? = commit { putBoolean(RESTORE_PENDING, true) }
    override fun cancelRestore(): String? = commit { remove(RESTORE_PENDING) }
    override fun clearRestore(): String? = commit { remove(RESTORE_PENDING) }
    override fun switchAllOff(): String? = commit {
        ExternalSettingsFile.SWITCHES.forEach { name -> putBoolean(ON + name, false); remove(SINCE + name) }
    }

    override fun credentials(): NightscoutCredentials {
        val address = try {
            preferences.getString(ADDRESS, null)?.let(NightscoutAddress::parse)
        } catch (_: ClassCastException) {
            return NightscoutCredentials.Failed(ExternalSettingsCodes.UNREADABLE)
        } ?: return NightscoutCredentials.Absent
        val stored = preferences.getString(SECRET, null) ?: return NightscoutCredentials.Absent
        return try {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, key(create = false) ?: return NightscoutCredentials.Failed(ExternalSettingsCodes.KEYSTORE),
                GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            val plain = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).toString(Charsets.UTF_8)
            if (plain.isEmpty()) NightscoutCredentials.Failed(ExternalSettingsCodes.KEYSTORE)
            else NightscoutCredentials.Present(address, plain)
        } catch (_: GeneralSecurityException) {
            NightscoutCredentials.Failed(ExternalSettingsCodes.KEYSTORE)
        } catch (_: IllegalArgumentException) {
            NightscoutCredentials.Failed(ExternalSettingsCodes.KEYSTORE)
        }
    }

    /** One commit for the whole form; the secret is encrypted first, so a Keystore failure stores nothing. */
    @SuppressLint("UseKtx") // The KTX form drops the result of commit(); a save that did not happen must say so.
    override fun saveNightscout(address: String?, secret: SecretChange, treatments: Boolean, glucose: Boolean, nowEpochMs: Long): String? {
        val secretAfter = when (secret) {
            SecretChange.Keep -> preferences.contains(SECRET)
            is SecretChange.Replace -> secret.secret.isNotEmpty()
            SecretChange.Remove -> false
        }
        if (restorePending()) return ExternalSyncCodes.RESTORE_PENDING
        ExternalSettingsRules.nightscoutError(address, secretAfter, treatments, glucose)?.let { return it }
        val encrypted = try {
            (secret as? SecretChange.Replace)?.let { encrypt(it.secret) }
        } catch (_: GeneralSecurityException) {
            return ExternalSettingsCodes.KEYSTORE
        }
        val editor = preferences.edit()
        if (address == null) editor.remove(ADDRESS) else editor.putString(ADDRESS, address)
        when (secret) {
            SecretChange.Keep -> Unit
            is SecretChange.Replace -> editor.putString(SECRET, encrypted)
            SecretChange.Remove -> editor.remove(SECRET)
        }
        editor.switch(NS_TREATMENTS, preferences.switch(NS_TREATMENTS).saved(treatments, nowEpochMs))
        editor.switch(NS_GLUCOSE, preferences.switch(NS_GLUCOSE).saved(glucose, nowEpochMs))
        return if (editor.commit()) null else ExternalSettingsCodes.NOT_STORED
    }

    @SuppressLint("UseKtx")
    override fun saveDexcom(dexcom: Boolean, rapid: Boolean, basal: Boolean, carbs: Boolean, nowEpochMs: Long): String? {
        if (restorePending()) return ExternalSyncCodes.RESTORE_PENDING
        val editor = preferences.edit()
        editor.switch(DEXCOM, preferences.switch(DEXCOM).saved(dexcom, nowEpochMs))
        editor.switch(DEXCOM_RAPID, preferences.switch(DEXCOM_RAPID).saved(rapid, nowEpochMs))
        editor.switch(DEXCOM_BASAL, preferences.switch(DEXCOM_BASAL).saved(basal, nowEpochMs))
        editor.switch(DEXCOM_CARBS, preferences.switch(DEXCOM_CARBS).saved(carbs, nowEpochMs))
        return if (editor.commit()) null else ExternalSettingsCodes.NOT_STORED
    }

    private fun SharedPreferences.Editor.switch(name: String, value: WriteSwitch) {
        putBoolean(ON + name, value.on)
        val since = value.sinceEpochMs
        if (since == null) remove(SINCE + name) else putLong(SINCE + name, since)
    }

    private fun encrypt(secret: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key(create = true))
        val iv = cipher.iv
        if (iv.size != IV_BYTES) throw GeneralSecurityException("external_sync.settings.iv")
        return Base64.encodeToString(iv + cipher.doFinal(secret.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun key(create: Boolean): SecretKey? {
        val store = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (store.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        if (!create) return null
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER).run {
            init(KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(KEY_BITS)
                .build())
            generateKey()
        }
    }

    internal companion object {
        /** Read by the backup registry (ADR 0070), which leaves this file out of the copy. */
        const val FILE = "external-sync"
        const val ON = ExternalSettingsFile.ON
        const val SINCE = ExternalSettingsFile.SINCE
        const val DEXCOM = ExternalSettingsFile.DEXCOM
        const val DEXCOM_RAPID = ExternalSettingsFile.DEXCOM_RAPID
        const val DEXCOM_BASAL = ExternalSettingsFile.DEXCOM_BASAL
        const val DEXCOM_CARBS = ExternalSettingsFile.DEXCOM_CARBS
        const val NS_TREATMENTS = ExternalSettingsFile.NS_TREATMENTS
        const val NS_GLUCOSE = ExternalSettingsFile.NS_GLUCOSE
        const val ADDRESS = ExternalSettingsFile.ADDRESS
        const val SECRET = ExternalSettingsFile.SECRET
        const val RESTORE_PENDING = ExternalSettingsFile.RESTORE_PENDING
        const val ALIAS = "external-sync-nightscout-secret"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val KEY_BITS = 256
    }
}
