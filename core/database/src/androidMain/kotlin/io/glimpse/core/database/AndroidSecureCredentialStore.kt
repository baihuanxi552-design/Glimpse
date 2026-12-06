package io.glimpse.core.database

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.glimpse.core.model.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Android 端加密凭证存储：基于 AndroidKeyStore (AES-256-GCM) 将 Cookie Map 密文落盘到私有目录。
 */
class AndroidSecureCredentialStore(
    context: Context
) : SecureCredentialStore {
    private val storageFile = File(context.filesDir, "glimpse_creds.enc")
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    override suspend fun getCookie(platform: Platform): String? = withContext(Dispatchers.IO) {
        mutex.withLock {
            readMapLocked()[platform.name]
        }
    }

    override suspend fun saveCookie(platform: Platform, cookie: String) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val map = readMapLocked().toMutableMap()
            map[platform.name] = cookie.trim()
            writeMapLocked(map)
        }
    }

    override suspend fun clearCookie(platform: Platform) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val map = readMapLocked().toMutableMap()
            map.remove(platform.name)
            writeMapLocked(map)
        }
    }

    private fun readMapLocked(): Map<String, String> {
        if (!storageFile.exists()) return emptyMap()
        return runCatching {
            val raw = storageFile.readBytes()
            if (raw.size <= GCM_IV_LENGTH) return emptyMap()
            val iv = raw.copyOfRange(0, GCM_IV_LENGTH)
            val cipherBytes = raw.copyOfRange(GCM_IV_LENGTH, raw.size)
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, getOrCreateSecretKey(), GCMParameterSpec(128, iv))
            val plain = cipher.doFinal(cipherBytes).decodeToString()
            json.decodeFromString<Map<String, String>>(plain)
        }.getOrDefault(emptyMap())
    }

    private fun writeMapLocked(map: Map<String, String>) {
        storageFile.parentFile?.mkdirs()
        val plain = json.encodeToString(map).encodeToByteArray()
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, getOrCreateSecretKey())
        val iv = cipher.iv
        val encrypted = cipher.doFinal(plain)
        storageFile.writeBytes(iv + encrypted)
    }

    private fun getOrCreateSecretKey(): SecretKey {
        val keyStore = KeyStore.getInstance(KEYSTORE_PROVIDER).apply { load(null) }
        (keyStore.getKey(KEY_ALIAS, null) as? SecretKey)?.let { return it }

        val keyGenerator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE_PROVIDER)
        val spec = KeyGenParameterSpec.Builder(
            KEY_ALIAS,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
            .build()
        keyGenerator.init(spec)
        return keyGenerator.generateKey()
    }

    private companion object {
        const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        const val KEY_ALIAS = "glimpse_cookie_aes_key_v1"
        const val GCM_IV_LENGTH = 12
    }
}
