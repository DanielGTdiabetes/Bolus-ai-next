package org.bolusai.next.mealphoto

import android.annotation.SuppressLint
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import org.bolusai.mealphoto.ApiKey
import org.bolusai.mealphoto.EstimateProvider
import org.bolusai.mealphoto.KeyChange
import org.bolusai.mealphoto.KeyRead
import org.bolusai.mealphoto.PhotoSettings
import org.bolusai.mealphoto.PhotoSettingsChange
import org.bolusai.mealphoto.PhotoSettingsRead
import org.bolusai.mealphoto.PhotoSettingsStore
import org.bolusai.mealphoto.ProviderEntry
import java.security.GeneralSecurityException
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The settings of the photo estimate on the phone (ADR 0062). Provider, models and addresses are plain private
 * preferences; each API key is encrypted with AES-GCM under a key of the Android Keystore that never leaves it. The
 * preferences are excluded from backup and device transfer like all the app's data, and a copy of them would be
 * useless elsewhere: the Keystore key is not exported. Nothing here logs, and no failure carries a key.
 *
 * The last four characters of a saved key are decrypted on reading, for the form; they are not stored in clear.
 */
internal class KeystorePhotoSettingsStore(context: Context) : PhotoSettingsStore {
    private val preferences = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun read(): PhotoSettingsRead = try {
        val selected = EstimateProvider.parse(preferences.getString(SELECTED, null)) ?: PhotoSettings.DEFAULT_PROVIDER
        PhotoSettingsRead.Loaded(PhotoSettings(selected, EstimateProvider.entries.associateWith { provider ->
            val key = (key(provider) as? KeyRead.Present)?.key
            ProviderEntry(preferences.getString(MODEL + provider.code, null), preferences.getString(BASE_URL + provider.code, null),
                preferences.contains(KEY + provider.code), key?.lastFour)
        }))
    } catch (_: ClassCastException) {
        PhotoSettingsRead.Failed(UNREADABLE)
    }

    override fun key(provider: EstimateProvider): KeyRead {
        val stored = preferences.getString(KEY + provider.code, null) ?: return KeyRead.Absent
        return try {
            val bytes = Base64.decode(stored, Base64.NO_WRAP)
            val cipher = Cipher.getInstance(TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, secret(create = false) ?: return KeyRead.Failed(KEYSTORE),
                GCMParameterSpec(TAG_BITS, bytes, 0, IV_BYTES))
            val plain = cipher.doFinal(bytes, IV_BYTES, bytes.size - IV_BYTES).toString(Charsets.UTF_8)
            if (plain.isBlank()) KeyRead.Failed(KEYSTORE) else KeyRead.Present(ApiKey(plain))
        } catch (_: GeneralSecurityException) {
            KeyRead.Failed(KEYSTORE)
        } catch (_: IllegalArgumentException) {
            KeyRead.Failed(KEYSTORE)
        }
    }

    /** One commit for the whole form; keys are encrypted first, so a Keystore failure stores nothing. */
    @SuppressLint("UseKtx") // The KTX form drops the result of commit(); a save that did not happen must say so.
    override fun save(change: PhotoSettingsChange): Boolean {
        val encrypted = try {
            change.providers.mapNotNull { (provider, values) ->
                (values.key as? KeyChange.Replace)?.let { provider to encrypt(it.key) }
            }.toMap()
        } catch (_: GeneralSecurityException) {
            return false
        }
        val editor = preferences.edit().putString(SELECTED, change.selected.code)
        change.providers.forEach { (provider, values) ->
            fun put(name: String, value: String?) {
                if (value == null) editor.remove(name + provider.code) else editor.putString(name + provider.code, value)
            }
            put(MODEL, values.model)
            put(BASE_URL, values.baseUrl)
            when (values.key) {
                KeyChange.Keep -> Unit
                is KeyChange.Replace -> put(KEY, encrypted.getValue(provider))
                KeyChange.Remove -> put(KEY, null)
            }
        }
        return editor.commit()
    }

    private fun encrypt(key: ApiKey): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, secret(create = true))
        val iv = cipher.iv
        check(iv.size == IV_BYTES) { "photo.store.iv" }
        return Base64.encodeToString(iv + cipher.doFinal(key.value.toByteArray(Charsets.UTF_8)), Base64.NO_WRAP)
    }

    private fun secret(create: Boolean): SecretKey? {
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
        const val FILE = "meal-photo"
        const val SELECTED = "selected"
        const val MODEL = "model."
        const val BASE_URL = "base_url."
        const val KEY = "key."
        const val ALIAS = "meal-photo-api-keys"
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_BYTES = 12
        const val TAG_BITS = 128
        const val KEY_BITS = 256
        const val UNREADABLE = "photo.store.unreadable"
        const val KEYSTORE = "photo.store.keystore"
    }
}
