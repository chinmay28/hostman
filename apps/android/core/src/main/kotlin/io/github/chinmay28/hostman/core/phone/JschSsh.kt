package io.github.chinmay28.hostman.core.phone

import com.jcraft.jsch.ChannelExec
import com.jcraft.jsch.HostKey
import com.jcraft.jsch.HostKeyRepository
import com.jcraft.jsch.JSch
import com.jcraft.jsch.JSchException
import com.jcraft.jsch.Session
import com.jcraft.jsch.UIKeyboardInteractive
import com.jcraft.jsch.UserInfo
import java.io.IOException
import java.io.InputStream
import java.io.InputStreamReader
import java.util.Base64
import kotlin.concurrent.thread

/**
 * [Ssh] over JSch (mwiede's fork), behaving as the server's sshx does: the
 * phone's ed25519 key, trust on first use and then the pinned host key only,
 * a password only for Set up access, and no pseudo-terminal.
 *
 * Plain Java, so JschSshTest drives it against a real sshd on the build
 * machine where there is one.
 */
class JschSsh(private val connectTimeoutMs: Int = DIAL_TIMEOUT_MS) : Ssh {
    override fun connect(target: SshTarget, auth: SshAuth): SshSession {
        val jsch = JSch()
        val pinned = target.hostKey.trim()
        var presented = ""
        jsch.hostKeyRepository = object : HostKeyRepository {
            override fun check(host: String?, key: ByteArray): Int {
                presented = authorizedLine(key)
                return when {
                    pinned.isEmpty() -> HostKeyRepository.OK
                    sameKey(pinned, presented) -> HostKeyRepository.OK
                    else -> HostKeyRepository.CHANGED
                }
            }
            override fun add(hostkey: HostKey?, ui: UserInfo?) {}
            override fun remove(host: String?, type: String?) {}
            override fun remove(host: String?, type: String?, key: ByteArray?) {}
            override fun getKnownHostsRepositoryID(): String = "hostman"
            override fun getHostKey(): Array<HostKey> = emptyArray()
            override fun getHostKey(host: String?, type: String?): Array<HostKey> = emptyArray()
        }
        val port = if (target.port == 0) 22 else target.port
        val session = jsch.getSession(target.user, target.address, port)
        session.setConfig("StrictHostKeyChecking", "yes")
        // A host first trusted by HostMan's Go server may have been pinned
        // with an ECDSA or RSA key; ask for that kind first so the same key is
        // offered rather than a different one that would read as "changed".
        hostKeyAlgorithms(pinned)?.let { first ->
            val all = (first.split(',') + JSch.getConfig("server_host_key").split(',')).distinct()
            session.setConfig("server_host_key", all.joinToString(","))
        }
        when (auth) {
            is SshAuth.Key -> {
                jsch.addIdentity("hostman", auth.key.privatePem().toByteArray(), null, null)
                session.setConfig("PreferredAuthentications", "publickey")
            }
            is SshAuth.Password -> {
                session.setPassword(auth.password)
                session.userInfo = PasswordOnly(auth.password)
                session.setConfig("PreferredAuthentications", "password,keyboard-interactive")
            }
        }
        session.setServerAliveInterval(15_000)
        session.setServerAliveCountMax(4)
        try {
            session.connect(connectTimeoutMs)
        } catch (e: JSchException) {
            session.disconnect()
            val msg = e.message.orEmpty()
            when {
                msg.contains("HostKey has been changed", ignoreCase = true) || msg.contains("reject HostKey") ->
                    throw HostKeyChanged(SshKey.fingerprintOf(presented))
                msg.startsWith("Auth fail") || msg.contains("Auth cancel") -> throw AuthFailed(target.user, "${target.address}:$port")
                e.cause != null -> throw IOException("connect to ${target.address}:$port: ${e.cause!!.message ?: e.cause!!.javaClass.simpleName}", e)
                else -> throw IOException("ssh handshake with ${target.address}:$port: $msg", e)
            }
        }
        return JschSession(session, presented)
    }

    private class PasswordOnly(private val password: String) : UserInfo, UIKeyboardInteractive {
        override fun getPassphrase(): String? = null
        override fun getPassword(): String = password
        override fun promptPassword(message: String?) = true
        override fun promptPassphrase(message: String?) = false
        override fun promptYesNo(message: String?) = false
        override fun showMessage(message: String?) {}

        /** Only prompts with the echo off are password prompts; anything else is left blank. sshx.DialPassword. */
        override fun promptKeyboardInteractive(
            destination: String?, name: String?, instruction: String?, prompt: Array<out String>, echo: BooleanArray,
        ): Array<String> = Array(prompt.size) { i -> if (i < echo.size && echo[i]) "" else password }
    }

    private class JschSession(private val session: Session, override val hostKey: String) : SshSession {
        override fun run(command: String, stdin: String): CommandResult {
            val ch = session.openChannel("exec") as ChannelExec
            ch.setCommand(command)
            val out = ch.inputStream
            val err = ch.errStream
            val input = ch.outputStream
            ch.connect(DIAL_TIMEOUT_MS)
            // Written and closed either way: a command that reads stdin gets
            // end-of-file rather than waiting for input nobody will send.
            input.use { if (stdin.isNotEmpty()) it.write(stdin.toByteArray()) }
            var errText = ""
            val errReader = thread(name = "ssh-stderr") { errText = err.readBytes().toString(Charsets.UTF_8) }
            val outText = out.readBytes().toString(Charsets.UTF_8)
            errReader.join()
            return CommandResult(outText, errText, exitStatus(ch))
        }

        override fun stream(command: String, output: (String) -> Unit, cancel: Cancel): Int {
            val ch = session.openChannel("exec") as ChannelExec
            ch.setCommand(command)
            val out = ch.inputStream
            val err = ch.errStream
            val input = ch.outputStream
            ch.connect(DIAL_TIMEOUT_MS)
            input.close()
            cancel.onCancel {
                runCatching { ch.sendSignal("KILL") }
                ch.disconnect()
            }
            val lock = Any()
            val emit: (String) -> Unit = { s -> synchronized(lock) { output(s) } }
            val errReader = thread(name = "ssh-stderr") { pump(err, emit) }
            pump(out, emit)
            errReader.join()
            if (cancel.canceled) return -1
            return exitStatus(ch)
        }

        private fun pump(stream: InputStream, emit: (String) -> Unit) {
            try {
                InputStreamReader(stream, Charsets.UTF_8).use { r ->
                    val buf = CharArray(4096)
                    while (true) {
                        val n = r.read(buf)
                        if (n < 0) break
                        if (n > 0) emit(String(buf, 0, n))
                    }
                }
            } catch (_: IOException) {
                // The channel went away under us: a cancel, or the host hung up.
            }
        }

        /** The exit status, once the channel has closed; -1 where the host gave none. */
        private fun exitStatus(ch: ChannelExec): Int {
            var waited = 0
            while (!ch.isClosed && waited < 5_000) {
                Thread.sleep(10)
                waited += 10
            }
            val status = ch.exitStatus
            ch.disconnect()
            return status
        }

        override fun close() = session.disconnect()
    }

    companion object {
        /** sshx.DialTimeout. */
        const val DIAL_TIMEOUT_MS = 10_000

        init {
            // Android's platform has no Ed25519 or X25519 before API 33, so
            // both come from Bouncy Castle on every phone and every JVM alike.
            JSch.setConfig("ssh-ed25519", "com.jcraft.jsch.bc.SignatureEd25519")
            JSch.setConfig("keypairgen.eddsa", "com.jcraft.jsch.bc.KeyPairGenEdDSA")
            JSch.setConfig("xdh", "com.jcraft.jsch.bc.XDH")
        }

        /** A host key as an authorized_keys line, named by the type inside the blob, as Go writes it. */
        fun authorizedLine(blob: ByteArray): String {
            val type = if (blob.size >= 4) {
                val n = (blob[0].toInt() and 0xff shl 24) or (blob[1].toInt() and 0xff shl 16) or
                    (blob[2].toInt() and 0xff shl 8) or (blob[3].toInt() and 0xff)
                if (n in 1..blob.size - 4) String(blob, 4, n) else "unknown"
            } else {
                "unknown"
            }
            return type + " " + Base64.getEncoder().encodeToString(blob)
        }

        /** Two authorized_keys lines name the same key: same type and blob, whatever the comment. */
        fun sameKey(a: String, b: String): Boolean {
            val x = a.trim().split(Regex("\\s+"))
            val y = b.trim().split(Regex("\\s+"))
            return x.size >= 2 && y.size >= 2 && x[0] == y[0] && x[1] == y[1]
        }

        /** The host key algorithms that offer a key of the pinned kind, or null to keep JSch's own order. */
        fun hostKeyAlgorithms(pinned: String): String? = when (pinned.substringBefore(' ')) {
            "" -> null
            "ssh-rsa" -> "rsa-sha2-512,rsa-sha2-256,ssh-rsa"
            else -> pinned.substringBefore(' ')
        }
    }
}
