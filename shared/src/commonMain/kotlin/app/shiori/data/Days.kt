package app.shiori.data

/** A day where the user is. [weekday] is 1 for Monday, [count] grows by one a day. */
data class Day(val year: Int, val month: Int, val day: Int, val weekday: Int, val count: Long) {
    /** 4 January 2027 is 20270104. */
    val number get() = year * 10_000 + month * 100 + day

    fun label(today: Day): String = when (count - today.count) {
        0L -> "Today"
        1L -> "Tomorrow"
        -1L -> "Yesterday"
        in 2..6 -> WEEKDAYS[weekday - 1]
        else -> "${WEEKDAYS[weekday - 1].take(3)} $day ${MONTHS[month - 1]}"
    }

    companion object {
        val WEEKDAYS = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        val MONTHS = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September", "October", "November", "December")
        fun today() = localDay(nowSeconds())
        /** "4 January 2027", or less when only the year or month is known. */
        fun text(number: Int): String = listOfNotNull((number % 100).takeIf { it > 0 }, MONTHS.getOrNull(number / 100 % 100 - 1), number / 10_000).joinToString(" ")
    }
}

expect fun localDay(seconds: Long): Day
/** The time of day, the way this phone writes it. */
expect fun clockTime(seconds: Long): String
