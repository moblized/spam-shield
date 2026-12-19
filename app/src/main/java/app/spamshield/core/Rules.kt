package app.spamshield.core

import java.time.Instant
import java.time.ZoneId

/** What happens to a call. OFF means the rule is off / the call rings normally. */
enum class Action { OFF, SILENCE, BLOCK }

enum class NeighborMode { SAME_PREFIX, SAME_AREA_CODE }

/**
 * Display order is the order the rules appear on the Rules tab.
 * [category] is the short label shown on the warning while a silenced call rings.
 */
enum class Rule(val title: String, val description: String, val defaultAction: Action, val category: String) {
    BLOCK_LIST(
        "Your block list",
        "Numbers and patterns you add on the Lists tab.",
        Action.BLOCK,
        "On your block list",
    ),
    FTC(
        "Reported to the FTC",
        "Numbers people have reported to the FTC's Do Not Call registry. The reports download to your phone daily, so checking a call never sends the number anywhere.",
        Action.BLOCK,
        "Reported spam",
    ),
    SPOOFED(
        "Failed caller ID check",
        "Your carrier flagged the caller ID as fake (STIR/SHAKEN verification failed).",
        Action.BLOCK,
        "Fake caller ID",
    ),
    NEIGHBOR(
        "Neighbor spoofing",
        "Calls faking a number that looks like yours, a common trick to get you to pick up.",
        Action.SILENCE,
        "Neighbor spoofing",
    ),
    ONE_RING(
        "One-ring scam area codes",
        "Caribbean area codes like 876 and 809 that scammers use to get you to call back at international rates.",
        Action.SILENCE,
        "One-ring scam",
    ),
    HIDDEN(
        "Private or hidden numbers",
        "Callers who hide their caller ID.",
        Action.SILENCE,
        "Hidden caller",
    ),
    INTERNATIONAL(
        "International calls",
        "Calls from outside the US and Canada.",
        Action.OFF,
        "International call",
    ),
    COMMUNITY(
        "PhoneBlock community reports",
        "Looks up unknown callers in PhoneBlock's community spam database. It mostly covers European numbers.",
        Action.OFF,
        "Reported spam",
    ),
    QUIET_HOURS(
        "Quiet hours",
        "Everyone not in your contacts during the hours you set, like overnight.",
        Action.OFF,
        "Quiet hours",
    ),
    UNKNOWN(
        "Everyone not in your contacts",
        "Strictest setting: only your contacts and allow list ring normally.",
        Action.OFF,
        "Unknown caller",
    ),
}

enum class Verification { PASSED, FAILED, NOT_VERIFIED }

data class IncomingCall(
    /** Canonical number (see [PhoneNumbers.normalize]), or null when hidden. */
    val number: String?,
    val hidden: Boolean,
    val verification: Verification = Verification.NOT_VERIFIED,
)

data class ListMatch(val pattern: String, val label: String?)
data class FtcHit(val reports: Int, val lastDay: String, val subject: String?, val robocall: Boolean)
data class CommunityHit(val votes: Int, val rating: String?, val label: String?)

interface NumberSources {
    suspend fun allowListMatch(number: String): ListMatch?
    suspend fun blockListMatch(number: String): ListMatch?
    suspend fun ftcReports(number: String): FtcHit?
    suspend fun communityLookup(number: String): CommunityHit?

    /** When this number last called (whatever happened to the call), or null if it hasn't. */
    suspend fun lastCallAt(number: String): Long? = null

    /** Whether you've called this number in the last [CALLED_NUMBER_DAYS] days. */
    suspend fun calledRecently(number: String): Boolean = false
}

/** How far back "Numbers you've called" looks in your call log. */
const val CALLED_NUMBER_DAYS = 90

/** Robodialers redial within seconds of being turned away; a person takes longer. */
const val REPEAT_MIN_GAP_MS = 10_000L

/** Signals strong enough that calling twice doesn't get a number through. */
val REPEAT_CANT_OVERRIDE = setOf(Rule.BLOCK_LIST, Rule.FTC, Rule.SPOOFED, Rule.COMMUNITY)

object QuietHours {
    /** Start and end are minutes after midnight. The window can cross midnight (22:00–07:00); equal times mean never. */
    fun contains(start: Int, end: Int, minuteOfDay: Int): Boolean = when {
        start == end -> false
        start < end -> minuteOfDay in start until end
        else -> minuteOfDay >= start || minuteOfDay < end
    }

    fun minuteOfDay(epochMillis: Long, zone: ZoneId): Int =
        Instant.ofEpochMilli(epochMillis).atZone(zone).let { it.hour * 60 + it.minute }
}

data class EngineConfig(
    val actions: Map<Rule, Action> = emptyMap(),
    val myNumber: String? = null,
    val neighborMode: NeighborMode = NeighborMode.SAME_PREFIX,
    val ftcMinReports: Int = 2,
    val communityMinVotes: Int = 3,
    /** While now is before this, only your block list is applied. */
    val pausedUntil: Long = 0L,
    /** A second call within this many minutes rings normally. 0 turns it off. */
    val repeatWindowMinutes: Int = 0,
    val allowCalledNumbers: Boolean = false,
    /** Minutes after midnight. */
    val quietStart: Int = 22 * 60,
    val quietEnd: Int = 7 * 60,
) {
    fun action(rule: Rule): Action = actions[rule] ?: rule.defaultAction
}

data class Verdict(val action: Action, val rule: Rule?, val reason: String)

/** NANP area codes outside the US/Canada that are common in one-ring ("wangiri") scams. */
val ONE_RING_AREA_CODES = setOf(
    "242", "246", "264", "268", "284", "345", "441", "473", "649", "658", "664",
    "721", "758", "767", "784", "809", "829", "849", "868", "869", "876",
)

class RulesEngine(private val sources: NumberSources) {

    private class Hit(val rule: Rule, val action: Action, val reason: String)

    private companion object {
        val PAUSED = Verdict(Action.OFF, null, "Protection is paused")
    }

    /**
     * Every rule that matches is collected; the strongest action wins, and the
     * reason shown is the first (most specific) rule with that action.
     * Then the exceptions get a say: numbers you've called and repeat callers ring normally.
     */
    suspend fun evaluate(
        call: IncomingCall,
        config: EngineConfig,
        useNetwork: Boolean = true,
        now: Long = System.currentTimeMillis(),
        zone: ZoneId = ZoneId.systemDefault(),
    ): Verdict {
        val number = call.number
        val paused = now < config.pausedUntil
        val quiet = QuietHours.contains(config.quietStart, config.quietEnd, QuietHours.minuteOfDay(now, zone))

        val hits = ArrayList<Hit>()
        fun enabled(rule: Rule) = config.action(rule) != Action.OFF
        fun add(rule: Rule, reason: String) {
            val action = config.action(rule)
            if (action != Action.OFF) hits += Hit(rule, action, reason)
        }

        if (call.hidden || number == null) {
            if (paused) return PAUSED
            add(Rule.HIDDEN, "Private or hidden number")
            if (quiet) add(Rule.QUIET_HOURS, "Private number during your quiet hours")
            val top = hits.maxByOrNull { it.action.ordinal }
                ?: return Verdict(Action.OFF, null, "Private or hidden number")
            return Verdict(top.action, top.rule, top.reason)
        }

        sources.allowListMatch(number)?.let { match ->
            val label = match.label?.let { " ($it)" }.orEmpty()
            return Verdict(Action.OFF, null, "On your allow list$label")
        }

        val blockMatch = if (enabled(Rule.BLOCK_LIST)) sources.blockListMatch(number) else null
        blockMatch?.let { match ->
            add(Rule.BLOCK_LIST, "On your block list" + (match.label?.let { " ($it)" } ?: ""))
        }
        // Paused: your own block list still works, nothing else does.
        if (paused) {
            val top = hits.firstOrNull() ?: return PAUSED
            return Verdict(top.action, top.rule, top.reason)
        }

        if (call.verification == Verification.FAILED) {
            add(Rule.SPOOFED, "Your carrier couldn't verify this caller ID")
        }
        if (enabled(Rule.FTC)) {
            sources.ftcReports(number)
                ?.takeIf { it.reports >= config.ftcMinReports }
                ?.let { add(Rule.FTC, describeFtc(it)) }
        }
        if (enabled(Rule.NEIGHBOR)) {
            neighborReason(number, config)?.let { add(Rule.NEIGHBOR, it) }
        }
        PhoneNumbers.areaCode(number)?.takeIf { it in ONE_RING_AREA_CODES }?.let {
            add(Rule.ONE_RING, "Area code $it is used in one-ring scams")
        }
        if (PhoneNumbers.isInternational(number)) {
            add(Rule.INTERNATIONAL, "International number")
        }
        // The only network lookup, so skip it when the call is already being blocked.
        if (useNetwork && enabled(Rule.COMMUNITY) && hits.none { it.action == Action.BLOCK }) {
            sources.communityLookup(number)
                ?.takeIf { it.votes >= config.communityMinVotes }
                ?.let { add(Rule.COMMUNITY, "Reported as spam ${it.votes} times on PhoneBlock") }
        }
        if (quiet) add(Rule.QUIET_HOURS, "During your quiet hours")
        add(Rule.UNKNOWN, "Not in your contacts")

        val top = hits.maxByOrNull { it.action.ordinal }
            ?: return Verdict(Action.OFF, null, "No spam signals found")

        // Exceptions, checked only when the call would otherwise be stopped.
        if (blockMatch == null && config.allowCalledNumbers && sources.calledRecently(number)) {
            return Verdict(Action.OFF, null, "You called this number recently")
        }
        if (config.repeatWindowMinutes > 0 && hits.none { it.rule in REPEAT_CANT_OVERRIDE }) {
            val last = sources.lastCallAt(number)
            val window = config.repeatWindowMinutes * 60_000L
            if (last != null && now - last in REPEAT_MIN_GAP_MS..window) {
                val minutes = if (config.repeatWindowMinutes == 1) "a minute" else "${config.repeatWindowMinutes} minutes"
                return Verdict(Action.OFF, null, "Called again within $minutes, so it rang through")
            }
        }
        return Verdict(top.action, top.rule, top.reason)
    }

    private fun describeFtc(hit: FtcHit): String = buildString {
        append(if (hit.reports == 1) "Reported to the FTC once" else "Reported to the FTC ${hit.reports} times")
        hit.subject?.let { append(" · ").append(it) }
        if (hit.robocall) append(" · robocall")
    }

    private fun neighborReason(number: String, config: EngineConfig): String? {
        val mine = PhoneNumbers.normalize(config.myNumber)?.takeIf { PhoneNumbers.isNanp(it) } ?: return null
        if (!PhoneNumbers.isNanp(number)) return null
        if (number == mine) return "Caller ID shows your own number"
        return when (config.neighborMode) {
            NeighborMode.SAME_PREFIX ->
                if (number.take(6) == mine.take(6)) {
                    "Looks like your number (${number.take(3)}-${number.substring(3, 6)}-…)"
                } else null
            NeighborMode.SAME_AREA_CODE ->
                if (number.take(3) == mine.take(3)) "Same area code as you (${number.take(3)})" else null
        }
    }
}
