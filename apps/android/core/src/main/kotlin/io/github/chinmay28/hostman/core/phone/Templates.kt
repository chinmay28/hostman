package io.github.chinmay28.hostman.core.phone

/** A refusal: something the person typed that HostMan will not use. The message is for them. */
class Invalid(message: String) : IllegalArgumentException(message)

/**
 * Install commands and health checks, rendered exactly as the server renders
 * them (server/internal/deploy: command.go and target.go). TemplatesTest is
 * the server's command_test.go and target_test.go, case for case.
 */
object Templates {
    /** Built-in values every template has alongside the app's own params. */
    const val VAR_HOST = "host"
    const val VAR_HOSTNAME = "hostname"
    const val VAR_USER = "user"

    private val placeholder = Regex("""\{\{\s*([a-zA-Z_][a-zA-Z0-9_]*)\s*\}\}""")

    /**
     * Substitutes {{name}}. With [quote] each value becomes a shell word, so a
     * parameter can never break out of the command it lands in.
     */
    fun render(template: String, values: Map<String, String>, quote: Boolean): String {
        val unknown = sortedSetOf<String>()
        val out = placeholder.replace(template) { m ->
            val name = m.groupValues[1]
            val v = values[name]
            when {
                v == null -> { unknown += name; m.value }
                quote -> Shell.shellQuote(v)
                else -> v
            }
        }
        if (unknown.isNotEmpty()) throw Invalid("unknown placeholder(s): " + unknown.joinToString(", "))
        return out
    }

    /**
     * Rejects placeholders inside quotes: values are substituted as complete
     * quoted words, so `"{{app}}"` would put literal quotes into the value.
     */
    fun validateShellTemplate(template: String) {
        var inSingle = false
        var inDouble = false
        var i = 0
        while (i < template.length) {
            val c = template[i]
            when {
                c == '\\' && !inSingle -> i++
                c == '\'' && !inDouble -> inSingle = !inSingle
                c == '"' && !inSingle -> inDouble = !inDouble
                c == '{' && i + 1 < template.length && template[i + 1] == '{' && (inSingle || inDouble) -> {
                    val name = placeholder.find(template.substring(i))?.takeIf { it.range.first == 0 }?.value ?: "{{...}}"
                    throw Invalid("remove the quotes around $name — parameter values are quoted automatically")
                }
            }
            i++
        }
    }

    /**
     * Merges submitted values over an app's defaults and adds the built-ins.
     * Returns the values a template sees and the params to keep for next time.
     */
    fun resolveParams(app: App, host: Host, submitted: Map<String, String>): Pair<Map<String, String>, Map<String, String>> {
        val params = linkedMapOf<String, String>()
        val missing = sortedSetOf<String>()
        for (p in app.params) {
            var v = submitted[p.name]?.trim().orEmpty()
            if (v.isEmpty()) v = p.default
            if (p.required && v.isBlank()) {
                missing += p.label + " (" + p.name + ")"
                continue
            }
            params[p.name] = v
        }
        if (missing.isNotEmpty()) throw Invalid("missing required parameter(s): " + missing.joinToString(", "))
        val values = LinkedHashMap(params)
        // Built-ins last: an app cannot shadow them with a param of the same name.
        values[VAR_HOST] = host.address
        values[VAR_HOSTNAME] = host.name
        values[VAR_USER] = host.username
        return values to params
    }

    /** The install command for [host], and the params to remember. */
    fun buildCommand(app: App, host: Host, submitted: Map<String, String>): Pair<String, Map<String, String>> =
        buildFrom(app.installCommand, app, host, submitted)

    /** The uninstall command, through the same params as the install. */
    fun buildUninstallCommand(app: App, host: Host, submitted: Map<String, String>): Pair<String, Map<String, String>> =
        buildFrom(app.uninstallCommand, app, host, submitted)

    private fun buildFrom(template: String, app: App, host: Host, submitted: Map<String, String>): Pair<String, Map<String, String>> {
        val (values, params) = resolveParams(app, host, submitted)
        return render(template, values, quote = true) to params
    }

    /** What actually goes over SSH: pipefail and no package-manager questions. deploy.WrapCommand. */
    fun wrapCommand(command: String): String = PRELUDE + command

    private const val PRELUDE = "set -o pipefail 2>/dev/null || true\nexport DEBIAN_FRONTEND=noninteractive\n"

    // --- health check targets (target.go) ---

    private val targetPlaceholder = Regex("""\{\{\s*([a-zA-Z_][a-zA-Z0-9_]*)\s*\}\}|\{\s*([a-zA-Z_][a-zA-Z0-9_]*)\s*\}""")
    private val writtenSuffix = Regex("^\\.[A-Za-z0-9]")

    /**
     * Substitutes {{name}} or {NAME} (any case) in a health check target.
     * {HOST}.local takes the host's first label, so one URL works whether the
     * host is known as `pi5` or `pi5.local`.
     */
    fun renderTarget(template: String, values: Map<String, String>, quote: Boolean): String {
        val folded = foldNames(values)
        val out = StringBuilder()
        val unknown = sortedSetOf<String>()
        var last = 0
        for (m in targetPlaceholder.findAll(template)) {
            val name = m.groups[1]?.value ?: m.groups[2]!!.value
            val hit = resolve(values, folded, name)
            if (hit == null) {
                unknown += name
                continue
            }
            var (key, value) = hit
            if (key == VAR_HOST && writtenSuffix.containsMatchIn(template.substring(m.range.last + 1))) {
                value = hostLabel(value)
            }
            if (quote) value = Shell.shellQuote(value)
            out.append(template, last, m.range.first)
            out.append(value)
            last = m.range.last + 1
        }
        if (unknown.isNotEmpty()) throw Invalid("unknown placeholder(s): " + unknown.joinToString(", "))
        out.append(template.substring(last))
        return out.toString()
    }

    private fun foldNames(values: Map<String, String>): Map<String, String> {
        val folded = HashMap<String, String>()
        // Sorted so the answer is the same on every render, whatever the map's order.
        for (name in values.keys.sorted()) {
            val lower = name.lowercase()
            val existing = folded[lower]
            if (existing == null || (existing != lower && name == lower)) folded[lower] = name
        }
        return folded
    }

    private fun resolve(values: Map<String, String>, folded: Map<String, String>, name: String): Pair<String, String>? {
        values[name]?.let { return name to it }
        folded[name.lowercase()]?.let { k -> return k to values.getValue(k) }
        return null
    }

    /** "pi5" from "pi5.local"; an IP address is left whole. */
    fun hostLabel(address: String): String {
        if (Net.isIp(address.trim('[', ']'))) return address
        val i = address.indexOf('.')
        return if (i > 0) address.substring(0, i) else address
    }
}

/** Address helpers Go has in net and the phone has nowhere without Android. */
object Net {
    private val v4 = Regex("^(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)(\\.(25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)){3}$")

    /** Whether [s] is an IPv4 or IPv6 literal, as net.ParseIP would have it. */
    fun isIp(s: String): Boolean {
        if (v4.matches(s)) return true
        if (!s.contains(':')) return false
        val core = s.substringBefore('%')
        if (core.count { it == ':' } < 2 || core.contains(":::")) return false
        val groups = core.split(':')
        if (core.split("::").size > 2) return false
        return groups.withIndex().all { (i, g) ->
            g.isEmpty() || (g.length <= 4 && g.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) ||
                (i == groups.lastIndex && v4.matches(g))
        }
    }
}
