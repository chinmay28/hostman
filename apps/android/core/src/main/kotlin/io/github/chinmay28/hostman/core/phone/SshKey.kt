package io.github.chinmay28.hostman.core.phone

import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import java.io.ByteArrayOutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

/**
 * The phone's own SSH identity: an ed25519 key pair, made on the phone, as
 * the server makes its own (sshx.EnsureIdentity). The private half is kept in
 * OpenSSH's format, the same PEM the server keeps in its settings table, so
 * any SSH tool reads it; the app stores it encrypted (see the app's KeyVault).
 */
class SshKey private constructor(private val seed: ByteArray) {
    /** The 32-byte public key. */
    val publicKey: ByteArray = Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded

    /** The public key as an SSH wire blob: string "ssh-ed25519", string key. */
    val publicBlob: ByteArray get() = Wire().string(TYPE.toByteArray()).string(publicKey).bytes()

    /** The line for a host's authorized_keys: `ssh-ed25519 AAAA… hostman`. sshx.AuthorizedKey. */
    val authorizedKey: String get() = TYPE + " " + Base64.getEncoder().encodeToString(publicBlob) + " " + COMMENT

    /** SHA256:… as ssh-keygen -l and the server's Settings show it. */
    val fingerprint: String
        get() = "SHA256:" + Base64.getEncoder().withoutPadding()
            .encodeToString(MessageDigest.getInstance("SHA-256").digest(publicBlob))

    /**
     * The private key as an unencrypted OpenSSH PEM (openssh-key-v1), which
     * is what ssh.MarshalPrivateKey writes. [check] is the format's random
     * check word; fixed only by tests.
     */
    fun privatePem(check: Int = SecureRandom().nextInt()): String {
        val private = Wire()
            .uint32(check).uint32(check)
            .string(TYPE.toByteArray())
            .string(publicKey)
            .string(seed + publicKey)
            .string(COMMENT.toByteArray())
        var pad = 1
        while (private.size % 8 != 0) private.byte(pad++)
        val body = ByteArrayOutputStream().apply {
            write(MAGIC)
            write(
                Wire().string("none".toByteArray()).string("none".toByteArray()).string(ByteArray(0))
                    .uint32(1).string(publicBlob).string(private.bytes()).bytes(),
            )
        }.toByteArray()
        val b64 = Base64.getEncoder().encodeToString(body).chunked(64).joinToString("\n")
        return "-----BEGIN OPENSSH PRIVATE KEY-----\n$b64\n-----END OPENSSH PRIVATE KEY-----\n"
    }

    companion object {
        const val TYPE = "ssh-ed25519"

        /** What identifies the key in a host's authorized_keys. sshx.KeyComment. */
        const val COMMENT = "hostman"
        private val MAGIC = "openssh-key-v1\u0000".toByteArray()

        fun generate(random: SecureRandom = SecureRandom()): SshKey = SshKey(ByteArray(32).also(random::nextBytes))

        fun fromSeed(seed: ByteArray): SshKey {
            require(seed.size == 32) { "an ed25519 seed is 32 bytes" }
            return SshKey(seed.copyOf())
        }

        /**
         * Reads an unencrypted OpenSSH ed25519 private key — the phone's own,
         * or the one an earlier version's on-phone server kept.
         */
        fun parsePem(pem: String): SshKey {
            val b64 = pem.lineSequence().map { it.trim() }
                .filter { it.isNotEmpty() && !it.startsWith("-----") }.joinToString("")
            val raw = Base64.getDecoder().decode(b64)
            require(raw.size > MAGIC.size && raw.copyOfRange(0, MAGIC.size).contentEquals(MAGIC)) { "not an OpenSSH private key" }
            val r = Reader(raw, MAGIC.size)
            require(String(r.string()) == "none" && String(r.string()) == "none") { "the key is encrypted" }
            r.string()
            require(r.uint32() == 1) { "expected one key" }
            r.string()
            val p = Reader(r.string(), 0)
            require(p.uint32() == p.uint32()) { "the key is damaged" }
            require(String(p.string()) == TYPE) { "not an ed25519 key" }
            p.string()
            val secret = p.string()
            require(secret.size == 64) { "not an ed25519 key" }
            return SshKey(secret.copyOfRange(0, 32))
        }

        /** The fingerprint of an authorized_keys line (a pinned host key, say), or "". */
        fun fingerprintOf(line: String): String {
            val b64 = line.trim().split(Regex("\\s+")).getOrNull(1) ?: return ""
            val blob = runCatching { Base64.getDecoder().decode(b64) }.getOrNull() ?: return ""
            return "SHA256:" + Base64.getEncoder().withoutPadding().encodeToString(MessageDigest.getInstance("SHA-256").digest(blob))
        }
    }

    private class Wire {
        private val out = ByteArrayOutputStream()
        val size: Int get() = out.size()
        fun byte(b: Int) = apply { out.write(b) }
        fun uint32(v: Int) = apply {
            out.write(v ushr 24 and 0xff); out.write(v ushr 16 and 0xff); out.write(v ushr 8 and 0xff); out.write(v and 0xff)
        }
        fun string(b: ByteArray) = apply { uint32(b.size); out.write(b) }
        fun bytes(): ByteArray = out.toByteArray()
    }

    private class Reader(private val b: ByteArray, private var i: Int) {
        fun uint32(): Int {
            require(i + 4 <= b.size) { "the key is truncated" }
            val v = (b[i].toInt() and 0xff shl 24) or (b[i + 1].toInt() and 0xff shl 16) or
                (b[i + 2].toInt() and 0xff shl 8) or (b[i + 3].toInt() and 0xff)
            i += 4
            return v
        }
        fun string(): ByteArray {
            val n = uint32()
            require(n >= 0 && i + n <= b.size) { "the key is truncated" }
            return b.copyOfRange(i, i + n).also { i += n }
        }
    }
}
