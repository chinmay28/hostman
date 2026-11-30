package io.github.chinmay28.hostman.core.phone

/**
 * What an app form is allowed to save: api.appInput.normalize, with the same
 * words. The phone has no forwarding (there is no HostMan machine to listen
 * on), so the forward ports are not part of it.
 */
object AppValidation {
    private val paramName = Regex("^[a-zA-Z_][a-zA-Z0-9_]*$")

    /** The app as it will be saved, or [Invalid] saying what to fix. */
    fun normalize(input: App): App {
        var healthType = input.healthType.ifEmpty { Health.NONE }
        var healthTarget = input.healthTarget.trim()
        val app = input.copy(
            name = input.name.trim(),
            description = input.description.trim(),
            installCommand = input.installCommand.trim(),
            uninstallCommand = input.uninstallCommand.trim(),
        )
        when {
            app.name.isEmpty() -> throw Invalid("name is required")
            app.installCommand.isEmpty() -> throw Invalid(
                "an install command is required, for example: curl -fsSL https://example.com/quickstart.sh | sudo bash",
            )
        }

        val seen = HashSet<String>()
        val params = app.params.map { raw ->
            val p = raw.copy(name = raw.name.trim(), label = raw.label.trim(), default = raw.default.trim())
            if (!paramName.matches(p.name)) {
                throw Invalid("parameter names must start with a letter and contain only letters, digits and underscores: " + p.name)
            }
            if (!seen.add(p.name)) throw Invalid("duplicate parameter: " + p.name)
            if (p.label.isEmpty()) p.copy(label = p.name) else p
        }

        when (healthType) {
            Health.NONE -> healthTarget = ""
            Health.HTTP -> {
                if (healthTarget.isEmpty()) throw Invalid("an HTTP health check needs a URL, for example: http://{HOST}:8787/")
                if (!healthTarget.startsWith("http://") && !healthTarget.startsWith("https://")) {
                    throw Invalid("the health check URL must start with http:// or https://")
                }
            }
            Health.SYSTEMD -> if (healthTarget.isEmpty()) {
                throw Invalid("a systemd health check needs a unit name, for example: countroster.service")
            }
            else -> throw Invalid("health check type must be none, http or systemd")
        }

        // Placeholder mistakes now rather than at deploy time.
        val values = linkedMapOf(Templates.VAR_HOST to "", Templates.VAR_HOSTNAME to "", Templates.VAR_USER to "")
        for (p in params) values[p.name] = p.default
        for ((label, command) in listOf("install command" to app.installCommand, "uninstall command" to app.uninstallCommand)) {
            if (command.isEmpty()) continue
            try {
                Templates.validateShellTemplate(command)
            } catch (e: Invalid) {
                throw Invalid(label + ": " + e.message)
            }
            try {
                Templates.render(command, values, quote = true)
            } catch (e: Invalid) {
                throw Invalid(label + " has " + e.message + " — declare it as a parameter first")
            }
        }
        if (healthTarget.isNotEmpty()) {
            try {
                Templates.renderTarget(healthTarget, values, quote = false)
            } catch (e: Invalid) {
                throw Invalid("health check target has " + e.message)
            }
        }
        healthType = healthType.ifEmpty { Health.NONE }
        return app.copy(params = params, healthType = healthType, healthTarget = healthTarget)
    }
}

/**
 * What an installation can say about itself without asking anyone: its
 * ports, its version, and where to open it (deploy/ports.go, version.go,
 * url.go). InstallFactsTest is their tests.
 */
object InstallFacts {
    private val portParam = Regex("(?i:(?:^|[_.-])ports?$)|[a-z0-9]Ports?$")
    private const val MAX_PORT = 65535

    fun ports(inst: Installation): List<Int> {
        val ports = sortedSetOf<Int>()
        if (inst.healthType == Health.HTTP) {
            runCatching { Templates.renderTarget(inst.healthTarget, healthValues(inst), false) }.getOrNull()
                ?.let { urlPort(it) }?.let { if (it in 1..MAX_PORT) ports += it }
        }
        ports += paramPorts(inst)
        return ports.toList()
    }

    private fun paramPorts(inst: Installation): List<Int> =
        inst.params.filterKeys { portParam.containsMatchIn(it) }
            .values.mapNotNull { it.trim().toIntOrNull() }
            .filter { it in 1..MAX_PORT }.distinct().sorted()

    private fun healthValues(inst: Installation): Map<String, String> =
        inst.params + mapOf(Templates.VAR_HOST to inst.hostAddress, Templates.VAR_HOSTNAME to inst.hostName)

    /** scheme://host[:port]/... read the way net/url does for what is used here. */
    private data class Url(val scheme: String, val hostname: String, val port: String?)

    private fun parseUrl(target: String): Url? {
        val t = target.trim()
        val colon = t.indexOf("://")
        if (colon <= 0) return null
        val scheme = t.substring(0, colon)
        if (!scheme.matches(Regex("[A-Za-z][A-Za-z0-9+.-]*"))) return null
        var authority = t.substring(colon + 3).takeWhile { it != '/' && it != '?' && it != '#' }
        authority = authority.substringAfterLast('@')
        if (authority.isEmpty()) return null
        return if (authority.startsWith("[")) {
            val end = authority.indexOf(']')
            if (end < 0) return null
            val rest = authority.substring(end + 1)
            Url(scheme, authority.substring(1, end), rest.removePrefix(":").takeIf { rest.startsWith(":") && it.isNotEmpty() })
        } else {
            val i = authority.lastIndexOf(':')
            if (i >= 0) {
                val port = authority.substring(i + 1)
                if (port.any { !it.isDigit() }) return null
                Url(scheme, authority.substring(0, i), port.ifEmpty { null })
            } else {
                Url(scheme, authority, null)
            }
        }
    }

    private fun urlPort(target: String): Int? {
        val u = parseUrl(target) ?: return null
        if (u.port != null) return u.port.toIntOrNull()
        return when (u.scheme.lowercase()) {
            "http" -> 80
            "https" -> 443
            else -> null
        }
    }

    private val versionWords = listOf("version", "release", "tag", "ref", "revision", "commit")
    private val versionParams = versionWords.map { w ->
        val camel = w.replaceFirstChar { it.uppercase() }
        Regex("(?i:(?:^|[_.-])$w$)|[a-z0-9]$camel$")
    }

    /** The version a deploy pinned, from a param like `ref` or `version`; empty when none did. */
    fun version(inst: Installation): String {
        for (param in versionParams) {
            val names = inst.params.keys.filter { param.containsMatchIn(it) }
                .sortedWith(compareBy<String> { it.length }.thenBy { it })
            for (name in names) {
                val v = cleanVersion(inst.params.getValue(name))
                if (v.isNotEmpty()) return v
            }
        }
        return ""
    }

    private fun cleanVersion(value: String): String {
        val v = value.trim()
        if (v.isEmpty() || v.any { it <= ' ' }) return ""
        if (v.length >= 20 && v.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) return v.take(7)
        if (v.length > 32) return ""
        return v
    }

    /** Where to open the app: its health URL's origin, else its first port on its host. */
    fun url(inst: Installation): String {
        if (inst.healthType == Health.HTTP) {
            val target = runCatching { Templates.renderTarget(inst.healthTarget, healthValues(inst), false) }.getOrNull()
            target?.let { browsableOrigin(it) }?.takeIf { it.isNotEmpty() }?.let { return it }
        }
        val ports = paramPorts(inst)
        if (ports.isEmpty() || inst.hostAddress.isEmpty()) return ""
        return origin(if (ports[0] == 443) "https" else "http", inst.hostAddress, ports[0])
    }

    private fun browsableOrigin(target: String): String {
        val u = parseUrl(target) ?: return ""
        val scheme = u.scheme.lowercase()
        if (scheme != "http" && scheme != "https") return ""
        if (u.hostname.isEmpty()) return ""
        if (u.port != null) {
            val n = u.port.toIntOrNull() ?: return ""
            if (n <= 0 || n > MAX_PORT) return ""
            return origin(scheme, u.hostname, n)
        }
        return scheme + "://" + hostForUrl(u.hostname) + "/"
    }

    private fun origin(scheme: String, host: String, port: Int): String =
        if ((scheme == "http" && port == 80) || (scheme == "https" && port == 443)) {
            scheme + "://" + hostForUrl(host) + "/"
        } else {
            scheme + "://" + hostForUrl(host) + ":" + port + "/"
        }

    private fun hostForUrl(host: String) = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
}
