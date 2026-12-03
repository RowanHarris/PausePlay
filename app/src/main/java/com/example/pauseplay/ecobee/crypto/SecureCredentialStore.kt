package com.example.pauseplay.ecobee.crypto

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Log
import com.example.pauseplay.ecobee.model.HomeKitPairingRecord
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

@Serializable
data class EcobeeSecrets(
    val workerToken: String = "",
    val pairing: HomeKitPairingRecord? = null,
)

/**
 * Stores HomeKit Ed25519 keys and the Cloudflare Worker Bearer token in private internal
 * storage encrypted with a hardware-backed AndroidKeyStore AES-256-GCM key.
 */
class SecureCredentialStore(context: Context) {
    private val appContext = context.applicationContext
    private val secretsFile = File(appContext.filesDir, SECRETS_FILE_NAME)
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Synchronized
    fun load(): EcobeeSecrets {
        if (!secretsFile.exists()) return EcobeeSecrets()
        return try {
            val payload = secretsFile.readBytes()
            if (payload.size <= GCM_IV_BYTES) return EcobeeSecrets()
            val iv = payload.copyOfRange(0, GCM_IV_BYTES)
            val ciphertext = payload.copyOfRange(GCM_IV_BYTES, payload.size)

            val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(GCM_TAG_BITS, iv))
            val plaintext = cipher.doFinal(ciphertext)
            json.decodeFromString<EcobeeSecrets>(plaintext.toString(Charsets.UTF_8))
        } catch (e: Exception) {
            Log.e(TAG, "Failed to decrypt stored Ecobee credentials", e)
            EcobeeSecrets()
        }
    }

    @Synchronized
    fun save(secrets: EcobeeSecrets) {
        val plaintext = json.encodeToString(secrets).toByteArray(Charsets.UTF_8)
        val cipher = Cipher.getInstance(AES_GCM_TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext)

        val tempFile = File(appContext.filesDir, "$SECRETS_FILE_NAME.tmp")
        tempFile.writeBytes(iv + ciphertext)
        if (!tempFile.renameTo(secretsFile)) {
            secretsFile.writeBytes(iv + ciphertext)
            tempFile.delete()
        }
    }

    @Synchronized
    fun clear() {
        secretsFile.delete()
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            ANDROID_KEYSTORE,
        )
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT,
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    companion object {
        private const val TAG = "EcobeeCredentials"
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val KEY_ALIAS = "pauseplay_ecobee_secrets_v1"
        private const val AES_GCM_TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_BYTES = 12
        private const val GCM_TAG_BITS = 128
        const val SECRETS_FILE_NAME = "ecobee_secrets.enc"
    }
}
