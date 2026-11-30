package io.github.chinmay28.hostman.core.phone

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class SshKeyTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** RFC 8032, section 7.1, test 1: the seed gives exactly this public key. */
    @Test fun ed25519TestVector() {
        val key = SshKey.fromSeed(hex("9d61b19deffd5a60ba844af492ec2cc44449c5697b326919703bac031cae7f60"))
        assertEquals("d75a980182b10ab7d54bfed3c964073a0ee172f3daa62325af021a68f707511a", key.publicKey.joinToString("") { "%02x".format(it) })
    }

    @Test fun thePemReadsBack() {
        val key = SshKey.generate()
        val pem = key.privatePem()
        assertTrue(pem.startsWith("-----BEGIN OPENSSH PRIVATE KEY-----\n"))
        assertEquals(key.authorizedKey, SshKey.parsePem(pem).authorizedKey)
        assertTrue(key.authorizedKey.matches(Regex("^ssh-ed25519 AAAAC3NzaC1lZDI1NTE5AAAAI[A-Za-z0-9+/]{43} hostman$")))
        assertTrue(key.fingerprint.matches(Regex("^SHA256:[A-Za-z0-9+/]{43}$")))
        assertEquals(key.fingerprint, SshKey.fingerprintOf(key.authorizedKey))
    }

    /** OpenSSH itself agrees: ssh-keygen derives the same public key and fingerprint from the file. */
    @Test fun sshKeygenReadsIt() {
        assumeTrue(listOf("/usr/bin/ssh-keygen", "/bin/ssh-keygen").any { File(it).canExecute() })
        val key = SshKey.generate()
        val file = File.createTempFile("hostman", ".key").apply { deleteOnExit(); writeText(key.privatePem()) }
        file.setReadable(false, false); file.setReadable(true, true); file.setWritable(false, false)
        val p = ProcessBuilder("ssh-keygen", "-y", "-f", file.path).redirectErrorStream(true).start()
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8).trim()
        assertEquals(out, 0, p.waitFor())
        assertEquals(key.authorizedKey.substringBeforeLast(' '), out.split(' ').take(2).joinToString(" "))
        val l = ProcessBuilder("ssh-keygen", "-l", "-f", file.path).redirectErrorStream(true).start()
        assertTrue(l.inputStream.readBytes().toString(Charsets.UTF_8).contains(key.fingerprint))
    }

    /** A key the server wrote (ssh.MarshalPrivateKey) is read the same way: the format is OpenSSH's own. */
    @Test fun anOpenSshKeyReadsIn() {
        assumeTrue(listOf("/usr/bin/ssh-keygen", "/bin/ssh-keygen").any { File(it).canExecute() })
        val dir = ScriptRunner.tempDir()
        val p = ProcessBuilder("ssh-keygen", "-q", "-t", "ed25519", "-N", "", "-C", "hostman", "-f", File(dir, "k").path).redirectErrorStream(true).start()
        assertEquals(0, p.waitFor())
        val key = SshKey.parsePem(File(dir, "k").readText())
        assertEquals(File(dir, "k.pub").readText().trim(), key.authorizedKey)
    }
}
