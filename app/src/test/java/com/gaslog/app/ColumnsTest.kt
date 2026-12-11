package com.gaslog.app

import com.gaslog.app.GasSheet.Field
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ColumnsTest {
    @Test
    fun templateHeaderMapsToAThroughI() {
        val header = listOf("date", "odometer", "trip a", "place", "octane", "\$/G", "gallons", "cost", "notes",
            "calc cost", "mpg", "\$/mile", "Gal/100 Mile", "diff (cost)", "OIL CHANGES", "Mileage")
        val c = GasSheet.columns(header)!!
        assertEquals(Field.entries.associateWith { it.ordinal }, c.at)
        assertEquals(8, c.last)
    }

    @Test
    fun oldOwnerHeaderStillMatches() {
        val c = GasSheet.columns(listOf("Date", "Trip / Odometer", "Trip A", "Place"))!!
        assertEquals(1, c.at[Field.ODO])
        assertEquals(2, c.at[Field.TRIP])
    }

    @Test
    fun reorderedColumnsAreReadByName() {
        val header = listOf("Date", "Station", "Odometer", "", "Gallons", "Total Cost", "Price", "Notes", "mpg")
        val c = GasSheet.columns(header)!!
        assertEquals(mapOf(Field.DATE to 0, Field.PLACE to 1, Field.ODO to 2, Field.GALLONS to 4,
            Field.COST to 5, Field.PPG to 6, Field.NOTES to 7), c.at)

        val rows = listOf(
            header,
            listOf("1/2/26", "Shell", 50_000, "", 10.5, 40.0, 3.81, "full"),
            listOf("1/9/26", "", 50_300, "x", 9.0),
            listOf("", "", "", "", "", "", "", "a note"), // notes alone don't count as a filled row
        )
        val s = GasSheet.scan(rows, c)
        assertEquals(4, s.nextRow)
        assertEquals(50_300.0, s.lastOdo)
        val f = s.fills.first()
        assertEquals("Shell", f.place)
        assertEquals(40.0, f.cost)
        assertEquals(3.81, f.ppg)
        assertEquals("full", f.notes)
    }

    @Test
    fun tabWithoutDateAndOdometerIsNotACarLog() {
        assertNull(GasSheet.columns(listOf("date", "gallons", "cost")))
        assertNull(GasSheet.columns(listOf("Name", "Odometer", "Gallons")))
    }
}
