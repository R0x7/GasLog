package com.gaslog.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveReaderTest {
    private var y = 0f
    private fun line(text: String, x: Float = 0f): OcrLine {
        y += 60f
        return OcrLine(text, x, y, x + 300f, y + 40f)
    }

    private fun List<Pick>.value(f: LiveField) = firstOrNull { it.field == f }?.value

    @Test
    fun pumpMathFindsAllThree() {
        val picks = LiveReader.analyze(
            listOf(line("TOTAL SALE"), line("$ 47.16"), line("GALLONS"), line("8.021"), line("PRICE PER GALLON"), line("5.879")),
            LiveHint(),
        )
        assertEquals(5.879, picks.value(LiveField.PPG)!!, 1e-9)
        assertEquals(8.021, picks.value(LiveField.GALLONS)!!, 1e-9)
        assertEquals(47.16, picks.value(LiveField.COST)!!, 1e-9)
        assertTrue(picks.all { it.weight == 2 })
    }

    @Test
    fun pumpMathWithoutLabelsUsesLastPrice() {
        // A small 3-gallon top-up: price and gallons are both plausible prices; last price decides.
        val picks = LiveReader.analyze(listOf(line("17.64"), line("3.000"), line("5.879")), LiveHint(lastPpg = 5.6))
        assertEquals(5.879, picks.value(LiveField.PPG)!!, 1e-9)
        assertEquals(3.0, picks.value(LiveField.GALLONS)!!, 1e-9)
    }

    @Test
    fun lookalikeLettersAreFixed() {
        val picks = LiveReader.analyze(listOf(line("47.I6"), line("8.O21"), line("5.879")), LiveHint())
        assertEquals(47.16, picks.value(LiveField.COST)!!, 1e-9)
        assertEquals(8.021, picks.value(LiveField.GALLONS)!!, 1e-9)
    }

    @Test
    fun dashOdometerAndTripA() {
        val picks = LiveReader.analyze(
            listOf(line("ODO 52,318 mi"), line("TRIP A 312.4 mi"), line("TRIP B 1022.7"), line("AVG 31.2 MPG")),
            LiveHint(lastOdo = 52006.0),
        )
        assertEquals(52318.0, picks.value(LiveField.ODO)!!, 1e-9)
        assertEquals(312.4, picks.value(LiveField.TRIP_A)!!, 1e-9)
    }

    @Test
    fun unlabeledTripMatchesOdometerChange() {
        val picks = LiveReader.analyze(listOf(line("52318"), line("312.0"), line("31.2")), LiveHint(lastOdo = 52006.0))
        assertEquals(52318.0, picks.value(LiveField.ODO)!!, 1e-9)
        assertEquals(312.0, picks.value(LiveField.TRIP_A)!!, 1e-9)
    }

    @Test
    fun tripBAndAverageAreIgnored() {
        val picks = LiveReader.analyze(listOf(line("TRIP B 312.4"), line("31.2 MPG")), LiveHint())
        assertNull(picks.value(LiveField.TRIP_A))
    }

    @Test
    fun votesLockAfterRepeatedReadsAndRejectSticks() {
        val votes = LiveVotes()
        val l = line("x")
        val strong = listOf(Pick(LiveField.ODO, 52318.0, 2, l))
        var t = 0L
        assertTrue(votes.add(strong, t).isEmpty())
        t += 200; assertTrue(votes.add(strong, t).isEmpty())   // 200 ms apart: still the same glance
        t += 200; assertEquals(setOf(LiveField.ODO), votes.add(strong, t))
        votes.reject(LiveField.ODO)
        repeat(5) { t += 200; votes.add(strong, t) }
        assertNull(votes.locked[LiveField.ODO])
        val other = listOf(Pick(LiveField.ODO, 52319.0, 2, l))
        // The rejected value still counts against the new one until the new one clearly leads.
        repeat(6) { t += 200; votes.add(other, t) }
        assertNull(votes.locked[LiveField.ODO])
        t += 200; votes.add(other, t)
        assertEquals(52319.0, votes.locked[LiveField.ODO]!!, 1e-9)
    }

    /* ── Dashes from real photos: boxes are where the text sits in a 2000×1500 shot. ── */

    private fun at(text: String, l: Int, t: Int, r: Int, b: Int) = OcrLine(text, l.toFloat(), t.toFloat(), r.toFloat(), b.toFloat())

    /** 2014-ish Mazda3: LCD "TRIP [A] 140.4 mile" beside the tach, speedometer scales around it. */
    private fun mazda3(vararg trip: OcrLine) = listOf(
        at("x1000", 585, 765, 665, 790), at("r/min", 590, 790, 655, 810),
        at("3", 295, 875, 320, 900), at("4", 355, 845, 380, 870), at("5", 430, 835, 455, 860), at("6", 495, 850, 520, 880),
        at("1", 205, 975, 225, 1000), at("0", 195, 1035, 220, 1060),
        at("TRIP", 280, 1005, 350, 1030), at("A", 275, 1035, 300, 1058),
        *trip,
        at("20", 920, 850, 1000, 900), at("40", 955, 680, 1035, 730), at("60", 1075, 560, 1150, 610),
        at("80", 1245, 510, 1325, 560), at("mph", 1255, 565, 1315, 590), at("100", 1410, 560, 1500, 610),
        at("120", 1530, 680, 1615, 735), at("140", 1580, 840, 1665, 895), at("160", 1550, 1000, 1630, 1055),
        at("100", 1170, 670, 1220, 700), at("120 140", 1235, 645, 1365, 675), at("km/h", 1260, 678, 1320, 700),
        at("160", 1380, 670, 1430, 700), at("80", 1115, 710, 1160, 740), at("180", 1425, 720, 1475, 750),
        at("60", 1080, 765, 1120, 795), at("200", 1465, 775, 1510, 805), at("40", 1060, 835, 1100, 865),
        at("220", 1470, 840, 1525, 870), at("20", 1065, 900, 1105, 930), at("240", 1470, 905, 1525, 935),
    )

    @Test
    fun mazdaTripWithUnitStuckOn() {
        for (read in listOf("140.4mile", "140.4 mile", "14O.4mile", "I40.4 mile", "140 4mile")) {
            val picks = LiveReader.analyze(mazda3(at(read, 465, 1005, 675, 1058)), LiveHint())
            assertEquals(read, 140.4, picks.value(LiveField.TRIP_A)!!, 1e-9)
            assertEquals(read, 2, picks.first { it.field == LiveField.TRIP_A }.weight)
            assertNull(read, picks.value(LiveField.ODO))
        }
    }

    @Test
    fun mazdaTripWithUnitOnItsOwnLine() {
        val picks = LiveReader.analyze(mazda3(at("140.4", 465, 1005, 610, 1058), at("mile", 615, 1025, 675, 1050)), LiveHint())
        assertEquals(140.4, picks.value(LiveField.TRIP_A)!!, 1e-9)
    }

    @Test
    fun mazdaTripWithoutTheDecimalPoint() {
        val picks = LiveReader.analyze(mazda3(at("1404mile", 465, 1005, 675, 1058)), LiveHint())
        assertEquals(140.4, picks.value(LiveField.TRIP_A)!!, 1e-9)
    }

    @Test
    fun mazdaOdometerBesideTheTripIsNotTakenForTheTrip() {
        // The odometer line sits right by the TRIP A label; only an odometer runs to five whole digits.
        val picks = LiveReader.analyze(
            mazda3(at("140.4mile", 465, 1005, 675, 1058), at("52318 mile", 465, 1065, 675, 1118)),
            LiveHint(),
        )
        assertEquals(52318.0, picks.value(LiveField.ODO)!!, 1e-9)
        assertEquals(140.4, picks.value(LiveField.TRIP_A)!!, 1e-9)
    }

    @Test
    fun odometerNextToRangeOrAverageLabel() {
        val picks = LiveReader.analyze(listOf(line("RANGE"), line("52318 mi"), line("AVG MPG")), LiveHint())
        assertEquals(52318.0, picks.value(LiveField.ODO)!!, 1e-9)
    }

    @Test
    fun odometerFoundWhenFillUpsWereSkipped() {
        // Last logged fill-up was 4,000 miles ago: still an odometer, just a weaker clue.
        val picks = LiveReader.analyze(listOf(line("52318 mi"), line("TRIP A 312.4 mi")), LiveHint(lastOdo = 48318.0))
        assertEquals(52318.0, picks.value(LiveField.ODO)!!, 1e-9)
        // Lower than last time can't be this car's odometer.
        val back = LiveReader.analyze(listOf(line("42318 mi")), LiveHint(lastOdo = 48318.0))
        assertNull(back.value(LiveField.ODO))
    }

    @Test
    fun tachMultiplierIsNotATrip() {
        // Last fill was 100 miles ago: "x1000" must not pass for 100.0.
        val picks = LiveReader.analyze(mazda3(), LiveHint(lastOdo = 60000.0, odoNow = 60100.0))
        assertNull(picks.value(LiveField.TRIP_A))
    }

    /** NA Miata: mechanical odometer "054444", trip counter "106̲7̲" (no point, tenths drum in white) below it. */
    private fun miata(odo: String, vararg trip: OcrLine) = listOf(
        at("30", 305, 415, 380, 455), at("60", 445, 415, 520, 455), at("0", 165, 520, 205, 555), at("90", 560, 495, 635, 530),
        at("lb/in2", 360, 800, 505, 840),
        at("60", 1055, 495, 1165, 555), at("80", 1390, 460, 1500, 520), at("40", 835, 740, 950, 800),
        at("100", 1620, 660, 1765, 720), at("20", 815, 1050, 925, 1110), at("120", 1700, 955, 1840, 1015),
        at("0", 955, 1300, 1015, 1365), at("140", 1580, 1250, 1720, 1310),
        at("100", 1180, 645, 1280, 690), at("120", 1305, 625, 1385, 665), at("140", 1440, 665, 1530, 705),
        at("80", 1085, 695, 1155, 735), at("160", 1530, 755, 1620, 800), at("60", 1005, 830, 1075, 870),
        at("180", 1555, 870, 1650, 910), at("40", 980, 975, 1050, 1010), at("200", 1550, 995, 1650, 1040),
        at("20", 1015, 1105, 1085, 1140), at("220", 1530, 1110, 1640, 1150), at("0", 1080, 1170, 1115, 1205),
        at(odo, 1115, 735, 1500, 795),
        *trip,
        at("km/h", 1250, 1270, 1370, 1310), at("MPH", 1240, 1310, 1440, 1365), at("UNLEADED FUEL ONLY", 1000, 1380, 1650, 1440),
    )

    @Test
    fun miataDrumCountersWithNoHistory() {
        for (read in listOf("1067", "1 0 6 7", "I 0 6 7", "106 7")) {
            val picks = LiveReader.analyze(miata("054444", at(read, 1140, 1120, 1510, 1185)), LiveHint())
            assertEquals(read, 54444.0, picks.value(LiveField.ODO)!!, 1e-9)
            assertEquals(read, 106.7, picks.value(LiveField.TRIP_A)!!, 1e-9)
        }
        // The white tenths drum read as a separate line.
        val split = LiveReader.analyze(
            miata(")54444", at("106", 1140, 1120, 1420, 1185), at("7", 1445, 1120, 1510, 1185)),
            LiveHint(),
        )
        assertEquals(54444.0, split.value(LiveField.ODO)!!, 1e-9)
        assertEquals(106.7, split.value(LiveField.TRIP_A)!!, 1e-9)
    }

    @Test
    fun miataWithHistoryEvenWhenTheNeedleHidesTheTenths() {
        val hint = LiveHint(lastOdo = 54338.0)
        val full = LiveReader.analyze(miata("054444", at("1067", 1140, 1120, 1510, 1185)), hint)
        assertEquals(106.7, full.value(LiveField.TRIP_A)!!, 1e-9)
        assertEquals(3, full.first { it.field == LiveField.TRIP_A }.weight) // agrees with the odometer in the same frame
        val hidden = LiveReader.analyze(miata("54444", at("106", 1140, 1120, 1420, 1185)), hint)
        assertEquals(54444.0, hidden.value(LiveField.ODO)!!, 1e-9)
        assertEquals(106.0, hidden.value(LiveField.TRIP_A)!!, 1e-9)
        // The whole miles vouch for the odometer; without its tenths the trip itself stays a weak vote.
        assertEquals(3, hidden.first { it.field == LiveField.ODO }.weight)
        assertEquals(1, hidden.first { it.field == LiveField.TRIP_A }.weight)
    }

    @Test
    fun roundGaugeNumbersAreNotTrips() {
        // Odometer change is 100: the "100" on the speedometer must not be taken for Trip A.
        val picks = LiveReader.analyze(miata("054438"), LiveHint(lastOdo = 54338.0))
        assertNull(picks.value(LiveField.TRIP_A))
    }

    @Test
    fun rangeInMilesIsNotOdometerOrTrip() {
        val picks = LiveReader.analyze(listOf(line("RANGE"), line("245.0 mi")), LiveHint())
        assertNull(picks.value(LiveField.TRIP_A))
    }

    /* ── Things that used to lock a wrong number. ── */

    @Test
    fun tripBOnTwoLinesIsNotTripA() {
        // The Mazda's "TRIP" with the boxed letter under it, switched to trip B.
        val picks = LiveReader.analyze(
            mazda3(at("523.9mile", 465, 1005, 675, 1058)).map { if (it.text == "A") it.copy(text = "B") else it },
            LiveHint(),
        )
        assertNull(picks.value(LiveField.TRIP_A))
    }

    @Test
    fun bothTripsShownAtOnceStillReadsTripA() {
        val picks = LiveReader.analyze(
            listOf(at("TRIP A", 100, 100, 220, 140), at("140.4", 300, 100, 420, 140), at("TRIP", 100, 180, 180, 220), at("B", 190, 180, 215, 220), at("523.9", 300, 180, 420, 220)),
            LiveHint(),
        )
        assertEquals(140.4, picks.value(LiveField.TRIP_A)!!, 1e-9)
    }

    @Test
    fun ratesClocksAndSentencesAreNotTrips() {
        for (read in listOf("12.5 km/L", "28.4 km/h", "3.4 mi/kWh", "45.5 min")) {
            assertNull(read, LiveReader.analyze(listOf(line(read)), LiveHint()).value(LiveField.TRIP_A))
        }
        val clock = LiveReader.analyze(listOf(line("12:45"), line("TRIP A 44.6 mi"), line("ODO 52051 mi")), LiveHint(lastOdo = 52006.0))
        assertEquals(44.6, clock.value(LiveField.TRIP_A)!!, 1e-9)
        // A slash between two distances is a separator, not a rate; a stray "A" beside a dial number is not a label.
        val both = LiveReader.analyze(listOf(line("52318 mi / 312.4 mi")), LiveHint(lastOdo = 52006.0))
        assertEquals(52318.0, both.value(LiveField.ODO)!!, 1e-9)
        assertEquals(312.4, both.value(LiveField.TRIP_A)!!, 1e-9)
        assertNull(LiveReader.analyze(listOf(at("A", 100, 100, 130, 140), at("60", 150, 100, 220, 140)), LiveHint()).value(LiveField.TRIP_A))
        val prompt = LiveReader.analyze(
            listOf(line("WOULD YOU LIKE A RECEIPT?"), line("$ 47.16"), line("8.021"), line("5.879")), LiveHint(),
        )
        assertNull(prompt.value(LiveField.TRIP_A))
        assertEquals(47.16, prompt.value(LiveField.COST)!!, 1e-9)
    }

    @Test
    fun labelledTripBeatsAWholeNumberNearTheOdometerChange() {
        val picks = LiveReader.analyze(
            listOf(line("314 mi"), line("TRIP A 312.4 mi"), line("ODO 52318 mi")), LiveHint(lastOdo = 52006.0),
        )
        assertEquals(312.4, picks.value(LiveField.TRIP_A)!!, 1e-9)
        assertEquals(3, picks.first { it.field == LiveField.ODO }.weight) // odometer − last fill = Trip A
    }

    @Test
    fun cutOffOdometerIsNotReadAndLabelsStuckOnAre() {
        assertNull(LiveReader.analyze(listOf(line("ODO 5231")), LiveHint(lastOdo = 52006.0)).value(LiveField.ODO))
        assertEquals(52318.0, LiveReader.analyze(listOf(line("ODO52318")), LiveHint(lastOdo = 52006.0)).value(LiveField.ODO)!!, 1e-9)
        assertEquals(312.4, LiveReader.analyze(listOf(line("TRIPMETER"), line("312.4")), LiveHint()).value(LiveField.TRIP_A)!!, 1e-9)
    }

    @Test
    fun pumpMathBeatsMisplacedLabels() {
        // Grade names sit closer to the price windows than "PRICE PER GALLON" does; premium was bought.
        val picks = LiveReader.analyze(
            listOf(
                line("THIS SALE"), line("$ 40.10"), line("GALLONS"), line("8.021"),
                line("4.599"), line("REGULAR"), line("4.799"), line("PLUS"), line("4.999"), line("PREMIUM"),
            ),
            LiveHint(),
        )
        assertEquals(4.999, picks.value(LiveField.PPG)!!, 1e-9)
        assertEquals(8.021, picks.value(LiveField.GALLONS)!!, 1e-9)
        assertEquals(40.10, picks.value(LiveField.COST)!!, 1e-9)
        // The same pump on a small fill, where gallons could pass for a price.
        val small = LiveReader.analyze(
            listOf(
                line("THIS SALE"), line("$ 15.04"), line("GALLONS"), line("3.009"),
                line("4.599"), line("REGULAR"), line("4.799"), line("PLUS"), line("4.999"), line("PREMIUM"),
            ),
            LiveHint(),
        )
        assertEquals(4.999, small.value(LiveField.PPG)!!, 1e-9)
        assertEquals(3.009, small.value(LiveField.GALLONS)!!, 1e-9)
    }

    @Test
    fun priceEndsInNineSoASmallFillIsNotSwapped() {
        val picks = LiveReader.analyze(listOf(line("19.78"), line("4.300"), line("4.599")), LiveHint(lastPpg = 4.199))
        assertEquals(4.599, picks.value(LiveField.PPG)!!, 1e-9)
        assertEquals(4.3, picks.value(LiveField.GALLONS)!!, 1e-9)
        // Where prices don't end in 9 (last time's didn't), last time's price still decides.
        val other = LiveReader.analyze(listOf(line("36.61"), line("8.029"), line("4.560")), LiveHint(lastPpg = 4.5))
        assertEquals(4.56, other.value(LiveField.PPG)!!, 1e-9)
    }

    @Test
    fun cutOffGallonsAndLabelsARowOffDoNotSwapPriceAndGallons() {
        // "7.90" is 7.909 with its last digit missed: it must not become a price of 7.90 9/10.
        val cut = LiveReader.analyze(listOf(line("THIS SALE $ 45.79"), line("GALLONS 7.90"), line("PRICE PER GALLON 5.789")), LiveHint())
        assertEquals(5.789, cut.value(LiveField.PPG)!!, 1e-9)
        val bare = LiveReader.analyze(listOf(line("45.79"), line("7.90"), line("5.789")), LiveHint())
        assertTrue(bare.none { it.field == LiveField.PPG && it.value > 7.0 })
        // Labels printed under the windows, so each number takes the label of the row above it.
        val off = LiveReader.analyze(
            listOf(line("$ 13.05"), line("THIS SALE"), line("3.321"), line("GALLONS"), line("3.929"), line("PRICE PER GALLON")), LiveHint(),
        )
        assertEquals(3.929, off.value(LiveField.PPG)!!, 1e-9)
        assertEquals(3.321, off.value(LiveField.GALLONS)!!, 1e-9)
    }

    @Test
    fun mathThatIsOnlyCloseIsAWeakVote() {
        // 47.18 for 47.16 (6 read as 8): close enough to be this sale, not close enough to trust in two frames.
        val picks = LiveReader.analyze(
            listOf(line("TOTAL SALE"), line("$ 47.18"), line("GALLONS"), line("8.021"), line("PRICE PER GALLON"), line("5.879")),
            LiveHint(),
        )
        assertTrue(picks.isNotEmpty() && picks.all { it.weight == 1 })
    }

    @Test
    fun priceWithNineTenthsPrintedBesideIt() {
        val picks = LiveReader.analyze(
            listOf(line("THIS SALE $ 36.89"), line("GALLONS 8.021"), line("PRICE PER GALLON 4.59 9/10")), LiveHint(),
        )
        assertEquals(4.599, picks.value(LiveField.PPG)!!, 1e-9)
        assertEquals(2, picks.first { it.field == LiveField.PPG }.weight)
        // A two-decimal price that fits as it stands is left alone.
        val exact = LiveReader.analyze(listOf(line("THIS SALE $ 7.00"), line("GALLONS 2.000"), line("PRICE PER GALLON 3.50")), LiveHint())
        assertEquals(3.5, exact.value(LiveField.PPG)!!, 1e-9)
        assertEquals(2, exact.first { it.field == LiveField.PPG }.weight)
        // With the total a digit off, the set is only close: still 4.599, as a weak vote.
        val close = LiveReader.analyze(
            listOf(line("THIS SALE $ 36.91"), line("GALLONS 8.021"), line("PRICE PER GALLON 4.59 9/10")), LiveHint(),
        )
        assertEquals(4.599, close.value(LiveField.PPG)!!, 1e-9)
        assertEquals(1, close.first { it.field == LiveField.PPG }.weight)
    }

    @Test
    fun pumpWithItsDecimalPointsLost() {
        val picks = LiveReader.analyze(
            listOf(line("THIS SALE $ 4716"), line("GALLONS 8021"), line("PRICE PER GALLON 5879")), LiveHint(),
        )
        assertEquals(5.879, picks.value(LiveField.PPG)!!, 1e-9)
        assertEquals(8.021, picks.value(LiveField.GALLONS)!!, 1e-9)
        assertEquals(47.16, picks.value(LiveField.COST)!!, 1e-9)
        assertTrue(picks.all { it.weight == 1 })
        // The same guess is not made for numbers that don't carry the label: a phone number, a dash.
        val sticker = LiveReader.analyze(listOf(line("$ 12.34"), line("5.879"), line("HELP 1-800-555-2099")), LiveHint())
        assertNull(sticker.value(LiveField.PPG))
        assertTrue(LiveReader.analyze(listOf(line("52318"), line("31.2"), line("1067"), line("3329")), LiveHint()).none { it.field.pump })
    }

    @Test
    fun octaneOnlyWhenOneGradeIsInView() {
        assertEquals(87.0, LiveReader.analyze(listOf(line("REGULAR 87")), LiveHint()).value(LiveField.OCTANE)!!, 1e-9)
        assertNull(LiveReader.analyze(listOf(line("REGULAR 87"), line("PLUS 89"), line("PREMIUM 93")), LiveHint()).value(LiveField.OCTANE))
    }

    @Test
    fun phoneHeldSidewaysStillReads() {
        // The tenths drum read as its own line: a layout that only makes sense the right way up.
        val upright = miata(")54444", at("106", 1140, 1120, 1420, 1185), at("7", 1445, 1120, 1510, 1185))
        // What the camera hands over when the text runs down the screen, up the screen, or upside down:
        // each box turned about the origin, and the direction from a line's first corner to its second.
        val turnedOnScreen = listOf<Triple<(OcrLine) -> OcrLine, Float, Float>>(
            Triple({ l -> OcrLine(l.text, -l.bottom, l.left, -l.top, l.right) }, 0f, 1f),
            Triple({ l -> OcrLine(l.text, l.top, -l.right, l.bottom, -l.left) }, 0f, -1f),
            Triple({ l -> OcrLine(l.text, -l.right, -l.bottom, -l.left, -l.top) }, -1f, 0f),
        )
        for ((turn, dx, dy) in turnedOnScreen) {
            val seen = upright.map(turn)
            val q = quarterTurn(dx, dy)
            val picks = LiveReader.analyze(seen.map { it.turned(q) }, LiveHint())
            assertEquals(54444.0, picks.value(LiveField.ODO)!!, 1e-9)
            assertEquals(106.7, picks.value(LiveField.TRIP_A)!!, 1e-9)
            // …and the pick's box, turned back, is where the two drums sit on screen.
            val box = picks.first { it.field == LiveField.TRIP_A }.line.turned(4 - q)
            val drums = seen.filter { it.text == "106" || it.text == "7" }
            assertEquals(drums.minOf { it.left }, box.left, 1e-3f)
            assertEquals(drums.maxOf { it.bottom }, box.bottom, 1e-3f)
            // Turned the wrong way round, the dash doesn't read.
            assertNull(LiveReader.analyze(seen.map { it.turned(q + 2) }, LiveHint()).value(LiveField.TRIP_A))
        }
        assertEquals(0, quarterTurn(5f, 1f))
    }

    /* ── Locking across frames. ── */

    private fun pump(total: String, gal: String, ppg: String): List<OcrLine> {
        y = 0f
        return listOf(line("TOTAL SALE"), line("$ $total"), line("GALLONS"), line(gal), line("PRICE PER GALLON"), line(ppg))
    }

    /** Feeds frames 150 ms apart through the reader and the votes, like the scanner does. */
    private class Sim(val lastOdo: Double? = null) {
        val votes = LiveVotes()
        var t = 0L
        fun frame(lines: List<OcrLine>) = picks(LiveReader.analyze(lines, LiveHint(lastOdo, null, votes.locked[LiveField.ODO])))
        fun picks(picks: List<Pick>): Set<LiveField> {
            t += 150
            return votes.add(picks, t)
        }
    }

    @Test
    fun pumpLocksAsOneSetAndFollowsTheDisplay() {
        val s = Sim()
        // Still pumping: every frame multiplies out, no two agree, nothing locks.
        for (g in listOf("10.001", "10.002", "10.003", "10.004")) s.frame(pump(String.format("%.2f", 3.999 * g.toDouble()), g, "3.999"))
        assertTrue(s.votes.locked.isEmpty())
        // Paused, then topped off: the locked set moves on with the display, all three together.
        repeat(6) { s.frame(pump("20.00", "5.716", "3.499")) }
        assertEquals(mapOf(LiveField.PPG to 3.499, LiveField.GALLONS to 5.716, LiveField.COST to 20.0), s.votes.locked)
        repeat(6) { s.frame(pump("38.17", "10.909", "3.499")) }
        assertEquals(mapOf(LiveField.PPG to 3.499, LiveField.GALLONS to 10.909, LiveField.COST to 38.17), s.votes.locked)
        // The next pump over, caught on the way to the car, is not this sale going further.
        repeat(6) { s.frame(pump("73.49", "12.500", "5.879")) }
        assertEquals(10.909, s.votes.locked[LiveField.GALLONS]!!, 1e-9)
        // Nor is a last digit read differently: the lock only moves on when gallons AND total have gone up.
        repeat(6) { s.frame(pump("38.17", "10.910", "3.499")) }
        assertEquals(10.909, s.votes.locked[LiveField.GALLONS]!!, 1e-9)
        // Tapping one of them drops all three (they were read as a set), and the tapped number stays out —
        // also when glare hides the total and the other two are read by their labels alone.
        s.votes.reject(LiveField.GALLONS)
        assertTrue(s.votes.locked.isEmpty())
        repeat(4) {
            s.frame(pump("38.17", "10.909", "3.499"))
            s.frame(pump("38.17", "10.909", "3.499"))
            y = 0f
            s.frame(listOf(line("GALLONS"), line("10.909"), line("PRICE PER GALLON"), line("3.499")))
        }
        assertNull(s.votes.locked[LiveField.GALLONS])
    }

    @Test
    fun lockedNumberIsNotReplacedByALaterReadNoStronger() {
        val s = Sim()
        val l = line("x")
        repeat(5) { s.picks(listOf(Pick(LiveField.GALLONS, 9.5, 1, l))) }
        repeat(30) { s.picks(listOf(Pick(LiveField.GALLONS, 9.508, 1, l))) } // a steady misread, long after
        assertEquals(9.5, s.votes.locked[LiveField.GALLONS]!!, 1e-9)
    }

    @Test
    fun oldSightingsExpire() {
        val s = Sim()
        val l = line("x")
        s.picks(listOf(Pick(LiveField.ODO, 52318.0, 2, l)))
        repeat(24) { s.picks(emptyList()) } // 3.6 s of other things
        s.picks(listOf(Pick(LiveField.ODO, 52318.0, 2, l)))
        assertTrue(s.votes.locked.isEmpty())
    }

    @Test
    fun provedSetReplacesNumbersLockedByLabelAlone() {
        val s = Sim()
        repeat(5) { y = 0f; s.frame(listOf(line("GALLONS"), line("8.021"), line("PRICE PER GALLON"), line("5.819"))) }
        assertEquals(5.819, s.votes.locked[LiveField.PPG]!!, 1e-9) // 7 read as 1, nothing to check it against
        repeat(5) { s.frame(pump("47.16", "8.021", "5.879")) }
        assertEquals(mapOf(LiveField.PPG to 5.879, LiveField.GALLONS to 8.021, LiveField.COST to 47.16), s.votes.locked)
    }

    @Test
    fun twoReadingsThatKeepSwappingDoNotLock() {
        val s = Sim()
        val l = line("x")
        for (v in listOf(52318.0, 52818.0, 52318.0, 52818.0, 52318.0, 52818.0)) s.picks(listOf(Pick(LiveField.ODO, v, 2, l)))
        assertTrue(s.votes.locked.isEmpty())
        repeat(8) { s.picks(listOf(Pick(LiveField.ODO, 52318.0, 2, l))) }
        assertEquals(52318.0, s.votes.locked[LiveField.ODO]!!, 1e-9)
    }

    @Test
    fun tripLockedWithoutTenthsTakesThemWhenTheyShow() {
        val odo = at("054444", 1115, 735, 1500, 795)
        val whole = listOf(odo, at("106", 1140, 1120, 1420, 1185))
        val full = listOf(odo, at("1067", 1140, 1120, 1510, 1185))
        val mixed = Sim(lastOdo = 54338.0)
        for (f in listOf(whole, full, whole, whole)) mixed.frame(f)
        assertEquals(106.7, mixed.votes.locked[LiveField.TRIP_A]!!, 1e-9)
        val late = Sim(lastOdo = 54338.0)
        repeat(5) { late.frame(whole) }
        assertEquals(106.0, late.votes.locked[LiveField.TRIP_A]!!, 1e-9)
        repeat(4) { late.frame(full) }
        assertEquals(106.7, late.votes.locked[LiveField.TRIP_A]!!, 1e-9)
        // The tenths count as completing the lock even on evidence no stronger than the lock's own.
        val weak = Sim()
        val l = line("x")
        repeat(5) { weak.picks(listOf(Pick(LiveField.TRIP_A, 106.0, 1, l, partial = true))) }
        assertEquals(106.0, weak.votes.locked[LiveField.TRIP_A]!!, 1e-9)
        repeat(4) { weak.picks(listOf(Pick(LiveField.TRIP_A, 106.7, 1, l))) }
        assertEquals(106.7, weak.votes.locked[LiveField.TRIP_A]!!, 1e-9)
    }

    @Test
    fun wrongOdometerIsReplacedOnceTripAgreesWithTheRightOne() {
        val s = Sim(lastOdo = 52006.0)
        repeat(4) { y = 0f; s.frame(listOf(line("ODO 52,818 mi"), line("312.4"))) }
        assertEquals(52818.0, s.votes.locked[LiveField.ODO]!!, 1e-9)
        repeat(6) { y = 0f; s.frame(listOf(line("ODO 52,318 mi"), line("312.4"))) }
        assertEquals(52318.0, s.votes.locked[LiveField.ODO]!!, 1e-9)
        assertEquals(312.4, s.votes.locked[LiveField.TRIP_A]!!, 1e-9)
    }

    @Test
    fun rejectStartsAgainFromFreshFrames() {
        val s = Sim()
        val l = line("x")
        val a = listOf(Pick(LiveField.ODO, 52318.0, 2, l))
        val b = listOf(Pick(LiveField.ODO, 52818.0, 2, l))
        for (f in listOf(a, a, a, a, b, b, b, b, b, b)) s.picks(f)
        assertEquals(52318.0, s.votes.locked[LiveField.ODO]!!, 1e-9) // the other reading leads now, but is no stronger
        s.votes.reject(LiveField.ODO)
        s.picks(emptyList()) // camera already pointed elsewhere: what was seen before the tap doesn't count
        assertTrue(s.votes.locked.isEmpty())
    }
}
