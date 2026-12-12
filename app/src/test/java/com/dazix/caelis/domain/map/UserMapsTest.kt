package com.dazix.caelis.domain.map

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UserMapsTest {

    private val a = UserMapFile("content://com.android.externalstorage.documents/document/primary%3AMaps%2Falps.map", "alps")
    private val b = UserMapFile("content://media/external/file/42", "Czech Republic")

    @Test fun codecRoundTripsAList() {
        assertEquals(listOf(a, b), UserMapListCodec.decode(UserMapListCodec.encode(listOf(a, b))))
    }

    @Test fun codecRoundTripsAnEmptyList() {
        assertEquals(emptyList<UserMapFile>(), UserMapListCodec.decode(UserMapListCodec.encode(emptyList())))
    }

    @Test fun codecKeepsSeparatorsInANameIntact() {
        val odd = UserMapFile("content://x/1", "tab\there\nline \\ back\r")
        assertEquals(listOf(odd), UserMapListCodec.decode(UserMapListCodec.encode(listOf(odd))))
    }

    @Test fun codecIgnoresNullBlankAndUnknownVersion() {
        assertEquals(emptyList<UserMapFile>(), UserMapListCodec.decode(null))
        assertEquals(emptyList<UserMapFile>(), UserMapListCodec.decode("  "))
        assertEquals(emptyList<UserMapFile>(), UserMapListCodec.decode("v2\ncontent://x/1\tname"))
    }

    @Test fun codecDropsOnlyTheDamagedLines() {
        val raw = "v1\ncontent://x/1\tgood\nno tab here\nfile:///sdcard/a.map\tnot a content uri\n\ncontent://x/2\talso good"
        assertEquals(
            listOf(UserMapFile("content://x/1", "good"), UserMapFile("content://x/2", "also good")),
            UserMapListCodec.decode(raw),
        )
    }

    @Test fun codecDropsADuplicateUri() {
        val raw = "v1\ncontent://x/1\tfirst\ncontent://x/1\tsecond"
        assertEquals(listOf(UserMapFile("content://x/1", "first")), UserMapListCodec.decode(raw))
    }

    @Test fun addingTheSameFileTwiceKeepsOneEntryInPlace() {
        val renamed = a.copy(name = "alps 2026")
        assertEquals(listOf(renamed, b), UserMapPolicy.add(listOf(a, b), renamed))
        assertEquals(listOf(a, b), UserMapPolicy.add(listOf(a), b))
    }

    @Test fun removeDropsOnlyThatUri() {
        assertEquals(listOf(b), UserMapPolicy.remove(listOf(a, b), a.uri))
        assertEquals(listOf(a, b), UserMapPolicy.remove(listOf(a, b), "content://nothing"))
    }

    @Test fun displayNameStripsMapExtensionOrFallsBack() {
        assertEquals("alps", UserMapPolicy.displayName("alps.map", "Map file"))
        assertEquals("alps", UserMapPolicy.displayName("alps.MAP", "Map file"))
        assertEquals("alps", UserMapPolicy.displayName("  alps ", "Map file"))
        assertEquals(".map", UserMapPolicy.displayName(".map", "Map file"))
        assertEquals("Map file", UserMapPolicy.displayName(null, "Map file"))
        assertEquals("Map file", UserMapPolicy.displayName("   ", "Map file"))
    }

    @Test fun noGrantIsPermissionLostWhateverTheOpenSaid() {
        for (failure in listOf(null) + OpenFailure.entries) {
            assertEquals(UserMapAvailability.PermissionLost, UserMapAvailabilityPolicy.decide(false, failure))
        }
    }

    @Test fun grantedFileMapsEachOutcome() {
        assertEquals(UserMapAvailability.Available, UserMapAvailabilityPolicy.decide(true, null))
        assertEquals(UserMapAvailability.PermissionLost, UserMapAvailabilityPolicy.decide(true, OpenFailure.PermissionDenied))
        assertEquals(UserMapAvailability.Missing, UserMapAvailabilityPolicy.decide(true, OpenFailure.Missing))
        assertEquals(UserMapAvailability.Invalid, UserMapAvailabilityPolicy.decide(true, OpenFailure.NotAMapFile))
    }

    @Test fun coverageValidityAndContains() {
        val prague = MapCoverage(49.9, 14.2, 50.2, 14.7)
        assertTrue(prague.isValid)
        assertTrue(prague.contains(50.08, 14.43))
        assertFalse(prague.contains(48.0, 14.43))
        assertFalse(MapCoverage(50.2, 14.2, 49.9, 14.7).isValid)
        assertFalse(MapCoverage(Double.NaN, 14.2, 50.0, 14.7).isValid)
        assertFalse(MapCoverage(-91.0, 0.0, 10.0, 10.0).isValid)
        assertFalse(MapCoverage(0.0, -181.0, 10.0, 10.0).isValid)
    }

    @Test fun unionCoversAllValidBoxesAndSkipsInvalid() {
        val u = MapCoverage.union(
            listOf(MapCoverage(10.0, 10.0, 20.0, 20.0), MapCoverage(15.0, 5.0, 30.0, 12.0), MapCoverage(40.0, 0.0, 30.0, 0.0)),
        )
        assertEquals(MapCoverage(10.0, 5.0, 30.0, 20.0), u)
        assertNull(MapCoverage.union(emptyList()))
        assertNull(MapCoverage.union(listOf(MapCoverage(2.0, 0.0, 1.0, 0.0))))
    }
}
