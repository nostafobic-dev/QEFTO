package dev.nostafobic.qefto.phonecopy

/**
 * Whether two phone numbers are the same one written in two ways: "+880 1712-345678" on one phone, "01712345678" on the
 * other. Compared by their last digits, as long as enough of them are there; short ones (121, 16247) only as they are.
 */
internal object SameNumber {
    /** The digits that count: without what people put between them, the 00 or + in front, and a leading 0. */
    fun digits(number: String): String = number.map { c -> if (c.isDigit()) Character.getNumericValue(c).toString() else if (c == '*' || c == '#') c.toString() else "" }.joinToString("")
        .let { if (it.length > 7) it.trimStart('0') else it }

    fun same(a: String, b: String): Boolean {
        val x = digits(a); val y = digits(b)
        if (x.isEmpty() || y.isEmpty()) return false
        if (x == y) return true
        val (short, long) = if (x.length <= y.length) x to y else y to x
        // A country's code is one to three digits; a longer difference is another number that happens to end alike.
        return short.length >= ENOUGH && long.length - short.length <= 3 && long.endsWith(short)
    }

    /** What two writings of one number have in common, for looking it up in a set. */
    fun key(number: String): String = digits(number).let { if (it.length >= ENOUGH) it.takeLast(ENOUGH) else it }

    private const val ENOUGH = 8
}
