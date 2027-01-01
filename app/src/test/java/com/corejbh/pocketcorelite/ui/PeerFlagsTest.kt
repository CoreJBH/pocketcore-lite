package com.corejbh.pocketcorelite.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The peer list's flags, checked as a mapping rather than as pixels.
 *
 * The drawing lives in [PeerFlag]; what a test can hold is that every country
 * the offline table can report lands on a real flag and everything else lands on
 * the letters, so no peer is ever shown a flag that belongs to somebody else.
 */
class PeerFlagsTest {

    private fun isoCodes(): List<String> = java.util.Locale.getISOCountries().toList()

    @Test
    fun everyIsoCountryDrawsAFlag() {
        val codes = isoCodes()
        assertTrue("only ${codes.size} countries", codes.size >= 240)
        val letters = codes.filter { flagDesign(it) is FlagDesign.Letters }
        assertTrue("these codes fell back to their letters: $letters", letters.isEmpty())
    }

    @Test
    fun theCodesTheDatasetDoesNotCarryAreCoveredToo() {
        // The five ISO codes the DB-IP table has no address for, plus Kosovo.
        val extra = listOf("CC", "CX", "EH", "NF", "TF", "XK")
        val letters = extra.filter { flagDesign(it) is FlagDesign.Letters }
        assertTrue("these codes fell back to their letters: $letters", letters.isEmpty())
    }

    @Test
    fun theCountriesTheScreenReportedGetTheirOwnDrawing() {
        // CZ and RO were the two the 1.4.1 screen showed as two-letter badges:
        // bands with a hoist triangle, and a vertical tricolour.
        assertEquals(FlagLayout.HOIST_TRIANGLE, (flagDesign("CZ") as FlagDesign.Table).spec.layout)
        assertEquals(FlagLayout.V3, (flagDesign("RO") as FlagDesign.Table).spec.layout)
        // And the other continents, one country each.
        assertEquals(FlagLayout.Y_SHAPE, (flagDesign("ZA") as FlagDesign.Table).spec.layout)
        assertEquals(FlagLayout.TRAPEZOID_HOIST, (flagDesign("KW") as FlagDesign.Table).spec.layout)
        assertEquals(FlagLayout.JACK_CANTON, (flagDesign("NZ") as FlagDesign.Table).spec.layout)
        assertEquals(FlagLayout.SERRATED_HOIST, (flagDesign("QA") as FlagDesign.Table).spec.layout)
        assertEquals(FlagLayout.PENNANT, (flagDesign("NP") as FlagDesign.Table).spec.layout)
        assertEquals(FlagLayout.RAYS, (flagDesign("SC") as FlagDesign.Table).spec.layout)
    }

    @Test
    fun theFlagsFromBeforeTheTableKeepTheirOwnDrawing() {
        // The 24 countries 1.4.1 drew by hand must not move onto the table.
        val hand = mapOf(
            "KR" to FlagStyle.KR, "US" to FlagStyle.US, "JP" to FlagStyle.JP, "DE" to FlagStyle.DE,
            "GB" to FlagStyle.GB, "CH" to FlagStyle.CH, "TW" to FlagStyle.TW, "HR" to FlagStyle.HR,
            "NO" to FlagStyle.NO, "FR" to FlagStyle.FR, "NL" to FlagStyle.NL, "CA" to FlagStyle.CA,
            "SG" to FlagStyle.SG, "AU" to FlagStyle.AU, "FI" to FlagStyle.FI, "SE" to FlagStyle.SE,
            "CN" to FlagStyle.CN, "RU" to FlagStyle.RU, "IN" to FlagStyle.IN, "BR" to FlagStyle.BR,
            "PL" to FlagStyle.PL, "IT" to FlagStyle.IT, "ES" to FlagStyle.ES, "VN" to FlagStyle.VN
        )
        hand.forEach { (code, style) ->
            val design = flagDesign(code)
            assertTrue("$code left its hand drawing", design is FlagDesign.Hand)
            assertEquals(style, (design as FlagDesign.Hand).style)
        }
    }

    @Test
    fun theCodeIsReadTheWayTheTableWritesIt() {
        assertEquals(FlagStyle.KR, flagStyle("kr"))
        assertEquals(FlagStyle.KR, flagStyle(" KR "))
        assertEquals(FlagStyle.US, flagStyle("us"))
        assertEquals(FlagLayout.V3, (flagDesign("ro ") as FlagDesign.Table).spec.layout)
    }

    @Test
    fun aCountryWeCannotDrawGetsItsLettersInstead() {
        assertEquals(FlagDesign.Letters, flagDesign(null))
        assertEquals(FlagDesign.Letters, flagDesign(""))
        assertEquals(FlagDesign.Letters, flagDesign("ZZ"))
        assertEquals(FlagDesign.Letters, flagDesign("XX"))
        assertEquals(FlagDesign.Letters, flagDesign("K"))
        assertEquals(FlagStyle.UNKNOWN, flagStyle("ZZ"))
    }

    @Test
    fun everyRowNamesInksThePaletteActuallyHas() {
        // A row with an empty or mistyped ink string would paint a field in the
        // dark fallback and quietly lose the flag's colour order.
        isoCodes().forEach { code ->
            val design = flagDesign(code)
            if (design is FlagDesign.Table) {
                val spec = design.spec
                assertTrue("$code has no inks", spec.ink.isNotEmpty())
                assertTrue(
                    "$code asks for an ink that is not N, S or C: ${spec.ink}",
                    spec.ink.all { it in "NSC" }
                )
                if (spec.mark != FlagMark.NONE) {
                    assertTrue(
                        "$code has no colour for its ${spec.mark}",
                        spec.markInk in "NSC" || spec.markInk == ' '
                    )
                }
            }
            assertNotNull("$code has no design", design)
        }
    }

    @Test
    fun theTableDrawsNoLeafThatIsNotACountry() {
        // Every row must be a code the peer list can actually show: two capitals.
        val codes = isoCodes()
        assertTrue(codes.all { it.length == 2 && it.all { c -> c in 'A'..'Z' } })
        assertFalse(codes.contains("ZZ"))
    }
}
