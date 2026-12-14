package eu.kanade.domain.nox

import android.app.Application
import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.ByteBuffer
import java.security.KeyStore
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

class NoxSiteVault(
    private val app: Application,
) {
    private val prefs by lazy {
        app.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Volatile
    private var cachedSession: NoxVaultSession? = null

    @Synchronized
    fun loadSession(): NoxVaultSession? {
        cachedSession?.let { return it }
        val encoded = prefs.getString(KEY_SESSION, null) ?: return null
        return try {
            val plaintext = decrypt(encoded)
            json.decodeFromString(NoxVaultSession.serializer(), plaintext).also {
                if (it.accessToken.isBlank()) {
                    cachedSession = null
                    return null
                }
                cachedSession = it
            }
        } catch (_: Throwable) {
            // Preserve stored offline queue on transient KeyStore errors instead of wiping everything
            cachedSession = null
            null
        }
    }

    @Synchronized
    fun saveSession(session: NoxVaultSession) {
        val raw = json.encodeToString(session)
        val encrypted = encrypt(raw)
        prefs.edit().putString(KEY_SESSION, encrypted).apply()
        cachedSession = session
    }

    @Synchronized
    fun clearAuthOnly() {
        cachedSession = null
        prefs.edit()
            .remove(KEY_SESSION)
            .apply()
    }

    @Synchronized
    fun clearSession() {
        cachedSession = null
        prefs.edit()
            .remove(KEY_SESSION)
            .remove(KEY_QUEUE)
            .apply()
    }

    @Synchronized
    fun loadSyncQueue(): List<NoxPendingSyncOp> {
        val encoded = prefs.getString(KEY_QUEUE, null) ?: return emptyList()
        return runCatching {
            val plaintext = decrypt(encoded)
            json.decodeFromString<List<NoxPendingSyncOp>>(plaintext)
        }.getOrDefault(emptyList())
    }

    @Synchronized
    fun saveSyncQueue(ops: List<NoxPendingSyncOp>) {
        if (ops.isEmpty()) {
            prefs.edit().remove(KEY_QUEUE).apply()
            return
        }
        runCatching {
            val raw = json.encodeToString(ops.takeLast(120))
            prefs.edit().putString(KEY_QUEUE, encrypt(raw)).apply()
        }
    }

    fun generatePkcePair(): Pair<String, String> {
        val bytes = ByteArray(48)
        SecureRandom().nextBytes(bytes)
        val verifier = Base64.encodeToString(
            bytes,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.encodeToString(
            digest,
            Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING,
        )
        return verifier to challenge
    }

    private fun getOrCreateKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        val existing = keyStore.getKey(KEY_ALIAS, null) as? SecretKey
        if (existing != null) return existing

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

    private fun encrypt(plaintext: String): String {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateKey())
        val iv = cipher.iv
        val ciphertext = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        val packed = ByteBuffer.allocate(4 + iv.size + ciphertext.size)
            .putInt(iv.size)
            .put(iv)
            .put(ciphertext)
            .array()
        return Base64.encodeToString(packed, Base64.NO_WRAP)
    }

    private fun decrypt(encoded: String): String {
        val packed = Base64.decode(encoded, Base64.NO_WRAP)
        val buffer = ByteBuffer.wrap(packed)
        val ivLen = buffer.int
        require(ivLen in 12..32) { "Invalid IV" }
        val iv = ByteArray(ivLen)
        buffer.get(iv)
        val ciphertext = ByteArray(buffer.remaining())
        buffer.get(ciphertext)
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, getOrCreateKey(), GCMParameterSpec(128, iv))
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    companion object {
        private const val ANDROID_KEYSTORE = "AndroidKeyStore"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val KEY_ALIAS = "project_nox_app_site_vault_v1"
        private const val PREFS_NAME = "__PRIVATE_nox_app_site_vault_v1"
        private const val KEY_SESSION = "__PRIVATE_enc_site_session_v1"
        private const val KEY_QUEUE = "__PRIVATE_enc_sync_queue_v1"
    }
}
