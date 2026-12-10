package io.github.jaimepa17.sonoraremix.core

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import java.security.KeyStore
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Generates and stores a 32-byte master key for `music::vault::Vault`, wrapped with an
 * Android Keystore AES-256-GCM key.
 */
object VaultKeyStore {
    private const val ANDROID_KEYSTORE = "AndroidKeyStore"
    private const val KEY_ALIAS = "sonora_vault_wrapping_key"
    private const val PREFS_NAME = "sonora_vault_prefs"
    private const val KEY_CIPHERTEXT = "wrapped_master_key"
    private const val KEY_IV = "wrapped_master_iv"
    private const val MASTER_KEY_BYTES = 32
    private const val GCM_TAG_BITS = 128

    fun getOrCreateMasterKey(context: Context): ByteArray {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val encodedCiphertext = prefs.getString(KEY_CIPHERTEXT, null)
        val encodedIv = prefs.getString(KEY_IV, null)

        val secretKey = getOrCreateWrappingKey()
        if (encodedCiphertext != null && encodedIv != null) {
            runCatching {
                val ciphertext = Base64.decode(encodedCiphertext, Base64.NO_WRAP)
                val iv = Base64.decode(encodedIv, Base64.NO_WRAP)
                val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                cipher.init(Cipher.DECRYPT_MODE, secretKey, GCMParameterSpec(GCM_TAG_BITS, iv))
                val plain = cipher.doFinal(ciphertext)
                if (plain.size == MASTER_KEY_BYTES) {
                    return plain
                }
            }
        }

        val fresh = ByteArray(MASTER_KEY_BYTES).also { SecureRandom().nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, secretKey)
        val wrapped = cipher.doFinal(fresh)
        prefs.edit()
            .putString(KEY_CIPHERTEXT, Base64.encodeToString(wrapped, Base64.NO_WRAP))
            .putString(KEY_IV, Base64.encodeToString(cipher.iv, Base64.NO_WRAP))
            .apply()
        return fresh
    }

    private fun getOrCreateWrappingKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) {
            return existing
        }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        generator.init(spec)
        return generator.generateKey()
    }
}
