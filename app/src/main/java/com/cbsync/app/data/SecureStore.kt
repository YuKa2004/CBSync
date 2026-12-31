package com.cbsync.app.data

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.flow.first

private val Context.secureDataStore: DataStore<Preferences> by preferencesDataStore(name = "cbsync_secure")

/**
 * Encrypted DataStore backed by an Android Keystore AES-256-GCM master key.
 * Only ciphertext (IV + ciphertext, base64) is written to disk. The bike AES key never appears in logs.
 */
class SecureStore(private val context: Context) {
    private val bikeKeyPref = stringPreferencesKey("bike_aes_key_enc")
    private val lastDevicePref = stringPreferencesKey("last_device_address")

    suspend fun saveBikeKey(key: ByteArray) {
        require(key.size == 16) { "Bike AES key must be 16 bytes" }
        val encoded = encrypt(key)
        context.secureDataStore.edit { it[bikeKeyPref] = encoded }
    }

    suspend fun loadBikeKey(): ByteArray? {
        val encoded = context.secureDataStore.data.first()[bikeKeyPref] ?: return null
        return runCatching { decrypt(encoded) }.getOrNull()
    }

    suspend fun hasBikeKey(): Boolean = context.secureDataStore.data.first()[bikeKeyPref] != null

    suspend fun clearBikeKey() {
        context.secureDataStore.edit { it.remove(bikeKeyPref) }
    }

    suspend fun saveLastDeviceAddress(address: String) {
        context.secureDataStore.edit { it[lastDevicePref] = address }
    }

    suspend fun loadLastDeviceAddress(): String? =
        context.secureDataStore.data.first()[lastDevicePref]

    suspend fun clearAll() {
        context.secureDataStore.edit { it.clear() }
    }

    private fun getOrCreateMasterKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        val existing = keyStore.getEntry(MASTER_KEY_ALIAS, null) as? KeyStore.SecretKeyEntry
        if (existing != null) return existing.secretKey

        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            MASTER_KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .setRandomizedEncryptionRequired(true)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }

    private fun encrypt(plaintext: ByteArray): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateMasterKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)
        val packed = ByteArray(1 + iv.size + ciphertext.size)
        packed[0] = iv.size.toByte()
        System.arraycopy(iv, 0, packed, 1, iv.size)
        System.arraycopy(ciphertext, 0, packed, 1 + iv.size, ciphertext.size)
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): ByteArray {
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        require(packed.size > 2) { "Malformed encrypted value" }
        val ivSize = packed[0].toInt() and 0xFF
        require(ivSize in 1..32 && packed.size > 1 + ivSize) { "Malformed IV" }
        val iv = packed.copyOfRange(1, 1 + ivSize)
        val ciphertext = packed.copyOfRange(1 + ivSize, packed.size)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateMasterKey(), GCMParameterSpec(128, iv))
        return cipher.doFinal(ciphertext)
    }

    companion object {
        private const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        private const val MASTER_KEY_ALIAS = "cbsync_master_key_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
    }
}
