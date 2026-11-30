package io.github.chinmay28.hostman.core.phone

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/** Hosts, apps and what is installed where — everything that moves between a phone and a server. */
data class Bundle(
    val hosts: List<Host>,
    val apps: List<App>,
    /** Installations by name, since ids mean nothing on the other side. */
    val installations: List<NamedInstallation>,
)

data class NamedInstallation(val app: String, val host: String, val params: Map<String, String>)

data class ImportReport(
    val hostsAdded: Int,
    val hostsKept: Int,
    val appsAdded: Int,
    val appsKept: Int,
    val installationsAdded: Int,
    val problems: List<String>,
) {
    val summary: String
        get() = buildString {
            append("$hostsAdded host${s(hostsAdded)} and $appsAdded app${s(appsAdded)} added")
            if (installationsAdded > 0) append(", $installationsAdded installation${s(installationsAdded)}")
            val kept = hostsKept + appsKept
            if (kept > 0) append("; $kept already here and left as they were")
            append('.')
        }

    private fun s(n: Int) = if (n == 1) "" else "s"
}

/**
 * The phone's export file, and reading what a server says about itself.
 *
 * The server has no backup format of its own, so the file is the server's
 * API shapes in one object: `hosts` as `GET /api/hosts` lists them, `apps` as
 * `GET /api/apps`, `installations` as `GET /api/installations` (by app and host
 * name). The phone adds `hostKey`, the pinned key the server never sends, so
 * a phone-to-phone move keeps trusting the same machines. Anything that reads
 * those three lists reads this, and the phone imports a file assembled from
 * those three responses just as well — which is what "Import from the server"
 * does.
 *
 *     {"format": "hostman-export", "version": 1, "exportedAt": "…",
 *      "hosts": [...], "apps": [...], "installations": [...]}
 *
 * Never in it: the phone's private key, deployment logs, metrics.
 */
object Transfer {
    const val FORMAT = "hostman-export"
    const val VERSION = 1

    fun write(b: Bundle, at: Long): String = JSONObject()
        .put("format", FORMAT)
        .put("version", VERSION)
        .put("exportedAt", Instant.ofEpochMilli(at).toString())
        .put("hosts", JSONArray(b.hosts.map(::hostJson)))
        .put("apps", JSONArray(b.apps.map(::appJson)))
        .put(
            "installations",
            JSONArray(
                b.installations.map {
                    JSONObject().put("appName", it.app).put("hostName", it.host).put("params", JSONObject(it.params))
                },
            ),
        )
        .toString(2)

    fun hostJson(h: Host): JSONObject = JSONObject()
        .put("name", h.name).put("address", h.address).put("port", h.port).put("username", h.username)
        .put("hostKey", h.hostKey).put("wakeMac", h.wakeMac)

    /** An app as `POST /api/apps` takes it and `GET /api/apps` returns it. */
    fun appJson(a: App): JSONObject = JSONObject()
        .put("name", a.name).put("description", a.description)
        .put("installCommand", a.installCommand).put("uninstallCommand", a.uninstallCommand)
        .put(
            "params",
            JSONArray(
                a.params.map {
                    JSONObject().put("name", it.name).put("label", it.label).put("default", it.default)
                        .put("help", it.help).put("required", it.required)
                },
            ),
        )
        .put("healthType", a.healthType).put("healthTarget", a.healthTarget)

    /** A host as `POST /api/hosts` takes it. */
    fun hostInputJson(h: Host): JSONObject = JSONObject()
        .put("name", h.name).put("address", h.address).put("port", h.port).put("username", h.username)

    /** Reads an export file. Unknown fields are ignored; a file from a newer phone is refused. */
    fun read(text: String): Bundle {
        val j = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw Invalid("That is not a HostMan export: it is not JSON.")
        }
        val format = j.optString("format")
        if (format.isNotEmpty() && format != FORMAT) throw Invalid("That is not a HostMan export (it says it is \"$format\").")
        if (j.optInt("version", VERSION) > VERSION) throw Invalid("That export is from a newer HostMan. Update the app first.")
        if (!j.has("hosts") && !j.has("apps")) throw Invalid("That file has no hosts or apps in it.")
        return fromLists(j.optJSONArray("hosts") ?: JSONArray(), j.optJSONArray("apps") ?: JSONArray(), j.optJSONArray("installations") ?: JSONArray())
    }

    /** The three lists as a server's API returns them. */
    fun fromLists(hosts: JSONArray, apps: JSONArray, installations: JSONArray): Bundle {
        val hs = (0 until hosts.length()).map { hosts.getJSONObject(it) }.map { o ->
            Host(
                name = o.optString("name").trim(),
                address = o.optString("address").trim(),
                port = o.optInt("port", 22).takeIf { it in 1..65535 } ?: 22,
                username = o.optString("username").trim(),
                hostKey = o.optString("hostKey").trim(),
                wakeMac = o.optString("wakeMac").trim(),
            )
        }
        val ap = (0 until apps.length()).map { apps.getJSONObject(it) }.map { o ->
            val ps = o.optJSONArray("params") ?: JSONArray()
            App(
                name = o.optString("name"),
                description = o.optString("description"),
                installCommand = o.optString("installCommand"),
                uninstallCommand = o.optString("uninstallCommand"),
                params = (0 until ps.length()).map { ps.getJSONObject(it) }.map { p ->
                    Param(p.optString("name"), p.optString("label"), p.optString("default"), p.optString("help"), p.optBoolean("required"))
                },
                healthType = o.optString("healthType").ifEmpty { Health.NONE },
                healthTarget = o.optString("healthTarget"),
            )
        }
        val ins = (0 until installations.length()).map { installations.getJSONObject(it) }.map { o ->
            val p = o.optJSONObject("params") ?: JSONObject()
            NamedInstallation(o.optString("appName"), o.optString("hostName"), p.keys().asSequence().associateWith { p.optString(it) })
        }
        return Bundle(hs, ap, ins)
    }

    fun bundleOf(store: PhoneStore): Bundle = Bundle(
        store.hosts(),
        store.apps(),
        store.installations().map { NamedInstallation(it.appName, it.hostName, it.params) },
    )

    /**
     * Adds what the phone does not have. A host or app whose name is already
     * here is left as it is — an import never overwrites — except that a host
     * with no pinned key takes the file's. Each app goes through the same
     * checks as the app form, and one that fails is reported, not saved.
     */
    fun importInto(store: PhoneStore, b: Bundle, at: Long): ImportReport = store.transaction {
        val problems = ArrayList<String>()
        var hostsAdded = 0
        var hostsKept = 0
        var appsAdded = 0
        var appsKept = 0
        var installsAdded = 0
        val hostsByName = store.hosts().associateBy { it.name }.toMutableMap()
        for (h in b.hosts) {
            val existing = hostsByName[h.name]
            if (existing != null) {
                hostsKept++
                if (existing.hostKey.isEmpty() && h.hostKey.isNotEmpty() && existing.address == h.address) store.setHostKey(existing.id, h.hostKey)
                continue
            }
            val problem = HostValidation.problem(h)
            if (problem != null) {
                problems += "Host ${h.name.ifEmpty { "(no name)" }}: $problem"
                continue
            }
            hostsByName[h.name] = store.createHost(h.copy(id = 0))
            hostsAdded++
        }
        val appsByName = store.apps().associateBy { it.name }.toMutableMap()
        for (a in b.apps) {
            if (appsByName.containsKey(a.name.trim())) {
                appsKept++
                continue
            }
            try {
                appsByName[a.name.trim()] = store.createApp(AppValidation.normalize(a).copy(id = 0, createdAt = at))
                appsAdded++
            } catch (e: Invalid) {
                problems += "App ${a.name.ifEmpty { "(no name)" }}: ${e.message}"
            }
        }
        for (i in b.installations) {
            val app = appsByName[i.app]
            val host = hostsByName[i.host]
            if (app == null || host == null) continue
            if (store.findInstallation(app.id, host.id) != null) continue
            store.upsertInstallation(app.id, host.id, i.params, null, at)
            installsAdded++
        }
        ImportReport(hostsAdded, hostsKept, appsAdded, appsKept, installsAdded, problems)
    }
}

/** The host form's checks. api.hostInput.normalize. */
object HostValidation {
    fun problem(h: Host): String? = when {
        h.name.isBlank() -> "name is required"
        h.address.isBlank() -> "address is required (hostname like nakedpi.local, or an IP)"
        h.username.isBlank() -> "username is required"
        h.port !in 1..65535 -> "port must be between 1 and 65535"
        else -> null
    }

    fun normalize(h: Host): Host {
        val n = h.copy(name = h.name.trim(), address = h.address.trim(), username = h.username.trim(), port = if (h.port == 0) 22 else h.port)
        problem(n)?.let { throw Invalid(it) }
        return n
    }
}
