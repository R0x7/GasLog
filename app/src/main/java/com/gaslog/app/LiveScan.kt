package com.gaslog.app

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToLong

/**
 * Live scan: picks the fill-up numbers out of the text the on-device recognizer sees in each camera frame.
 * Plain Kotlin (no Android), so it can be unit-tested.
 *
 * Nothing is trusted from a single frame. Each frame "votes", and a value is locked in only after it has
 * been seen several times. Strong clues — the pump math adding up (price × gallons = total), a mileage
 * just above the last fill-up, a Trip A that matches the odometer change — count double.
 */
enum class LiveField(val title: String, val decimals: Int, val pump: Boolean) {
    PPG("\$/gal", 3, true),
    GALLONS("Gallons", 3, true),
    COST("Cost \$", 2, true),
    OCTANE("Octane", 0, true),
    ODO("Odometer", 0, false),
    TRIP_A("Trip A", 1, false),
}

/** One recognized line of text and its box (any coordinate space, y pointing down). */
data class OcrLine(val text: String, val left: Float, val top: Float, val right: Float, val bottom: Float) {
    val cx get() = (left + right) / 2f
    val cy get() = (top + bottom) / 2f
    val height get() = (bottom - top).coerceAtLeast(1f)
}

/**
 * The reader expects text that runs left to right. With the phone held sideways the boxes arrive turned by a
 * quarter: [quarterTurn] says how the text runs on screen (from a line's first two corners) and [turned]
 * turns a box into the text's own frame — or back again with `turned(4 - q)`.
 */
fun quarterTurn(dx: Float, dy: Float): Int = if (abs(dx) >= abs(dy)) (if (dx >= 0) 0 else 2) else (if (dy > 0) 1 else 3)

fun OcrLine.turned(q: Int): OcrLine = when (q and 3) {
    1 -> OcrLine(text, top, -right, bottom, -left)
    2 -> OcrLine(text, -right, -bottom, -left, -top)
    3 -> OcrLine(text, -bottom, left, -top, right)
    else -> this
}

/** What we already know that helps tell the numbers apart. */
data class LiveHint(
    val lastOdo: Double? = null,  // odometer at the previous fill-up
    val lastPpg: Double? = null,  // price per gallon last time
    val odoNow: Double? = null,   // odometer already locked in this scan
)

/**
 * A value one frame suggests for one field. [weight] 1 = weak clue, 2 = strong, 3 = odometer and Trip A that
 * check each other out. [partial]: a Trip A read without its tenths ("106" for 106.7).
 */
data class Pick(val field: LiveField, val value: Double, val weight: Int, val line: OcrLine, val partial: Boolean = false)

internal enum class Label { PPG, GALLONS, COST, OCTANE, ODO, TRIP_A, DIST, IGNORE }

internal data class NumToken(
    val value: Double,
    val decimals: Int,
    val digits: Int,
    val dollar: Boolean,
    val label: Label?,
    val line: OcrLine,
    val leadingZero: Boolean = false,
)

object LiveReader {
    // 123,456 · 5.879 · 8,021 (decimal comma) · $45.20 · 192.6
    private val NUMBER = Regex("(\\$\\s?)?(\\d{1,3}(?:,\\d{3})+|\\d+)(?:[.,](\\d{1,3}))?(?!\\d)")
    private val LOOKALIKE = mapOf('O' to '0', 'o' to '0', 'D' to '0', 'I' to '1', 'l' to '1', '|' to '1', 'S' to '5', 'B' to '8', 'Z' to '2')
    private const val LOOK = "ODIlSBZo|"
    // A run of digits and look-alike letters, not starting mid-word (so "mile" or "ODO" stay as they are).
    private val DIGITISH = Regex("(?<![A-Za-z])[0-9$LOOK.,$]+")
    private val SPACED = Regex("(?<!\\S)[0-9$LOOK](?: [0-9$LOOK]){2,}(?!\\S)")
    // "106 7" → 106.7 (a lone last digit is the tenths); "1 2" or "20 4" style pairs elsewhere are left alone.
    private val TENTHS = Regex("(?<![\\d.,])(\\d{2,4}) (\\d)(?![\\d.,])")
    private val DISTANCES = setOf(Label.ODO, Label.TRIP_A, Label.IGNORE)
    private val SHORT_NUMBER = Regex("\\d{1,4}")
    private val ONE_DIGIT = Regex("\\d")
    // km/L, km/h, mi/kWh: a rate, not a distance.
    private val RATE = Regex("^(MI|KM)[A-Z]*/")
    private val LONE_B = Regex("\\W*[Bb]\\W*")
    private val NAMES_A = Regex("(?i)\\bA\\b")
    // "ODO52318": the O's would be taken for zeros.
    private val ODO_STUCK = Regex("(?i)\\b(ODO)(?=\\d)")
    // 12:45, 12/03/2026
    private val CLOCK = Regex("(?<![\\d.,])\\d{1,2}:\\d{2}(?::\\d{2})?(?![\\d.,])|(?<![\\d.,])\\d{1,2}/\\d{1,2}/\\d{2,4}(?![\\d.,])")

    fun analyze(lines: List<OcrLine>, hint: LiveHint): List<Pick> {
        val tokens = tokens(mergeTenths(lines))
        val out = mutableListOf<Pick>()
        out += pump(tokens, hint)
        octane(tokens)?.let { out += it }
        var odo = odometer(tokens, hint)
        var trip = trip(tokens, hint, odo)
        // The dash's own cross-check, like the pump math: odometer − last fill-up = Trip A, both in this frame.
        if (odo != null && trip != null && hint.lastOdo != null && abs(odo.value - hint.lastOdo - trip.value) <= 3) {
            odo = odo.copy(weight = 3)
            if (!trip.partial) trip = trip.copy(weight = 3)
        }
        odo?.let { out += it }
        trip?.let { out += it }
        return out
    }

    /**
     * A lone digit right after a short number on the same row is the tenths: a trip meter's last drum (often
     * white or red, read as its own line) or a seven-segment display whose decimal point wasn't seen.
     */
    internal fun mergeTenths(lines: List<OcrLine>): List<OcrLine> {
        val used = mutableSetOf<OcrLine>()
        val out = mutableListOf<OcrLine>()
        for (left in lines) {
            if (left in used) continue
            val lt = fixDigits(left.text).trim()
            val right = if (SHORT_NUMBER.matches(lt)) lines.firstOrNull { r ->
                r !== left && r !in used && ONE_DIGIT.matches(fixDigits(r.text).trim()) &&
                    abs(r.cy - left.cy) < left.height * 0.35f &&
                    r.height in left.height * 0.6f..left.height * 1.5f &&
                    r.left - left.right in -left.height * 0.2f..left.height * 0.9f
            } else null
            if (right == null) {
                out += left
            } else {
                used += right
                out += OcrLine("$lt.${fixDigits(right.text).trim()}", left.left, minOf(left.top, right.top), right.right, maxOf(left.bottom, right.bottom))
            }
        }
        return out.filter { it !in used }
    }

    /* ───────── reading the text ───────── */

    internal fun tokens(lines: List<OcrLine>): List<NumToken> {
        val rawLabels = lines.filter { !it.text.any(Char::isDigit) }.mapNotNull { l -> labelOf(l.text)?.let { l to it } }
        // "TRIP" and the boxed "B" beside or under it often come back as two lines: that's Trip B, not Trip A.
        val labelLines = rawLabels.map { (l, label) ->
            val tripB = label == Label.TRIP_A && !NAMES_A.containsMatchIn(l.text) &&
                rawLabels.any { (o, _) -> LONE_B.matches(o.text) && hypot(o.cx - l.cx, o.cy - l.cy) <= l.height * 2.5f }
            l to if (tripB) Label.IGNORE else label
        }
        val out = mutableListOf<NumToken>()
        for (line in lines) {
            val text = fixDigits(joinSpaced(line.text.replace(ODO_STUCK, "$1 "))).replace(CLOCK, " ").replace(TENTHS, "$1.$2")
            val matches = NUMBER.findAll(text).toList()
            matches.forEachIndexed { i, m ->
                val whole = m.groupValues[2]
                val frac = m.groupValues[3]
                // "123,456" is thousands; "5,879" reads as thousands too, but a pump price that way fails the
                // pump math and is simply ignored.
                val value = (whole.replace(",", "") + if (frac.isNotEmpty()) ".$frac" else "").toDoubleOrNull() ?: return@forEachIndexed
                val before = text.substring(if (i == 0) 0 else matches[i - 1].range.last + 1, m.range.first)
                val after = text.substring(m.range.last + 1, if (i == matches.lastIndex) text.length else matches[i + 1].range.first)
                // A unit right after the number decides, except "mi"/"km": that only says it's a distance, and a
                // label ("TRIP A", "ODO", "RANGE") beside or above it says which one.
                val unit = unitOf(after)
                // Only an odometer runs to five whole digits: a TRIP, RANGE or AVG label beside one is another number's.
                val long = frac.isEmpty() && whole.count(Char::isDigit) >= 5
                val fits = { l: Label -> !long || l == Label.ODO }
                val label = when {
                    before.endsWith("x") || before.endsWith("X") || before.endsWith("×") -> Label.IGNORE // tach "x1000"
                    unit != null && unit != Label.DIST -> unit
                    else -> labelOf(before) ?: labelOf(after)?.takeIf(fits)
                        ?: nearestLabel(line, labelLines.filter { fits(it.second) })?.takeIf { unit == null || it in DISTANCES }
                        ?: unit
                }
                out += NumToken(
                    value = value,
                    decimals = frac.length,
                    digits = whole.count(Char::isDigit) + frac.length,
                    dollar = m.groupValues[1].isNotEmpty() || before.trimEnd().endsWith("$"),
                    label = label,
                    line = line,
                    leadingZero = whole.length > 1 && whole.startsWith("0"),
                )
            }
        }
        return out
    }

    /**
     * Fixes letters the recognizer often reads instead of digits, only in runs that are mostly digits — also
     * when a unit is stuck on the end ("14O.4mile").
     */
    internal fun fixDigits(text: String): String = DIGITISH.replace(text) { m ->
        val run = m.value
        if (run.count(Char::isDigit) >= 2) run.map { LOOKALIKE[it] ?: it }.joinToString("") else run
    }

    /** "1 0 6 7": the separate windows of a mechanical counter, read one digit at a time. */
    internal fun joinSpaced(text: String): String = SPACED.replace(text) { m ->
        if (m.value.count(Char::isDigit) >= 2) m.value.replace(" ", "") else m.value
    }

    private fun unitOf(after: String): Label? {
        val t = after.trim().uppercase()
        return when {
            t.startsWith("MPG") || t.startsWith("L/100") || t.startsWith("°") || t.startsWith("R/MIN") || t.startsWith("RPM") ||
                t.startsWith("MPH") || t.startsWith("MIN") || RATE.containsMatchIn(t) -> Label.IGNORE
            t.startsWith("/G") || t.startsWith("PER G") -> Label.PPG
            t.startsWith("GAL") || t == "G" -> Label.GALLONS
            t.startsWith("MI") || t.startsWith("KM") -> Label.DIST
            else -> null
        }
    }

    internal fun labelOf(text: String): Label? {
        val t = " " + text.uppercase().replace(Regex("[^A-Z$/ ]"), " ") + " "
        return when {
            // Whole words only ("ORANGE", "ATTEMPT", "STRIPE", "ILLEGAL" are not labels); a lone A or B counts only
            // as the last word ("TRIP [A]", "A"), not inside a sentence ("WOULD YOU LIKE A RECEIPT").
            Regex("\\bRANGE|MPG|AVG|AVERAGE|EMPTY|\\bDTE\\b|\\bTEMP|\\bECO\\b|TRIP\\s*B\\b|\\sB\\s+$|FUEL ONLY").containsMatchIn(t) -> Label.IGNORE
            Regex("\\bODO").containsMatchIn(t) -> Label.ODO
            Regex("TRIP\\s*A\\b|\\sA\\s+$|\\bTRIP(METER)?\\b").containsMatchIn(t) -> Label.TRIP_A
            Regex("PRICE|PER\\s*GAL|/\\s*GAL|/\\s*G\\b|UNIT").containsMatchIn(t) -> Label.PPG
            Regex("\\bGAL|VOLUME|LITRE|LITER").containsMatchIn(t) -> Label.GALLONS
            Regex("SALE|TOTAL|AMOUNT|DOLLARS").containsMatchIn(t) -> Label.COST
            Regex("OCTANE|UNLEADED|REGULAR|\\sPLUS\\s|PREMIUM|SUPER|\\sMID").containsMatchIn(t) -> Label.OCTANE
            else -> null
        }
    }

    /** A label on its own line ("PRICE PER GALLON") applies to the nearest number, within a few line heights. */
    private fun nearestLabel(line: OcrLine, labels: List<Pair<OcrLine, Label>>): Label? {
        val h = line.height
        return labels
            .map { (l, label) -> hypot((l.cx - line.cx) / (h * 2f), (l.cy - line.cy) / h) to label }
            .filter { it.first <= 3f }
            .minByOrNull { it.first }
            ?.second
    }

    /* ───────── finding each field ───────── */

    private val PUMP_LABELS = setOf(null, Label.PPG, Label.GALLONS, Label.COST, Label.OCTANE)

    /** Price × gallons = total is the best clue on a pump: find the three numbers that multiply out. */
    private fun pump(tokens: List<NumToken>, hint: LiveHint): List<Pick> {
        // With the labels first. If they get in the way of the math (a label read off the next row, a grade
        // name beside the price), the math alone decides.
        triple(tokens, hint, strict = true)?.let { return it }
        triple(tokens, hint, strict = false)?.let { return it }
        // No complete set in view: fall back to labeled numbers (weak). Several prices in view (grades, cash
        // and credit) can't be told apart without the math.
        val out = mutableListOf<Pick>()
        val prices = tokens.filter { it.label == Label.PPG && it.decimals >= 2 && it.value in 1.0..12.0 }
        if (prices.map { it.value }.distinct().size == 1) out += Pick(LiveField.PPG, prices[0].value, 1, prices[0].line)
        tokens.firstOrNull { it.label == Label.GALLONS && it.decimals >= 2 && it.value in 0.1..80.0 && !it.dollar }
            ?.let { out += Pick(LiveField.GALLONS, it.value, 1, it.line) }
        tokens.firstOrNull { it.label == Label.COST && it.decimals == 2 && it.value in 0.5..500.0 }
            ?.let { out += Pick(LiveField.COST, it.value, 1, it.line) }
        return out
    }

    /**
     * A number as one of the pump's three: as read, or a guess — [tenths]: "4.59" beside a small printed 9/10 is
     * 4.599; [implied]: the decimal point the display's small dot lost, put back only in a number that carries
     * the label for that role, and only if the math then comes out to the cent.
     */
    private class PumpNum(val t: NumToken, val value: Double, val decimals: Int, val implied: Boolean = false, val tenths: Boolean = false)

    private fun pumpNums(t: NumToken, role: Label): List<PumpNum> = when {
        t.decimals == 2 && role == Label.PPG ->
            listOf(PumpNum(t, t.value, 2), PumpNum(t, (t.value * 1000 + 9).roundToLong() / 1000.0, 2, tenths = true))
        t.decimals > 0 -> listOf(PumpNum(t, t.value, t.decimals))
        role == Label.COST && (t.label == role || t.dollar) && t.digits in 3..5 -> listOf(PumpNum(t, t.value / 100, 2, true)) // "$ 4716"
        role == Label.GALLONS && t.label == role && t.digits in 4..5 -> listOf(PumpNum(t, t.value / 1000, 3, true))          // "8021", "8,021"
        role == Label.PPG && t.label == role && t.digits == 4 -> listOf(PumpNum(t, t.value / 1000, 3, true))                 // "5879"
        else -> emptyList()
    }

    private fun triple(tokens: List<NumToken>, hint: LiveHint, strict: Boolean): List<Pick>? {
        val nums = tokens.filter { it.label in PUMP_LABELS }
        fun nine(v: Double, decimals: Int = 3) = decimals == 3 && (v * 1000).roundToLong() % 10 == 9L
        fun role(role: Label) = nums.filter { !strict || it.label == null || it.label == role }.flatMap { pumpNums(it, role) }
        val prices = role(Label.PPG).filter { it.value in 1.0..12.0 }
        val gallons = role(Label.GALLONS).filter { it.value in 0.1..80.0 && !it.t.dollar }
        val costs = role(Label.COST).filter { it.value in 0.5..500.0 }
        var best: List<Pick>? = null
        var bestScore = Double.NEGATIVE_INFINITY
        for (p in prices) for (g in gallons) {
            if (g.t === p.t) continue
            for (c in costs) {
                if (c.t === p.t || c.t === g.t) continue
                // No 9/10 guess for a number paired with "gallons" that look like the price themselves: that's the
                // gallons with their last digit missed ("7.90" beside 5.789), not a price.
                if (p.tenths && p.t.label != Label.PPG && g.value <= 12.0 && nine(g.value, g.decimals)) continue
                val implied = listOf(p, g, c).count { it.implied }
                val err = abs(p.value * g.value - c.value)
                // The pump rounds the total to the cent. Only a set read as it stands, whose labels don't contradict
                // it, may be a little off (gallons shown to 2 decimals), and then it's a weak vote.
                val exact = err <= 0.006
                if (!exact && (!strict || implied > 0 || err > 0.02 + c.value * 0.0005)) continue
                var score = -err * 20 - implied
                // Labels speak for a set unless it uses a number against its own label (possible on the second pass
                // only): then they've shown they can't be trusted here. A grade name on a price doesn't count.
                val clash = listOf(p.t.label to Label.PPG, g.t.label to Label.GALLONS, c.t.label to Label.COST)
                    .any { (label, role) -> label != null && label != Label.OCTANE && label != role }
                if (!clash) {
                    if (p.t.label == Label.PPG) score += 2
                    if (g.t.label == Label.GALLONS) score += 2
                    if (c.t.label == Label.COST) score += 2
                }
                if (c.t.dollar) score += 1
                if (c.decimals == 2) score += 1
                if (p.decimals == 3) score += 0.5
                if (g.decimals == 3) score += 0.5
                // Price and gallons multiply the same either way round. US prices end in 9/10 of a cent (unless
                // last time's price shows they don't here); then last time's price; else assume the tank took more
                // gallons than the price in dollars.
                val lastPpg = hint.lastPpg
                if (nine(p.value, p.decimals) && !nine(g.value, g.decimals) && (lastPpg == null || nine(lastPpg))) score += 1.5
                val pFirst = if (lastPpg != null) abs(p.value - lastPpg) <= abs(g.value - lastPpg) else p.value <= g.value
                if (pFirst) score += 1
                if (score > bestScore) {
                    bestScore = score
                    val w = if (exact && implied == 0) 2 else 1
                    best = listOf(
                        Pick(LiveField.PPG, p.value, w, p.t.line),
                        Pick(LiveField.GALLONS, g.value, w, g.t.line),
                        Pick(LiveField.COST, c.value, w, c.t.line),
                    )
                }
            }
        }
        return best
    }

    /** The grade, when exactly one is in view. With several (87 · 89 · 91) there's no telling which was bought. */
    private fun octane(tokens: List<NumToken>): Pick? =
        tokens.filter { it.label == Label.OCTANE && it.decimals == 0 && it.value in 85.0..100.0 }
            .takeIf { all -> all.map { it.value }.distinct().size == 1 }
            ?.let { Pick(LiveField.OCTANE, it[0].value, 1, it[0].line) }

    private val NOT_ODO = setOf(Label.IGNORE, Label.OCTANE, Label.PPG, Label.GALLONS, Label.COST, Label.TRIP_A)

    private fun odometer(tokens: List<NumToken>, hint: LiveHint): Pick? {
        val last = hint.lastOdo
        return tokens
            // A "TRIP A" label nearby can't make a 5-digit number a trip.
            .filter { it.decimals == 0 && it.digits in 3..7 && !it.dollar && (it.label !in NOT_ODO || (it.label == Label.TRIP_A && it.digits >= 5)) }
            .filter { last == null || it.value >= last } // an odometer doesn't go back: "ODO 5231" is cut off by the frame edge
            .mapNotNull { t ->
                val nearLast = last != null && t.value > last && t.value <= last + 1500
                // Mechanical and older digital odometers pad with zeros ("054444"); a trip counter stacked right
                // above or below is the other giveaway on a dash with no labels.
                val looksOdo = t.digits >= 5 && (t.leadingZero || tripDrum(t, tokens) != null)
                val weight = when {
                    t.label == Label.ODO && (last == null || nearLast) -> 2
                    t.label == Label.ODO -> 1
                    nearLast && t.label == Label.DIST -> 2
                    nearLast -> 1
                    // Further on than that (fill-ups not logged): still fine if it looks like an odometer.
                    (last == null || t.value > last) && t.label == Label.DIST && t.digits >= 4 -> 1
                    (last == null || t.value > last) && looksOdo -> 1
                    else -> 0
                }
                if (weight > 0) Pick(LiveField.ODO, t.value, weight, t.line) else null
            }
            .maxByOrNull { it.weight }
    }

    private val NOT_TRIP = setOf(Label.IGNORE, Label.OCTANE, Label.PPG, Label.GALLONS, Label.COST, Label.ODO)

    /**
     * The values a number could stand for as Trip A:
     *  - 312.4 as read;
     *  - 1067 → 106.7: four digits with no point is a mechanical trip counter (its last drum is tenths, no
     *    decimal point is printed) or a seven-segment display whose point wasn't picked up;
     *  - 106 → 106: the tenths drum hidden behind the needle or not read at all.
     */
    private fun tripValues(t: NumToken): List<Pair<Double, Boolean>> = when {
        t.decimals == 1 -> listOf(t.value to true)
        t.decimals == 0 && t.digits == 4 -> listOf(t.value / 10 to true)
        t.decimals == 0 && t.digits in 2..3 -> listOf(t.value to false)
        else -> emptyList()
    }

    /** A short counter stacked above or below a long one, both drawn the same size: a trip meter by the odometer. */
    private fun tripDrum(odo: NumToken, tokens: List<NumToken>): NumToken? = tokens.firstOrNull { t ->
        t.line !== odo.line && t.label !in NOT_TRIP && !t.dollar &&
            ((t.decimals == 0 && t.digits == 4) || t.decimals == 1) &&
            t.line.height in odo.line.height * 0.5f..odo.line.height * 2f &&
            abs(t.line.cy - odo.line.cy) in odo.line.height * 0.8f..odo.line.height * 8f &&
            minOf(t.line.right, odo.line.right) - maxOf(t.line.left, odo.line.left) >=
            0.5f * minOf(t.line.right - t.line.left, odo.line.right - odo.line.left)
    }

    private fun trip(tokens: List<NumToken>, hint: LiveHint, odo: Pick?): Pick? {
        // The odometer read in this frame counts as much as the locked one: a wrong lock must not starve Trip A.
        val expected = if (hint.lastOdo == null) emptyList() else listOfNotNull(hint.odoNow, odo?.value).map { it - hint.lastOdo }.filter { it > 0 }
        val drums = tokens
            .filter { it.decimals == 0 && it.digits in 5..7 && it.label !in NOT_ODO && !it.dollar }
            .mapNotNull { tripDrum(it, tokens) }
            .toSet()
        return tokens
            // The number just taken as the odometer isn't also the trip ("3012 mi" → 301.2).
            .filter { it.label !in NOT_TRIP && !it.dollar && !(odo != null && it.line === odo.line && it.value == odo.value) }
            .flatMap { t -> tripValues(t).map { (v, complete) -> Triple(t, v, complete) } }
            .filter { (_, v, _) -> v in 0.1..1999.9 }
            .mapNotNull { (t, v, complete) ->
                // Gauge scale numbers (20, 40 … 140) are round; a bare round number isn't trusted as a trip.
                val bare = !complete && t.label != Label.TRIP_A && t !in drums && v % 10.0 == 0.0
                var w = 0
                // A digital trip always shows its tenths: a labelled whole number ("A" beside a 60 on the dial) gets nothing for the label.
                if (t.label == Label.TRIP_A && complete) w += 2
                if (!bare && expected.any { abs(v - it) <= 3 }) w += 2
                if (t in drums && complete) w += 1
                if (t.label == Label.DIST && t.decimals == 1) w += 1
                // No tenths read: never a strong vote, and a full reading in the same frame wins.
                if (w >= 1) Triple(w, complete, Pick(LiveField.TRIP_A, v, if (complete) w.coerceAtMost(2) else 1, t.line, partial = !complete)) else null
            }
            .maxWithOrNull(compareBy({ it.first }, { it.second }))?.third
    }
}

/**
 * Collects picks across frames and locks a value once it has been seen enough.
 *
 * A value locks when, in the last [windowMs]: its votes add up to [needed], they are spread over at least
 * [spanMs] (two frames a few milliseconds apart are the same picture, not two readings), and it leads the
 * runner-up by [needed]. A lock is replaced only for a reason, by a value that passes the same test: stronger
 * evidence (a higher weight; a pump set over single numbers), the tenths of a Trip A, or the same sale gone
 * further on the pump (topping off).
 */
class LiveVotes(private val windowMs: Long = 3000, private val needed: Int = 4, private val spanMs: Long = 400) {
    private class Frame(val at: Long, val picks: List<Pick>)
    private class Vote(val key: List<Long>, val picks: List<Pick>, val at: Long)
    private class Lock(val pick: Pick, val set: Boolean)

    private val pump = listOf(LiveField.PPG, LiveField.GALLONS, LiveField.COST)
    private val history = ArrayDeque<Frame>()
    private val rejected = mutableSetOf<Pair<LiveField, Long>>()        // values tapped away: never locked again
    private val since = mutableMapOf<LiveField, Long>()                 // only frames after this count
    private val locks = linkedMapOf<LiveField, Lock>()
    val locked: Map<LiveField, Double> get() = locks.mapValues { it.value.pick.value }

    /** Adds one frame taken at [at] (ms, any monotonic clock); returns the fields that locked or changed. */
    fun add(picks: List<Pick>, at: Long): Set<LiveField> {
        history.addLast(Frame(at, picks))
        // The last few frames count however old they are: a slow phone takes over 3 s to read a number four times.
        while (history.size > 8 && history.first().at < at - windowMs) history.removeFirst()
        val newly = mutableSetOf<LiveField>()

        // Pump: price, gallons and total that multiply out in one frame vote as one set and lock as one.
        val from = pump.maxOf { since[it] ?: Long.MIN_VALUE }
        val sets = history.filter { it.at > from }.mapNotNull { f ->
            val set = pump.map { field -> f.picks.firstOrNull { it.field == field && it.weight >= 2 } ?: return@mapNotNull null }
            Vote(set.map { key(it.field, it.value) }, set, f.at)
        }
        // A rejected value still counts against the others: while it is what the camera mostly reads, nothing locks.
        winner(sets)?.takeIf { w -> pump.indices.none { (pump[it] to w.key[it]) in rejected } }?.let { w ->
            val held = pump.map { locks[it] }
            val isSet = held.all { it?.set == true }
            // Numbers locked one by one give way to a set. A locked set only moves on with its own sale — same
            // price, more gallons, a higher total (topping off) — so the next pump over can't replace it.
            val grew = isSet && held[0]!!.pick.value == w.picks[0].value &&
                w.picks[1].value > held[1]!!.pick.value && w.picks[2].value > held[2]!!.pick.value
            if (!isSet || grew) pump.forEachIndexed { i, field ->
                if (held[i]?.pick?.value != w.picks[i].value) newly += field
                locks[field] = Lock(w.picks[i], set = true)
                since[field] = at
            }
        }

        for (field in LiveField.entries) {
            val cur = locks[field]
            if (cur?.set == true) continue
            val seen = history.filter { it.at > (since[field] ?: Long.MIN_VALUE) }
                .flatMap { f -> f.picks.filter { it.field == field && (field !in pump || it.weight < 2) }.map { f.at to it } }
            // "106" (tenths not read) backs up every "106.x" in view instead of competing with it.
            val whole = seen.filter { !it.second.partial }.map { it.second.value }.distinct()
            val votes = seen.flatMap { (t, p) ->
                val full = if (p.partial) whole.filter { Math.floor(it) == p.value && it != p.value } else emptyList()
                if (full.isEmpty()) listOf(Vote(listOf(key(field, p.value)), listOf(p), t))
                else full.map { v -> Vote(listOf(key(field, v)), listOf(p.copy(value = v, partial = false)), t) }
            }
            val w = winner(votes)?.takeIf { (field to it.key[0]) !in rejected }?.picks?.first() ?: continue
            val stronger = cur != null && w.weight > cur.pick.weight && !(w.partial && !cur.pick.partial)
            // The tenths of a Trip A: the locked value isn't read at all any more (one locked without tenths counts
            // as not read once a full reading with the same miles is in view) and this one reads steadily.
            val tenths = cur != null && field == LiveField.TRIP_A && !w.partial &&
                Math.floor(w.value) == Math.floor(cur.pick.value) && votes.none { it.key[0] == key(field, cur.pick.value) }
            if (cur != null && cur.pick.value == w.value) {
                if (stronger) locks[field] = Lock(w, set = false) // same value, now better backed
            } else if (cur == null || stronger || tenths) {
                // Earlier frames still count: a challenger has to lead the locked value over the whole window.
                locks[field] = Lock(w, set = false)
                newly += field
            }
        }
        return newly
    }

    /** The value (or pump set) with enough votes, spread over time, and a clear lead; its strongest picks. */
    private fun winner(votes: List<Vote>): Vote? {
        val groups = votes.groupBy { it.key }.values.sortedByDescending { g -> g.sumOf { v -> v.picks.minOf { it.weight } } }
        val best = groups.firstOrNull() ?: return null
        val sum = best.sumOf { v -> v.picks.minOf { it.weight } }
        val second = groups.getOrNull(1)?.sumOf { v -> v.picks.minOf { it.weight } } ?: 0
        if (sum < needed || sum - second < needed || best.last().at - best.first().at < spanMs) return null
        return best.maxBy { v -> v.picks.minOf { it.weight } }
    }

    /**
     * "That's wrong": never lock this value again, and start from fresh frames. The other two numbers of a pump
     * set are dropped with it (they were read as one), but not banned.
     */
    fun reject(field: LiveField) {
        val lock = locks[field] ?: return
        rejected += field to key(field, lock.pick.value)
        val now = history.lastOrNull()?.at ?: 0
        (if (lock.set) pump else listOf(field)).forEach { locks.remove(it); since[it] = now }
    }

    private fun key(field: LiveField, v: Double): Long {
        var scale = 1.0
        repeat(field.decimals) { scale *= 10 }
        return (v * scale).roundToLong()
    }
}
