package io.github.weicheng14159.einknfc

/** How long each picture stays on the Wi-Fi frame: 3 seconds to 24 hours. */
object RotationInterval {
    const val MIN_S = 3
    const val MAX_S = 86_400
    const val DEFAULT_S = 300

    enum class Unit(val label: String, val seconds: Int) {
        SEC("sec", 1),
        MIN("min", 60),
        HOUR("hour", 3_600),
    }

    /** [seconds] when the text is a valid interval, otherwise an [error] to show. */
    data class Parsed(val seconds: Int?, val error: String?)

    fun parse(text: String, unit: Unit): Parsed {
        val value = text.trim().takeIf { it.all(Char::isDigit) }?.toIntOrNull()
            ?: return Parsed(null, "Enter a whole number")
        val seconds = value.toLong() * unit.seconds
        return when {
            seconds < MIN_S -> Parsed(null, "At least 3 seconds")
            seconds > MAX_S -> Parsed(null, "At most 24 hours")
            else -> Parsed(seconds.toInt(), null)
        }
    }

    /** The largest unit that divides [seconds] exactly, e.g. 300 -> 5 min, 90 -> 90 sec. */
    fun split(seconds: Int): Pair<Int, Unit> {
        val unit = Unit.entries.last { seconds % it.seconds == 0 }
        return seconds / unit.seconds to unit
    }

    /** "3 sec", "5 min", "1 hour", "6 hours". */
    fun label(seconds: Int): String {
        val (value, unit) = split(seconds)
        val name = if (unit == Unit.HOUR && value != 1) "hours" else unit.label
        return "$value $name"
    }

    fun clamp(seconds: Int): Int = seconds.coerceIn(MIN_S, MAX_S)
}
