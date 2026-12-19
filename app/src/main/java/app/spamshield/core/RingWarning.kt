package app.spamshield.core

/** The pop-up shown while a silenced call is ringing, like the label other blockers put on the call screen. */
data class RingWarning(val title: String, val text: String) {
    companion object {
        /** Returns null for calls that aren't silenced, since only those get a warning. */
        fun of(number: String?, verdict: Verdict): RingWarning? {
            if (verdict.action != Action.SILENCE) return null
            val category = verdict.rule?.category ?: "Possible spam"
            val title = if (number == null) category else "$category · ${PhoneNumbers.display(number)}"
            return RingWarning(title, "Ringing silently · ${verdict.reason}")
        }
    }
}
