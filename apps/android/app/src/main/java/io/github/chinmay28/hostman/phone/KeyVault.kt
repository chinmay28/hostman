package io.github.chinmay28.hostman.phone

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import io.github.chinmay28.hostman.core.phone.SshKey
import java.io.File
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * The phone's SSH private key, at rest. The key pair is made here, once
 * (core/phone/SshKey, as the server's sshx.EnsureIdentity makes its own), and
 * its OpenSSH PEM is kept in the app's private storage encrypted with an
 * AES-256-GCM key that lives in the Android Keystore and never leaves it. A
 * copy of the app's files without this phone's keystore is ciphertext.
 *
 * Nothing exports the private key: the export file, the server transfer and
 * the logs all leave it out. The public half is what Settings shows.
 */
class KeyVault(context: Context) {
    private val file = File(context.filesDir, "phone/ssh_key.enc")

    @Volatile
    private var cached: SshKey? = null

    /** The key, made on first use. */
    @Synchronized
    fun key(): SshKey {
        cached?.let { return it }
        val key = if (file.isFile) SshKey.parsePem(decrypt(file.readBytes())) else SshKey.generate().also(::store)
        cached = key
        return key
    }

    fun exists(): Boolean = file.isFile

    /** Replaces the key with a new one. Every host needs the new public key afterwards. */
    @Synchronized
    fun rotate(): SshKey = SshKey.generate().also { store(it); cached = it }

    /** Takes [key] as the phone's own: the one an earlier version's on-phone server used. */
    @Synchronized
    fun adopt(key: SshKey) {
        store(key)
        cached = key
    }

    private fun store(key: SshKey) {
        file.parentFile?.mkdirs()
        val tmp = File(file.path + ".tmp")
        tmp.writeBytes(encrypt(key.privatePem()))
        if (!tmp.renameTo(file)) throw IllegalStateException("could not save the SSH key")
    }

    private fun wrapKey(): SecretKey {
        val ks = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        (ks.getKey(ALIAS, null) as? SecretKey)?.let { return it }
        val gen = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        gen.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build(),
        )
        return gen.generateKey()
    }

    /** [version 1][12-byte IV][ciphertext + tag]. */
    private fun encrypt(pem: String): ByteArray {
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.ENCRYPT_MODE, wrapKey())
        return byteArrayOf(1) + c.iv + c.doFinal(pem.toByteArray())
    }

    private fun decrypt(blob: ByteArray): String {
        require(blob.size > 13 && blob[0] == 1.toByte()) { "the stored SSH key is not one this app wrote" }
        val c = Cipher.getInstance(TRANSFORM)
        c.init(Cipher.DECRYPT_MODE, wrapKey(), GCMParameterSpec(128, blob.copyOfRange(1, 13)))
        return String(c.doFinal(blob.copyOfRange(13, blob.size)))
    }

    private companion object {
        const val KEYSTORE = "AndroidKeyStore"
        const val ALIAS = "hostman-ssh-key-wrap"
        const val TRANSFORM = "AES/GCM/NoPadding"
    }
}
