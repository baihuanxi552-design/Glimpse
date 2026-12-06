package io.glimpse.core.database

import io.glimpse.core.model.Platform
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.SecureRandom
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

/**
 * Windows 桌面端加密凭证存储：
 * 使用本机机器+用户上下文 PBKDF2WithHmacSHA256 派生 256-bit 密钥 + AES-GCM 加密后落盘，
 * 确保磁盘上不出现任何明文 Cookie。
 */
class DesktopSecureCredentialStore(
    private val storageFile: File = File(System.getProperty("user.home"), ".glimpse/creds.enc")
) : SecureCredentialStore {
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val random = SecureRandom()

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
            cipher.init(Cipher.DECRYPT_MODE, deriveLocalSecretKey(), GCMParameterSpec(128, iv))
            val plain = cipher.doFinal(cipherBytes).decodeToString()
            json.decodeFromString<Map<String, String>>(plain)
        }.getOrDefault(emptyMap())
    }

    private fun writeMapLocked(map: Map<String, String>) {
        storageFile.parentFile?.mkdirs()
        val plain = json.encodeToString(map).encodeToByteArray()
        val iv = ByteArray(GCM_IV_LENGTH).also { random.nextBytes(it) }
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, deriveLocalSecretKey(), GCMParameterSpec(128, iv))
        val encrypted = cipher.doFinal(plain)
        storageFile.writeBytes(iv + encrypted)
    }

    private fun deriveLocalSecretKey(): SecretKey {
        val seedText = listOf(
            System.getProperty("user.name").orEmpty(),
            System.getProperty("user.home").orEmpty(),
            System.getenv("COMPUTERNAME").orEmpty(),
            "glimpse-desktop-credential-v1"
        ).joinToString("|")
        val salt = "glimpse_aes_gcm_salt_2026".encodeToByteArray()
        val factory = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
        val spec = PBEKeySpec(seedText.toCharArray(), salt, 65_536, 256)
        val raw = factory.generateSecret(spec).encoded
        return SecretKeySpec(raw, "AES")
    }

    private companion object {
        const val GCM_IV_LENGTH = 12
    }
}
