package io.github.chinmay28.hostman.core

import org.json.JSONArray
import org.json.JSONObject

/**
 * One server in "Connect to a server": its [address], always an [Origin]
 * spelled out (`http://nakedpi.local:8899`), and an optional [name] the
 * person gave it.
 */
data class ServerEntry(val address: String, val name: String = "") {
    /** The origin the address names; entries are only ever made from one that parses. */
    val origin: Origin get() = Origin.parse(address).getOrThrow()

    /** What the strip, the list and a failover notice call it: the name, else the host. */
    val label: String get() = name.trim().ifEmpty { ModeSwitch.label(origin) }
}

/**
 * The servers "Connect to a server" knows, in the order failover tries them,
 * and which of them is in use ([active]).
 *
 * Immutable: every change answers a new list, or a failure whose message is
 * fit to show. Addresses go through [Origin.parse] — the same reading the
 * single address always had — so "nakedpi.local" and
 * "http://nakedpi.local:8899" are one server, and the second is refused as a
 * duplicate.
 */
data class ServerList(val entries: List<ServerEntry> = emptyList(), val active: Int = 0) {

    init {
        require(entries.isEmpty() && active == 0 || active in entries.indices) { "active out of range" }
    }

    val isEmpty: Boolean get() = entries.isEmpty()
    val size: Int get() = entries.size

    /** The server in use, or null when there is none. */
    val current: ServerEntry? get() = entries.getOrNull(active)

    /** Adds a server at the end; the first one added becomes the one in use. */
    fun add(address: String, name: String = ""): Result<ServerList> =
        entry(address, name, except = -1).map { ServerList(entries + it, active) }

    /** Changes the address or name of the server at [index]; which one is in use does not change. */
    fun edit(index: Int, address: String, name: String = ""): Result<ServerList> {
        if (index !in entries.indices) return Result.failure(IllegalArgumentException("No such server."))
        return entry(address, name, except = index).map { e ->
            ServerList(entries.toMutableList().also { it[index] = e }, active)
        }
    }

    /**
     * Removes the server at [index]. In server mode ([inServerMode]) the last
     * one cannot go: the app would have nothing to open. The one in use
     * stays in use; if it is the one removed, the next in the list takes over.
     */
    fun remove(index: Int, inServerMode: Boolean): Result<ServerList> {
        if (index !in entries.indices) return Result.failure(IllegalArgumentException("No such server."))
        if (entries.size == 1 && inServerMode) {
            return Result.failure(IllegalStateException("The app needs one server to connect to. Switch to this phone first to remove the last one."))
        }
        val rest = entries.filterIndexed { i, _ -> i != index }
        val nextActive = when {
            rest.isEmpty() -> 0
            index < active -> active - 1
            index == active -> active.coerceAtMost(rest.size - 1)
            else -> active
        }
        return Result.success(ServerList(rest, nextActive))
    }

    /** Moves the server at [index] one place earlier; the one in use is still the same server. */
    fun moveUp(index: Int): ServerList = swap(index, index - 1)

    /** Moves the server at [index] one place later. */
    fun moveDown(index: Int): ServerList = swap(index, index + 1)

    /** Makes the server at [index] the one in use. */
    fun use(index: Int): ServerList = if (index in entries.indices) copy(active = index) else this

    /** The index of the server at [origin], or -1. */
    fun indexOf(origin: Origin): Int = entries.indexOfFirst { it.origin == origin }

    fun toJson(): String = JSONObject()
        .put("active", active)
        .put(
            "servers",
            JSONArray().also { a -> entries.forEach { a.put(JSONObject().put("address", it.address).put("name", it.name)) } },
        )
        .toString()

    private fun swap(i: Int, j: Int): ServerList {
        if (i !in entries.indices || j !in entries.indices) return this
        val list = entries.toMutableList()
        list[i] = entries[j].also { list[j] = entries[i] }
        val nextActive = when (active) {
            i -> j
            j -> i
            else -> active
        }
        return ServerList(list, nextActive)
    }

    private fun entry(address: String, name: String, except: Int): Result<ServerEntry> {
        val o = Origin.parse(address).getOrElse { return Result.failure(it) }
        val clash = entries.indices.firstOrNull { it != except && entries[it].origin == o }
        if (clash != null) {
            return Result.failure(IllegalArgumentException("${entries[clash].label} is already in the list."))
        }
        return Result.success(ServerEntry(o.toString(), name.trim()))
    }

    companion object {
        /**
         * The list a version that kept one address starts from: that address,
         * alone and in use — or nothing, when there was none (or it no longer
         * reads as an address).
         */
        fun upgrade(singleAddress: String?): ServerList =
            ServerList().add(singleAddress.orEmpty()).getOrDefault(ServerList())

        /**
         * Reads what [toJson] wrote. Anything unreadable — a damaged file,
         * an entry whose address no longer parses, a duplicate — is left out
         * rather than thrown; an out-of-range [active] falls back to the first.
         */
        fun parse(json: String?): ServerList {
            if (json.isNullOrBlank()) return ServerList()
            return try {
                val o = JSONObject(json)
                val arr = o.optJSONArray("servers") ?: JSONArray()
                var list = ServerList()
                var mapped = -1
                val wanted = o.optInt("active", 0)
                for (i in 0 until arr.length()) {
                    val e = arr.optJSONObject(i) ?: continue
                    list.add(e.optString("address"), e.optString("name")).onSuccess {
                        if (i == wanted) mapped = it.size - 1
                        list = it
                    }
                }
                if (mapped >= 0) list.use(mapped) else list
            } catch (_: Exception) {
                ServerList()
            }
        }
    }
}
