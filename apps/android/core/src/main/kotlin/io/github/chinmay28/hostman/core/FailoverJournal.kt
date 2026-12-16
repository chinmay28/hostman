package io.github.chinmay28.hostman.core

import org.json.JSONArray
import org.json.JSONObject

/** One automatic switch, or the moment no server answered. */
data class FailoverEvent(
    /** Wall-clock milliseconds; shown in the phone's own locale and zone. */
    val at: Long,
    val kind: Kind,
    /** The server that stopped answering, by its label and address. */
    val from: String,
    /** The server switched to; null for [Kind.NONE_REACHABLE]. */
    val to: String?,
    /** Why [from] was given up on, in plain words ("timed out", "HTTP 503"). */
    val reason: String,
) {
    enum class Kind(val wire: String) {
        FAILOVER("failover"),
        NONE_REACHABLE("none-reachable"),
        ;

        companion object {
            fun of(wire: String): Kind? = entries.firstOrNull { it.wire == wire }
        }
    }
}

/**
 * The last [CAP] failover events, newest first, kept across restarts as
 * JSON. A damaged record is dropped, never thrown: the journal is a
 * courtesy, and must not be what stops the app opening.
 */
data class FailoverJournal(val events: List<FailoverEvent> = emptyList()) {

    fun add(e: FailoverEvent): FailoverJournal = FailoverJournal((listOf(e) + events).take(CAP))

    fun toJson(): String = JSONArray().also { a ->
        events.forEach { e ->
            a.put(
                JSONObject()
                    .put("at", e.at)
                    .put("kind", e.kind.wire)
                    .put("from", e.from)
                    .put("to", e.to ?: JSONObject.NULL)
                    .put("reason", e.reason),
            )
        }
    }.toString()

    companion object {
        const val CAP = 20

        /** A server as an event names it: "nas (http://nas.local:8899)", or just the address. */
        fun describe(entry: ServerEntry): String =
            if (entry.name.isBlank()) entry.address else "${entry.name.trim()} (${entry.address})"

        fun parse(json: String?): FailoverJournal {
            if (json.isNullOrBlank()) return FailoverJournal()
            val arr = try {
                JSONArray(json)
            } catch (_: Exception) {
                return FailoverJournal()
            }
            val events = (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                val kind = FailoverEvent.Kind.of(o.optString("kind")) ?: return@mapNotNull null
                val at = o.optLong("at", -1)
                val from = o.optString("from")
                if (at < 0 || from.isEmpty()) return@mapNotNull null
                val to = if (o.isNull("to")) null else o.optString("to").ifEmpty { null }
                if (kind == FailoverEvent.Kind.FAILOVER && to == null) return@mapNotNull null
                FailoverEvent(at, kind, from, if (kind == FailoverEvent.Kind.NONE_REACHABLE) null else to, o.optString("reason"))
            }
            return FailoverJournal(events.sortedByDescending { it.at }.take(CAP))
        }
    }
}
