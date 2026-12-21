package com.pengtou.badgelite.data.ai

import android.content.Context
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import com.pengtou.badgelite.protocol.AiServiceConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.StandardOpenOption
import java.security.KeyStore
import java.security.KeyStoreException
import java.util.concurrent.atomic.AtomicLong
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

internal interface VaultKeyProvider {
    fun getKey(): SecretKey?
    fun getOrCreateKey(): SecretKey
    fun deleteKey()
}

internal class AndroidKeyStoreKeyProvider(
    private val alias: String = AiVaultStore.KEY_ALIAS
) : VaultKeyProvider {
    override fun getKey(): SecretKey? {
        val keyStore = KeyStore.getInstance(AiVaultStore.KEYSTORE_PROVIDER).apply { load(null) }
        return keyStore.getKey(alias, null) as? SecretKey
    }

    override fun getOrCreateKey(): SecretKey {
        getKey()?.let { return it }
        val keyGenerator = KeyGenerator.getInstance(
            KeyProperties.KEY_ALGORITHM_AES,
            AiVaultStore.KEYSTORE_PROVIDER
        )
        val builder = KeyGenParameterSpec.Builder(
            alias,
            KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
        )
            .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
            .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
            .setKeySize(256)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            builder.setUnlockedDeviceRequired(true)
        }
        keyGenerator.init(builder.build())
        return keyGenerator.generateKey()
    }

    override fun deleteKey() {
        val keyStore = KeyStore.getInstance(AiVaultStore.KEYSTORE_PROVIDER).apply { load(null) }
        if (keyStore.containsAlias(alias)) {
            keyStore.deleteEntry(alias)
        }
    }
}

/**
 * Hardware-backed encrypted credential storage for AI image service config,
 * mirroring HarmonyOS AiVault.ets (AssetStoreKit `badge.ai.v1`, `DEVICE_UNLOCKED`).
 *
 * Ciphertext layout on disk: `[iv (12 bytes) || aes-256-gcm ciphertext + 128-bit auth tag]`.
 */
class AiVaultStore internal constructor(
    private val filesDir: File,
    private val keyProvider: VaultKeyProvider
) {
    constructor(context: Context) : this(
        filesDir = context.applicationContext.filesDir,
        keyProvider = AndroidKeyStoreKeyProvider(KEY_ALIAS)
    )

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun readService(): AiServiceConfig? = mutex.withLock {
        withContext(Dispatchers.IO) {
            try {
                val vaultFile = File(filesDir, VAULT_FILENAME)
                val vaultPath = vaultFile.toPath()
                if (!Files.exists(vaultPath, LinkOption.NOFOLLOW_LINKS)) {
                    return@withContext null
                }
                if (Files.isSymbolicLink(vaultPath) || !vaultFile.isFile) {
                    throw IOException("Invalid vault file")
                }
                val fileLength = vaultFile.length()
                if (fileLength <= MIN_ENCRYPTED_BYTES.toLong() || fileLength > MAX_VAULT_BYTES.toLong()) {
                    throw IOException("Invalid vault size: $fileLength")
                }
                val raw = vaultFile.readBytes()
                if (raw.size <= MIN_ENCRYPTED_BYTES || raw.size > MAX_VAULT_BYTES) {
                    throw IOException("Invalid vault byte length: ${raw.size}")
                }
                currentCoroutineContext().ensureActive()

                val key = keyProvider.getKey() ?: throw KeyStoreException("Missing vault key")
                val iv = raw.copyOfRange(0, IV_LEN)
                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, iv))
                val plaintext = cipher.doFinal(raw, IV_LEN, raw.size - IV_LEN)
                try {
                    currentCoroutineContext().ensureActive()
                    json.decodeFromString(
                        AiServiceConfig.serializer(),
                        plaintext.toString(Charsets.UTF_8)
                    )
                } finally {
                    plaintext.fill(0)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw IllegalStateException("安全存储不可用", e)
            }
        }
    }

    suspend fun storeService(config: AiServiceConfig): Unit = mutex.withLock {
        withContext(Dispatchers.IO) {
            var temp: File? = null
            try {
                if (!filesDir.exists() && !filesDir.mkdirs() && !filesDir.isDirectory) {
                    throw IOException("Cannot create filesDir")
                }
                val target = File(filesDir, VAULT_FILENAME)
                val targetPath = target.toPath()
                if (Files.isSymbolicLink(targetPath)) {
                    throw IOException("Refusing to write vault to symbolic link")
                }

                val key = keyProvider.getOrCreateKey()
                val plaintext = json.encodeToString(AiServiceConfig.serializer(), config)
                    .toByteArray(Charsets.UTF_8)
                val payload: ByteArray
                try {
                    val cipher = Cipher.getInstance(TRANSFORMATION)
                    cipher.init(Cipher.ENCRYPT_MODE, key)
                    val iv = cipher.iv
                    if (iv == null || iv.size != IV_LEN) {
                        throw IllegalStateException("Unexpected GCM IV length: ${iv?.size}")
                    }
                    val ciphertext = cipher.doFinal(plaintext)
                    if (ciphertext.size != plaintext.size + TAG_BYTES) {
                        throw IllegalStateException("Unexpected GCM tag length")
                    }
                    val totalBytes = IV_LEN + ciphertext.size
                    if (totalBytes > MAX_VAULT_BYTES) {
                        throw IOException("Vault payload exceeds $MAX_VAULT_BYTES bytes")
                    }
                    payload = ByteArray(totalBytes)
                    System.arraycopy(iv, 0, payload, 0, IV_LEN)
                    System.arraycopy(ciphertext, 0, payload, IV_LEN, ciphertext.size)
                } finally {
                    plaintext.fill(0)
                }

                val tmpFile = File(
                    filesDir,
                    "$VAULT_FILENAME.${System.nanoTime()}_${tempSeq.incrementAndGet()}.tmp"
                )
                FileChannel.open(
                    tmpFile.toPath(),
                    StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE
                ).use { channel ->
                    temp = tmpFile
                    val buffer = ByteBuffer.wrap(payload)
                    while (buffer.hasRemaining()) {
                        channel.write(buffer)
                    }
                    channel.force(true)
                }
                currentCoroutineContext().ensureActive()
                if (!tmpFile.renameTo(target)) {
                    Files.move(tmpFile.toPath(), targetPath, StandardCopyOption.REPLACE_EXISTING)
                }
                temp = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                throw IllegalStateException("安全存储写入失败，请解锁后重试", e)
            } finally {
                temp?.let { runCatching { it.delete() } }
            }
        }
    }

    suspend fun forgetService(): Unit = mutex.withLock {
        withContext(Dispatchers.IO) {
            var fileError: Exception? = null
            val vaultPath = File(filesDir, VAULT_FILENAME).toPath()
            try {
                Files.deleteIfExists(vaultPath)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                fileError = e
            }

            // Crypto-erase semantics: always attempt to delete the Keystore key even when
            // deleting the vault file fails, so any leftover ciphertext becomes undecryptable.
            try {
                keyProvider.deleteKey()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Ignore keystore errors cleanly when forgetting credentials.
            }

            if (fileError != null) {
                throw IllegalStateException("未能清除配置", fileError)
            }
        }
    }

    companion object {
        internal const val KEYSTORE_PROVIDER = "AndroidKeyStore"
        internal const val KEY_ALIAS = "badge.ai.v1"
        internal const val VAULT_FILENAME = "badge_ai_vault_v1.bin"
        internal const val TRANSFORMATION = "AES/GCM/NoPadding"
        internal const val IV_LEN = 12
        internal const val TAG_BITS = 128

        private const val TAG_BYTES = TAG_BITS / 8
        private const val MIN_ENCRYPTED_BYTES = IV_LEN + TAG_BYTES
        private const val MAX_VAULT_BYTES = 64 * 1024
        private val tempSeq = AtomicLong(0L)
    }
}
