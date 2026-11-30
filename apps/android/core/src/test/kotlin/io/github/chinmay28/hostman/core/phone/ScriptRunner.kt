package io.github.chinmay28.hostman.core.phone

import java.io.File
import java.nio.file.Files

/**
 * Runs a command through a real /bin/sh, as hostops' runScript does: the
 * scripts are proved against a real shell and a real filesystem, with only
 * systemctl and journalctl stood in for.
 */
object ScriptRunner {
    fun run(cmd: String, stdin: String = "", path: List<File> = emptyList(), env: Map<String, String> = emptyMap()): CommandResult {
        val pb = ProcessBuilder("/bin/sh", "-c", cmd)
        if (path.isNotEmpty()) pb.environment()["PATH"] = path.joinToString(":") + ":" + System.getenv("PATH")
        pb.environment().putAll(env)
        val p = pb.start()
        p.outputStream.use { it.write(stdin.toByteArray()) }
        val out = p.inputStream.readBytes().toString(Charsets.UTF_8)
        val err = p.errorStream.readBytes().toString(Charsets.UTF_8)
        return CommandResult(out, err, p.waitFor())
    }

    fun tempDir(): File = Files.createTempDirectory("hostman-test").toFile().also { it.deleteOnExit() }

    fun executable(dir: File, name: String, body: String): File =
        File(dir, name).also { it.writeText(body); it.setExecutable(true) }
}
