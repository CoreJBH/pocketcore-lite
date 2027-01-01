package com.corejbh.pocketcorelite.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.corejbh.pocketcorelite.core.LiteColors
import com.corejbh.pocketcorelite.node.PeerNetwork
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The peer list's country flags, drawn instead of pasted.
 *
 * The list used to print the system's regional-indicator emoji with a emerald
 * colour blend over it, inside a rounded square with its own border. Two things
 * were wrong with that: an emoji is a picture the phone draws, so the blend let
 * the original reds and blacks through, and the box around it read as a badge
 * glued to every row. Here each flag is a 20x14 dp rectangle painted from three
 * greens of this app's palette - [FLAG_DEEP], [FLAG_MID] and [FLAG_LIGHT] - with
 * the shapes that make a country recognisable at that size: bands, a Nordic
 * cross, a crescent, a checkered shield. No border, no blend, no emoji font in
 * the layout path.
 *
 * Two drawings live here. The twenty-four flags that shipped in 1.4.1 keep the
 * exact geometry they had, hand-drawn one country at a time in [drawFlag]. Every
 * other code the offline country table can return is painted from [FLAG_TABLE],
 * one row per country: a layout from the small set of flag structures below, the
 * order of the three inks down its elements, and the mark that sits on top. The
 * table covers the 250 country and territory codes PocketCore's offline address index
 * can report. Lite ships no such index yet, because it has no peers.
 *
 * A code the table cannot place - null, blank, "ZZ", "XX", a one-letter string -
 * gets a two-letter mini badge in the same palette instead of a wrong flag: a
 * made-up flag would be a lie about where a peer is.
 */
private val FLAG_DEEP = Color(LiteColors.FLAG_DEEP)
private val FLAG_MID = Color(LiteColors.FLAG_MID)
private val FLAG_LIGHT = Color(LiteColors.FLAG_LIGHT)

/** The width and height of one flag; the row aligns its two text lines to it. */
internal val FlagWidth = 20.dp
internal val FlagHeight = 14.dp

/** One of the three inks a flag is painted with, as the table spells it. */
internal fun flagInk(letter: Char): Color = when (letter) {
    'S' -> FLAG_MID
    'C' -> FLAG_LIGHT
    else -> FLAG_DEEP
}

// --- The twenty-four hand-drawn flags (1.4.1, unchanged) --------------------

/** The countries [drawFlag] draws by hand. */
internal enum class FlagStyle {
    KR, US, JP, DE, GB, CH, TW, HR, NO, FR, NL, CA, SG, AU, FI, SE, CN, RU, IN, BR, PL, IT, ES, VN,
    UNKNOWN
}

/**
 * Which hand drawing a country code gets, if any.
 *
 * Unknown, blank and null all land on [FlagStyle.UNKNOWN]; the caller then asks
 * [FLAG_TABLE] and, failing that, shows the letters.
 */
internal fun flagStyle(country: String?): FlagStyle {
    val code = country?.trim()?.uppercase() ?: return FlagStyle.UNKNOWN
    return when (code) {
        "KR" -> FlagStyle.KR
        "US" -> FlagStyle.US
        "JP" -> FlagStyle.JP
        "DE" -> FlagStyle.DE
        "GB" -> FlagStyle.GB
        "CH" -> FlagStyle.CH
        "TW" -> FlagStyle.TW
        "HR" -> FlagStyle.HR
        "NO" -> FlagStyle.NO
        "FR" -> FlagStyle.FR
        "NL" -> FlagStyle.NL
        "CA" -> FlagStyle.CA
        "SG" -> FlagStyle.SG
        "AU" -> FlagStyle.AU
        "FI" -> FlagStyle.FI
        "SE" -> FlagStyle.SE
        "CN" -> FlagStyle.CN
        "RU" -> FlagStyle.RU
        "IN" -> FlagStyle.IN
        "BR" -> FlagStyle.BR
        "PL" -> FlagStyle.PL
        "IT" -> FlagStyle.IT
        "ES" -> FlagStyle.ES
        "VN" -> FlagStyle.VN
        else -> FlagStyle.UNKNOWN
    }
}

// --- The table: one row for every other country code ------------------------

/**
 * The structures a flag in [FLAG_TABLE] can be built from.
 *
 * Each name is one drawing, not one country: the ink string says what colour
 * each part takes, so FR and IT are the same layout with a different order.
 */
internal enum class FlagLayout {
    /** One field. */
    SOLID,

    /** Two, three, four, five or six equal horizontal bands, top to bottom. */
    H2, H3, H4, H5, H6,

    /** Three horizontal bands with the top one half the height: CO, EC, VE. */
    H3_TALL,

    /** Two or three equal vertical bands, hoist to fly. */
    V2, V3,

    /** A field with an offset cross and, when a third ink is given, its fimbriation. */
    NORDIC,

    /** A field with a centred cross: CH, GE, GG, DM. */
    CROSS,

    /** A field with a small cross in the canton: TO, WF. */
    CANTON_CROSS,

    /** Stripes with a block over their hoist end: US, CL, MY, GR, LR. */
    CANTON_STRIPES,

    /** A field with a small Union Jack in the canton: AU, NZ, FJ, KY. */
    JACK_CANTON,

    /** Bands with a triangle from the hoist edge: CZ, PH, CU, PS. */
    HOIST_TRIANGLE,

    /** A field with a triangle rising from the bottom edge: AG, LC. */
    BOTTOM_TRIANGLE,

    /** A field crossed by one diagonal band, with an optional fimbriation. */
    DIAGONAL,

    /** Three diagonal fields: CG, TZ, NA. */
    DIAGONAL_STRIPES,

    /** A field with a saltire: JM, BI, JE. */
    SALTIRE,

    /** Four quarters: PA. */
    QUARTERED,

    /** Four quarters under a cross: DO. */
    QUARTERED_CROSS,

    /** The double pennon: NP. */
    PENNANT,

    /** A field with a Y across it: ZA. */
    Y_SHAPE,

    /** Rays fanning from the hoist foot: SC. */
    RAYS,

    /** A field with a serrated hoist edge: BH, QA. */
    SERRATED_HOIST,

    /** Bands with a trapezoid at the hoist: KW. */
    TRAPEZOID_HOIST,

    /** Three bands with a vertical bar at the hoist: AE, CF, BY, PK, OM. */
    HOIST_BAR
}

/** The small figures a flag can carry over its structure. */
internal enum class FlagMark {
    NONE, STAR, STARS_FOUR, STARS_CLUSTER, DISC, CRESCENT, CRESCENT_STAR, SHIELD, DIAMOND, SUN, CROSS
}

/**
 * Where a [FlagMark] sits.
 *
 * [FLY] is the half away from the hoist, which is where a British-style ensign
 * carries its badge: the canton is already at hoist.
 */
internal enum class FlagSpot { CENTER, CANTON, HOIST, TOP, FLY }

/**
 * One country's flag, as data.
 *
 * [ink] is one letter per part, read in the order the layout documents: 'N' for
 * the deep, 'S' for the middle green, 'C' for the light one. A short string repeats, so a
 * solid field is one letter and a six-band flag is two. [markInk] colours the
 * mark; blank means the last letter of [ink].
 */
internal data class FlagSpec(
    val layout: FlagLayout,
    val ink: String,
    val mark: FlagMark = FlagMark.NONE,
    val spot: FlagSpot = FlagSpot.CENTER,
    val markInk: Char = ' '
)

/** The colour of the part at [index], wrapping a short ink string. */
internal fun FlagSpec.inkAt(index: Int): Color = flagInk(ink[index % ink.length])

/** The colour of the mark. */
internal fun FlagSpec.markColor(): Color = flagInk(markInk.takeIf { it != ' ' } ?: ink.last())

/**
 * Every country code the offline table can return, and the five ISO codes it
 * does not carry, mapped to a drawing.
 *
 * The rows are grouped by layout, which is what makes 250 flags out of a small
 * set of shapes; the ink order inside a row is what keeps FR, IT and IE apart.
 */
private val FLAG_TABLE: Map<String, FlagSpec> = mapOf(
    // Solid fields, with the mark that tells them apart.
    "AL" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "AQ" to FlagSpec(FlagLayout.SOLID, "S"),
    "BD" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.DISC, FlagSpot.CENTER, 'N'),
    "BL" to FlagSpec(FlagLayout.SOLID, "N", FlagMark.SHIELD, FlagSpot.CENTER, 'S'),
    "CC" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.SUN, FlagSpot.CENTER, 'N'),
    "CY" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "FM" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'N'),
    "GD" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'N'),
    "GP" to FlagSpec(FlagLayout.SOLID, "N", FlagMark.DIAMOND, FlagSpot.CENTER, 'S'),
    "GU" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.DIAMOND, FlagSpot.CENTER, 'N'),
    "HK" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.STARS_CLUSTER, FlagSpot.CENTER, 'N'),
    "IM" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'N'),
    "KG" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.SUN, FlagSpot.CENTER, 'N'),
    "KZ" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.SUN, FlagSpot.CENTER, 'N'),
    "LK" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "MA" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.STAR, FlagSpot.CENTER, 'N'),
    "ME" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "MF" to FlagSpec(FlagLayout.SOLID, "N", FlagMark.DIAMOND, FlagSpot.CENTER, 'S'),
    "MK" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.SUN, FlagSpot.CENTER, 'N'),
    "MO" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.STARS_CLUSTER, FlagSpot.CENTER, 'N'),
    "MP" to FlagSpec(FlagLayout.SOLID, "N", FlagMark.STAR, FlagSpot.CENTER, 'S'),
    "MQ" to FlagSpec(FlagLayout.SOLID, "N", FlagMark.SHIELD, FlagSpot.CENTER, 'S'),
    "MV" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.CRESCENT, FlagSpot.CENTER, 'N'),
    "PM" to FlagSpec(FlagLayout.SOLID, "N", FlagMark.STAR, FlagSpot.CENTER, 'S'),
    "PW" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.DISC, FlagSpot.CENTER, 'N'),
    "RE" to FlagSpec(FlagLayout.SOLID, "N", FlagMark.SUN, FlagSpot.CENTER, 'S'),
    "SA" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "SO" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.STAR, FlagSpot.CENTER, 'N'),
    "TK" to FlagSpec(FlagLayout.SOLID, "N", FlagMark.STARS_CLUSTER, FlagSpot.CENTER, 'S'),
    "TM" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.CRESCENT_STAR, FlagSpot.CENTER, 'N'),
    "TN" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.CRESCENT_STAR, FlagSpot.CENTER, 'N'),
    "TO" to FlagSpec(FlagLayout.CANTON_CROSS, "SN"),
    "TR" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.CRESCENT_STAR, FlagSpot.CENTER, 'N'),
    "VI" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.STAR, FlagSpot.CENTER, 'N'),
    "WF" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.CROSS, FlagSpot.CANTON, 'N'),
    "WS" to FlagSpec(FlagLayout.SOLID, "C", FlagMark.STARS_CLUSTER, FlagSpot.CENTER, 'N'),
    "XK" to FlagSpec(FlagLayout.SOLID, "N", FlagMark.STARS_CLUSTER, FlagSpot.CENTER, 'S'),
    "YT" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "ZM" to FlagSpec(FlagLayout.SOLID, "S", FlagMark.DIAMOND, FlagSpot.CENTER, 'N'),

    // Two horizontal bands.
    "AO" to FlagSpec(FlagLayout.H2, "CN", FlagMark.SHIELD, FlagSpot.CENTER, 'S'),
    "AW" to FlagSpec(FlagLayout.H2, "SC", FlagMark.STAR, FlagSpot.HOIST, 'N'),
    "BF" to FlagSpec(FlagLayout.H2, "CS", FlagMark.STAR, FlagSpot.CENTER, 'N'),
    "CW" to FlagSpec(FlagLayout.H2, "NC", FlagMark.STARS_FOUR, FlagSpot.HOIST, 'N'),
    "DZ" to FlagSpec(FlagLayout.H2, "NS", FlagMark.CRESCENT, FlagSpot.CENTER, 'N'),
    "GI" to FlagSpec(FlagLayout.H2, "SC", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "GL" to FlagSpec(FlagLayout.H2, "SC", FlagMark.DISC, FlagSpot.CENTER, 'N'),
    "HT" to FlagSpec(FlagLayout.H2, "NC", FlagMark.SHIELD, FlagSpot.CANTON, 'S'),
    "ID" to FlagSpec(FlagLayout.H2, "CS"),
    "KI" to FlagSpec(FlagLayout.H2, "CS", FlagMark.SUN, FlagSpot.CENTER, 'N'),
    "LI" to FlagSpec(FlagLayout.H2, "NC", FlagMark.SHIELD, FlagSpot.CANTON, 'S'),
    "MC" to FlagSpec(FlagLayout.H2, "CS"),
    "SM" to FlagSpec(FlagLayout.H2, "SC", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "SX" to FlagSpec(FlagLayout.H2, "CN", FlagMark.SHIELD, FlagSpot.CENTER, 'S'),
    "UA" to FlagSpec(FlagLayout.H2, "NS"),

    // Three horizontal bands.
    "AM" to FlagSpec(FlagLayout.H3, "CNC"),
    "AR" to FlagSpec(FlagLayout.H3, "SCS", FlagMark.SUN, FlagSpot.CENTER, 'N'),
    "AT" to FlagSpec(FlagLayout.H3, "CSC"),
    "AZ" to FlagSpec(FlagLayout.H3, "NCS", FlagMark.CRESCENT_STAR, FlagSpot.CENTER, 'N'),
    "BG" to FlagSpec(FlagLayout.H3, "SCN"),
    "BO" to FlagSpec(FlagLayout.H3, "CNS", FlagMark.SHIELD, FlagSpot.CENTER, 'C'),
    "BQ" to FlagSpec(FlagLayout.H3, "SNS", FlagMark.STAR, FlagSpot.CENTER, 'C'),
    "BW" to FlagSpec(FlagLayout.H3, "SNS"),
    "BZ" to FlagSpec(FlagLayout.H3, "CNC", FlagMark.DISC, FlagSpot.CENTER, 'S'),
    "CV" to FlagSpec(FlagLayout.H3, "NSN", FlagMark.STARS_CLUSTER, FlagSpot.CENTER, 'N'),
    "EE" to FlagSpec(FlagLayout.H3, "NSC"),
    "EG" to FlagSpec(FlagLayout.H3, "CSN", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "ET" to FlagSpec(FlagLayout.H3, "SCN", FlagMark.DISC, FlagSpot.CENTER, 'N'),
    "GA" to FlagSpec(FlagLayout.H3, "SCN"),
    "GH" to FlagSpec(FlagLayout.H3, "CSN", FlagMark.STAR, FlagSpot.CENTER, 'N'),
    "GM" to FlagSpec(FlagLayout.H3, "CNS"),
    "HN" to FlagSpec(FlagLayout.H3, "NSN", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'N'),
    "HU" to FlagSpec(FlagLayout.H3, "CSC"),
    "IL" to FlagSpec(FlagLayout.H3, "NSN", FlagMark.STAR, FlagSpot.CENTER, 'N'),
    "IQ" to FlagSpec(FlagLayout.H3, "CNS", FlagMark.SHIELD, FlagSpot.CENTER, 'C'),
    "IR" to FlagSpec(FlagLayout.H3, "SNC", FlagMark.SHIELD, FlagSpot.CENTER, 'C'),
    "KE" to FlagSpec(FlagLayout.H3, "NCS", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "KH" to FlagSpec(FlagLayout.H3, "NCN", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "KP" to FlagSpec(FlagLayout.H3, "NSC", FlagMark.STAR, FlagSpot.HOIST, 'N'),
    "LA" to FlagSpec(FlagLayout.H3, "CNC", FlagMark.DISC, FlagSpot.CENTER, 'S'),
    "LB" to FlagSpec(FlagLayout.H3, "CSC", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "LS" to FlagSpec(FlagLayout.H3, "NSN", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "LT" to FlagSpec(FlagLayout.H3, "CSN"),
    "LU" to FlagSpec(FlagLayout.H3, "CNS"),
    "LV" to FlagSpec(FlagLayout.H3, "CSC"),
    "LY" to FlagSpec(FlagLayout.H3, "CNS", FlagMark.CRESCENT_STAR, FlagSpot.CENTER, 'S'),
    "MM" to FlagSpec(FlagLayout.H3, "SNC", FlagMark.STAR, FlagSpot.CENTER, 'C'),
    "MN" to FlagSpec(FlagLayout.H3, "CNC", FlagMark.SHIELD, FlagSpot.HOIST, 'S'),
    "MR" to FlagSpec(FlagLayout.H3, "CSC", FlagMark.CRESCENT_STAR, FlagSpot.CENTER, 'N'),
    "MW" to FlagSpec(FlagLayout.H3, "NCS", FlagMark.SUN, FlagSpot.CENTER, 'N'),
    "NC" to FlagSpec(FlagLayout.H3, "NSC", FlagMark.DISC, FlagSpot.CENTER, 'N'),
    "NE" to FlagSpec(FlagLayout.H3, "CSN", FlagMark.DISC, FlagSpot.CENTER, 'N'),
    "NI" to FlagSpec(FlagLayout.H3, "NSN", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "NR" to FlagSpec(FlagLayout.H3, "NCN", FlagMark.STAR, FlagSpot.TOP, 'S'),
    "PF" to FlagSpec(FlagLayout.H3, "CSC", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "PY" to FlagSpec(FlagLayout.H3, "CNS", FlagMark.SHIELD, FlagSpot.CENTER, 'C'),
    "RS" to FlagSpec(FlagLayout.H3, "CNS", FlagMark.SHIELD, FlagSpot.CENTER, 'C'),
    "RW" to FlagSpec(FlagLayout.H3, "NCS", FlagMark.SUN, FlagSpot.CENTER, 'N'),
    "SI" to FlagSpec(FlagLayout.H3, "SNC", FlagMark.SHIELD, FlagSpot.CENTER, 'S'),
    "SK" to FlagSpec(FlagLayout.H3, "SNC", FlagMark.SHIELD, FlagSpot.CENTER, 'C'),
    "SL" to FlagSpec(FlagLayout.H3, "SCS"),
    "SR" to FlagSpec(FlagLayout.H3, "SNC", FlagMark.STAR, FlagSpot.CENTER, 'C'),
    "SV" to FlagSpec(FlagLayout.H3, "NSN", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "SY" to FlagSpec(FlagLayout.H3, "CSN", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'N'),
    "SZ" to FlagSpec(FlagLayout.H3, "NCN", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "TJ" to FlagSpec(FlagLayout.H3, "CSC", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "UZ" to FlagSpec(FlagLayout.H3, "NSN", FlagMark.CRESCENT_STAR, FlagSpot.HOIST, 'N'),
    "YE" to FlagSpec(FlagLayout.H3, "CSN"),

    // Half-height first band: the yellow-blue-red family.
    "CO" to FlagSpec(FlagLayout.H3_TALL, "SNC"),
    "EC" to FlagSpec(FlagLayout.H3_TALL, "SNC", FlagMark.SHIELD, FlagSpot.CENTER, 'S'),
    "VE" to FlagSpec(FlagLayout.H3_TALL, "SNC", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'C'),

    // Four, five and six bands.
    "KM" to FlagSpec(FlagLayout.H4, "SCSN", FlagMark.CRESCENT_STAR, FlagSpot.HOIST, 'N'),
    "MU" to FlagSpec(FlagLayout.H4, "CNCS"),
    "CR" to FlagSpec(FlagLayout.H5, "NSCSN"),
    "TH" to FlagSpec(FlagLayout.H5, "CSNSC"),
    "UG" to FlagSpec(FlagLayout.H6, "NCNCNC", FlagMark.DISC, FlagSpot.CENTER, 'N'),

    // Two vertical bands.
    "MT" to FlagSpec(FlagLayout.V2, "SC", FlagMark.CROSS, FlagSpot.CANTON, 'N'),
    "PT" to FlagSpec(FlagLayout.V2, "SC", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "VA" to FlagSpec(FlagLayout.V2, "SC", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),

    // Three vertical bands.
    "AD" to FlagSpec(FlagLayout.V3, "NCS", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "AF" to FlagSpec(FlagLayout.V3, "NCS", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "BB" to FlagSpec(FlagLayout.V3, "NCN", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "BE" to FlagSpec(FlagLayout.V3, "NCS"),
    "CI" to FlagSpec(FlagLayout.V3, "CSC"),
    "CM" to FlagSpec(FlagLayout.V3, "SNC", FlagMark.STAR, FlagSpot.CENTER, 'S'),
    "GN" to FlagSpec(FlagLayout.V3, "CSN"),
    "GT" to FlagSpec(FlagLayout.V3, "NSN", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "IE" to FlagSpec(FlagLayout.V3, "SNC"),
    "MD" to FlagSpec(FlagLayout.V3, "NCN", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "ML" to FlagSpec(FlagLayout.V3, "SCN"),
    "MX" to FlagSpec(FlagLayout.V3, "SNC", FlagMark.SHIELD, FlagSpot.CENTER, 'C'),
    "NG" to FlagSpec(FlagLayout.V3, "SCS"),
    "PE" to FlagSpec(FlagLayout.V3, "CSC", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "RO" to FlagSpec(FlagLayout.V3, "NCN"),
    "SN" to FlagSpec(FlagLayout.V3, "SCN", FlagMark.STAR, FlagSpot.CENTER, 'N'),
    "TD" to FlagSpec(FlagLayout.V3, "NCN"),
    "NF" to FlagSpec(FlagLayout.V3, "SCS", FlagMark.DIAMOND, FlagSpot.CENTER, 'N'),
    "VC" to FlagSpec(FlagLayout.V3, "NSN", FlagMark.DIAMOND, FlagSpot.CENTER, 'N'),

    // Nordic crosses, with the fimbriation as the third ink.
    "AX" to FlagSpec(FlagLayout.NORDIC, "NCS"),
    "BV" to FlagSpec(FlagLayout.NORDIC, "NCS"),
    "DK" to FlagSpec(FlagLayout.NORDIC, "CS"),
    "FO" to FlagSpec(FlagLayout.NORDIC, "SCN"),
    "IS" to FlagSpec(FlagLayout.NORDIC, "SNC"),
    "SJ" to FlagSpec(FlagLayout.NORDIC, "NCS"),

    // Centred crosses.
    "DM" to FlagSpec(FlagLayout.CROSS, "SN", FlagMark.SHIELD, FlagSpot.CENTER, 'C'),
    "GE" to FlagSpec(FlagLayout.CROSS, "SC", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'N'),
    "GG" to FlagSpec(FlagLayout.CROSS, "SC"),

    // Stripes with a canton.
    "CL" to FlagSpec(FlagLayout.CANTON_STRIPES, "SCN", FlagMark.STAR, FlagSpot.CANTON, 'S'),
    "GR" to FlagSpec(FlagLayout.CANTON_STRIPES, "SNN"),
    "LR" to FlagSpec(FlagLayout.CANTON_STRIPES, "CSN", FlagMark.STAR, FlagSpot.CANTON, 'S'),
    "MY" to FlagSpec(FlagLayout.CANTON_STRIPES, "CSN", FlagMark.CRESCENT_STAR, FlagSpot.CANTON, 'S'),
    "TG" to FlagSpec(FlagLayout.CANTON_STRIPES, "SCN", FlagMark.STAR, FlagSpot.CANTON, 'S'),
    "UM" to FlagSpec(FlagLayout.CANTON_STRIPES, "SCN", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'S'),
    "UY" to FlagSpec(FlagLayout.CANTON_STRIPES, "SCN", FlagMark.SUN, FlagSpot.CANTON, 'C'),

    // The Union Jack and the flags that keep it in the canton.
    "AI" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.SHIELD, FlagSpot.FLY, 'C'),
    "BM" to FlagSpec(FlagLayout.JACK_CANTON, "CSC"),
    "CK" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.STARS_CLUSTER, FlagSpot.CENTER, 'N'),
    "FJ" to FlagSpec(FlagLayout.JACK_CANTON, "SNC"),
    "FK" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.DIAMOND, FlagSpot.FLY, 'C'),
    "GS" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.STAR, FlagSpot.FLY, 'C'),
    "HM" to FlagSpec(FlagLayout.JACK_CANTON, "NSC"),
    "IO" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.STARS_FOUR, FlagSpot.FLY, 'C'),
    "KY" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.SHIELD, FlagSpot.FLY, 'C'),
    "MS" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.SHIELD, FlagSpot.FLY, 'C'),
    "NU" to FlagSpec(FlagLayout.JACK_CANTON, "SNC", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'S'),
    "NZ" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.STARS_FOUR, FlagSpot.FLY, 'C'),
    "PN" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.SHIELD, FlagSpot.FLY, 'C'),
    "SH" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.DISC, FlagSpot.FLY, 'C'),
    "TC" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.SHIELD, FlagSpot.FLY, 'C'),
    "TF" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.CROSS, FlagSpot.FLY, 'C'),
    "TV" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.STARS_CLUSTER, FlagSpot.FLY, 'C'),
    "VG" to FlagSpec(FlagLayout.JACK_CANTON, "NSC", FlagMark.SHIELD, FlagSpot.FLY, 'C'),

    // A triangle from the hoist edge.
    "AS" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "NCS"),
    "BA" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "NCS", FlagMark.STARS_CLUSTER, FlagSpot.CENTER, 'N'),
    "BS" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "SCN"),
    "CU" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "NSC", FlagMark.STAR, FlagSpot.HOIST, 'N'),
    "CZ" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "SCN"),
    "DJ" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "NSC", FlagMark.STAR, FlagSpot.HOIST, 'N'),
    "EH" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "NSC", FlagMark.CRESCENT_STAR, FlagSpot.CENTER, 'N'),
    "ER" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "SNC"),
    "GQ" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "SSC", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "GY" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "SNC"),
    "JO" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "NSS", FlagMark.STAR, FlagSpot.HOIST, 'N'),
    "MZ" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "SNS", FlagMark.STAR, FlagSpot.HOIST, 'N'),
    "PH" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "NCS", FlagMark.STAR, FlagSpot.HOIST, 'N'),
    "PR" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "CSN", FlagMark.STAR, FlagSpot.HOIST, 'S'),
    "PS" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "NSS"),
    "SD" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "CSN"),
    "SS" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "NCS", FlagMark.STAR, FlagSpot.HOIST, 'N'),
    "TL" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "CSN", FlagMark.STAR, FlagSpot.HOIST, 'C'),
    "VU" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "CSN", FlagMark.SHIELD, FlagSpot.CENTER, 'S'),
    "ZW" to FlagSpec(FlagLayout.HOIST_TRIANGLE, "SNS", FlagMark.STAR, FlagSpot.HOIST, 'N'),

    // A triangle rising from the bottom edge.
    "AG" to FlagSpec(FlagLayout.BOTTOM_TRIANGLE, "CNS", FlagMark.SUN, FlagSpot.TOP, 'N'),
    "LC" to FlagSpec(FlagLayout.BOTTOM_TRIANGLE, "NCS"),

    // One diagonal band.
    "BN" to FlagSpec(FlagLayout.DIAGONAL, "SNS", FlagMark.SHIELD, FlagSpot.CENTER, 'C'),
    "BT" to FlagSpec(FlagLayout.DIAGONAL, "SCN", FlagMark.SHIELD, FlagSpot.CENTER, 'N'),
    "CD" to FlagSpec(FlagLayout.DIAGONAL, "NCS"),
    "CX" to FlagSpec(FlagLayout.DIAGONAL, "NS"),
    "GF" to FlagSpec(FlagLayout.DIAGONAL, "SC", FlagMark.STAR, FlagSpot.CENTER, 'N'),
    "KN" to FlagSpec(FlagLayout.DIAGONAL, "SCN", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'N'),
    "MH" to FlagSpec(FlagLayout.DIAGONAL, "NCS", FlagMark.STAR, FlagSpot.CANTON, 'S'),
    "PG" to FlagSpec(FlagLayout.DIAGONAL, "CN", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'S'),
    "SB" to FlagSpec(FlagLayout.DIAGONAL, "NSC", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'N'),
    "TT" to FlagSpec(FlagLayout.DIAGONAL, "CNS"),

    // Three diagonal fields.
    "CG" to FlagSpec(FlagLayout.DIAGONAL_STRIPES, "CSN"),
    "NA" to FlagSpec(FlagLayout.DIAGONAL_STRIPES, "SNC", FlagMark.SUN, FlagSpot.CENTER, 'N'),
    "TZ" to FlagSpec(FlagLayout.DIAGONAL_STRIPES, "NSC"),

    // Saltires.
    "BI" to FlagSpec(FlagLayout.SALTIRE, "CS", FlagMark.DISC, FlagSpot.CENTER, 'N'),
    "JE" to FlagSpec(FlagLayout.SALTIRE, "SC"),
    "JM" to FlagSpec(FlagLayout.SALTIRE, "SN"),

    // Four quarters.
    "DO" to FlagSpec(FlagLayout.QUARTERED_CROSS, "SNC"),
    "PA" to FlagSpec(FlagLayout.QUARTERED, "SNCS", FlagMark.STAR, FlagSpot.CENTER, 'N'),

    // Bands with a bar at the hoist.
    "AE" to FlagSpec(FlagLayout.HOIST_BAR, "CSCN"),
    "BJ" to FlagSpec(FlagLayout.HOIST_BAR, "SCSN"),
    "BY" to FlagSpec(FlagLayout.HOIST_BAR, "CCSN"),
    "CF" to FlagSpec(FlagLayout.HOIST_BAR, "CNSC", FlagMark.STAR, FlagSpot.CANTON, 'S'),
    "GW" to FlagSpec(FlagLayout.HOIST_BAR, "CSNC", FlagMark.STAR, FlagSpot.CENTER, 'C'),
    "MG" to FlagSpec(FlagLayout.HOIST_BAR, "SSCN"),
    "OM" to FlagSpec(FlagLayout.HOIST_BAR, "CSCS"),
    "PK" to FlagSpec(FlagLayout.HOIST_BAR, "SCCC", FlagMark.CRESCENT_STAR, FlagSpot.CENTER, 'N'),
    "ST" to FlagSpec(FlagLayout.HOIST_BAR, "CSNC", FlagMark.STARS_FOUR, FlagSpot.CENTER, 'C'),

    // The one-off structures.
    "BH" to FlagSpec(FlagLayout.SERRATED_HOIST, "SC"),
    "NP" to FlagSpec(FlagLayout.PENNANT, "CN"),
    "QA" to FlagSpec(FlagLayout.SERRATED_HOIST, "SC"),
    "SC" to FlagSpec(FlagLayout.RAYS, "NCCSS"),
    "KW" to FlagSpec(FlagLayout.TRAPEZOID_HOIST, "SSCN"),
    "ZA" to FlagSpec(FlagLayout.Y_SHAPE, "CNS")
)

/** A country's flag: one of the hand drawings, a table row, or the letters. */
internal sealed interface FlagDesign {
    /** One of the 24 flags drawn by hand in 1.4.1. */
    data class Hand(val style: FlagStyle) : FlagDesign

    /** A country the table can build from [FlagLayout], [FlagMark] and ink. */
    data class Table(val spec: FlagSpec) : FlagDesign

    /** No drawing: the code itself, in the fallback badge. */
    data object Letters : FlagDesign
}

/**
 * How to draw [country].
 *
 * The hand-drawn flags win over the table so that the countries that shipped in
 * 1.4.1 keep the exact picture they had; the table answers for everything else
 * the country index can report.
 */
internal fun flagDesign(country: String?): FlagDesign {
    val code = country?.trim()?.uppercase() ?: return FlagDesign.Letters
    if (code.length != 2) return FlagDesign.Letters
    val hand = flagStyle(code)
    if (hand != FlagStyle.UNKNOWN) return FlagDesign.Hand(hand)
    val spec = FLAG_TABLE[code] ?: return FlagDesign.Letters
    return FlagDesign.Table(spec)
}

/** One peer's flag: a drawn rectangle, or the country's two letters. */
@Composable
fun PeerFlag(network: PeerNetwork, country: String?, modifier: Modifier = Modifier) {
    when (network) {
        // A Tor or I2P peer has no address a country table could answer for,
        // so it gets its network's name where the flag would sit: the same
        // 20x14 dp badge the fallback letters use, filled with the field dark.
        PeerNetwork.TOR -> NetworkBadge("TOR", modifier)
        PeerNetwork.I2P -> NetworkBadge("I2P", modifier)
        PeerNetwork.CLEARNET -> when (val design = flagDesign(country)) {
            FlagDesign.Letters -> FlagLetters(country, modifier)
            is FlagDesign.Hand -> Canvas(
                modifier
                    .width(FlagWidth)
                    .height(FlagHeight)
                    .clip(RoundedCornerShape(2.dp))
            ) {
                drawFlag(design.style)
            }
            is FlagDesign.Table -> Canvas(
                modifier
                    .width(FlagWidth)
                    .height(FlagHeight)
                    .clip(RoundedCornerShape(2.dp))
            ) {
                drawTableFlag(design.spec)
            }
        }
    }
}

/** The letters of a network's name, in sky on the flag dark. */
@Composable
private fun NetworkBadge(label: String, modifier: Modifier = Modifier) {
    Box(
        modifier
            .width(FlagWidth)
            .height(FlagHeight)
            .clip(RoundedCornerShape(2.dp))
            .background(FLAG_DEEP),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = FLAG_MID,
            fontSize = 6.sp,
            lineHeight = 6.sp,
            fontFamily = Mono,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.4).sp,
            maxLines = 1
        )
    }
}

/** The fallback: the code itself, in emerald on the flag's dark. */
@Composable
private fun FlagLetters(country: String?, modifier: Modifier = Modifier) {
    val letters = country?.trim()?.uppercase()?.takeIf { it.length == 2 } ?: "--"
    Box(
        modifier
            .width(FlagWidth)
            .height(FlagHeight)
            .clip(RoundedCornerShape(2.dp))
            .background(FLAG_DEEP),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = letters,
            color = FLAG_LIGHT,
            fontSize = 7.sp,
            lineHeight = 7.sp,
            fontFamily = Mono,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = (-0.3).sp,
            maxLines = 1
        )
    }
}

/**
 * Paints one table flag into the whole canvas: its structure first, then the
 * mark it carries. Both start by covering the rectangle, so no flag depends on
 * what was drawn before it.
 */
private fun DrawScope.drawTableFlag(spec: FlagSpec) {
    drawStructure(spec)
    drawMark(spec)
}

private fun DrawScope.drawStructure(spec: FlagSpec) {
    when (spec.layout) {
        FlagLayout.SOLID -> fillAll(spec.inkAt(0))

        FlagLayout.H2 -> {
            hBand(0f, 0.5f, spec.inkAt(0))
            hBand(0.5f, 1f, spec.inkAt(1))
        }
        FlagLayout.H3 -> for (band in 0 until 3) {
            hBand(band / 3f, (band + 1) / 3f, spec.inkAt(band))
        }
        FlagLayout.H3_TALL -> {
            hBand(0f, 0.5f, spec.inkAt(0))
            hBand(0.5f, 0.75f, spec.inkAt(1))
            hBand(0.75f, 1f, spec.inkAt(2))
        }
        FlagLayout.H4 -> for (band in 0 until 4) {
            hBand(band / 4f, (band + 1) / 4f, spec.inkAt(band))
        }
        FlagLayout.H5 -> for (band in 0 until 5) {
            hBand(band / 5f, (band + 1) / 5f, spec.inkAt(band))
        }
        FlagLayout.H6 -> for (band in 0 until 6) {
            hBand(band / 6f, (band + 1) / 6f, spec.inkAt(band))
        }

        FlagLayout.V2 -> {
            vBand(0f, 0.5f, spec.inkAt(0))
            vBand(0.5f, 1f, spec.inkAt(1))
        }
        FlagLayout.V3 -> for (band in 0 until 3) {
            vBand(band / 3f, (band + 1) / 3f, spec.inkAt(band))
        }

        // The cross sits nearer the hoist, as every Nordic flag's does. A third
        // ink is the fimbriation around it.
        FlagLayout.NORDIC -> {
            fillAll(spec.inkAt(0))
            if (spec.ink.length >= 3) {
                block(0.26f, 0.50f, 0f, 1f, spec.inkAt(2))
                block(0f, 1f, 0.36f, 0.64f, spec.inkAt(2))
            }
            block(0.30f, 0.46f, 0f, 1f, spec.inkAt(1))
            block(0f, 1f, 0.42f, 0.58f, spec.inkAt(1))
        }

        FlagLayout.CROSS -> {
            fillAll(spec.inkAt(0))
            block(0.42f, 0.58f, 0.16f, 0.84f, spec.inkAt(1))
            block(0.20f, 0.80f, 0.40f, 0.60f, spec.inkAt(1))
        }

        FlagLayout.CANTON_CROSS -> {
            fillAll(spec.inkAt(0))
            block(0.20f, 0.30f, 0.06f, 0.44f, spec.inkAt(1))
            block(0.06f, 0.44f, 0.20f, 0.30f, spec.inkAt(1))
        }

        FlagLayout.CANTON_STRIPES -> {
            for (stripe in 0 until 7) {
                val share = 1f / 7f
                hBand(stripe * share, (stripe + 1) * share, spec.inkAt(stripe % 2))
            }
            block(0f, 0.5f, 0f, 0.5f, spec.inkAt(2))
        }

        // The canton is drawn as the flag's own cross in two inks: at 20x14 the
        // pattern reads as a corner that is not the field, which is the point.
        FlagLayout.JACK_CANTON -> {
            fillAll(spec.inkAt(0))
            block(0f, 0.5f, 0f, 0.5f, spec.inkAt(1))
            block(0.20f, 0.30f, 0f, 0.5f, spec.inkAt(2))
            block(0f, 0.5f, 0.20f, 0.30f, spec.inkAt(2))
        }

        FlagLayout.HOIST_TRIANGLE -> {
            hBand(0f, 0.5f, spec.inkAt(0))
            hBand(0.5f, 1f, spec.inkAt(1))
            hoistTriangle(spec.inkAt(2))
        }

        FlagLayout.BOTTOM_TRIANGLE -> {
            fillAll(spec.inkAt(0))
            triangle(0f, 1f, 1f, 1f, 0.5f, 0.30f, spec.inkAt(1))
            triangle(0.22f, 1f, 0.78f, 1f, 0.5f, 0.55f, spec.inkAt(2))
        }

        FlagLayout.DIAGONAL -> {
            fillAll(spec.inkAt(0))
            if (spec.ink.length >= 3) diagonalBand(spec.inkAt(2), 0.34f)
            diagonalBand(spec.inkAt(1), 0.20f)
        }

        FlagLayout.DIAGONAL_STRIPES -> {
            fillAll(spec.inkAt(0))
            triangle(0f, 0f, 1f, 0f, 0f, 1f, spec.inkAt(1))
            diagonalBand(spec.inkAt(2), 0.22f)
        }

        FlagLayout.SALTIRE -> {
            fillAll(spec.inkAt(0))
            val width = size.height * 0.20f
            drawLine(spec.inkAt(1), Offset(0f, 0f), Offset(size.width, size.height), strokeWidth = width)
            drawLine(spec.inkAt(1), Offset(0f, size.height), Offset(size.width, 0f), strokeWidth = width)
        }

        FlagLayout.QUARTERED -> {
            fillAll(spec.inkAt(0))
            block(0.5f, 1f, 0f, 0.5f, spec.inkAt(1))
            block(0f, 0.5f, 0.5f, 1f, spec.inkAt(2))
            block(0.5f, 1f, 0.5f, 1f, spec.inkAt(3))
        }

        FlagLayout.QUARTERED_CROSS -> {
            fillAll(spec.inkAt(1))
            block(0.5f, 1f, 0f, 0.5f, spec.inkAt(2))
            block(0f, 0.5f, 0.5f, 1f, spec.inkAt(2))
            block(0.42f, 0.58f, 0f, 1f, spec.inkAt(0))
            block(0f, 1f, 0.42f, 0.58f, spec.inkAt(0))
        }

        FlagLayout.PENNANT -> {
            val body = Path().apply {
                moveTo(size.width * 0.10f, 0f)
                lineTo(size.width * 0.62f, size.height * 0.26f)
                lineTo(size.width * 0.32f, size.height * 0.50f)
                lineTo(size.width * 0.64f, size.height * 0.76f)
                lineTo(size.width * 0.10f, size.height)
                close()
            }
            drawPath(body, spec.inkAt(0))
            drawPath(body, spec.inkAt(1), style = Stroke(width = size.height * 0.07f))
        }

        // Red field, blue lower half, and the green Y with its arms to the fly.
        FlagLayout.Y_SHAPE -> {
            fillAll(spec.inkAt(0))
            hBand(0.52f, 1f, spec.inkAt(1))
            val width = size.height * 0.16f
            drawLine(
                spec.inkAt(2),
                Offset(0f, size.height * 0.5f),
                Offset(size.width * 0.30f, size.height * 0.5f),
                strokeWidth = width
            )
            drawLine(
                spec.inkAt(2),
                Offset(size.width * 0.30f, size.height * 0.5f),
                Offset(size.width, 0f),
                strokeWidth = width
            )
            drawLine(
                spec.inkAt(2),
                Offset(size.width * 0.30f, size.height * 0.5f),
                Offset(size.width, size.height),
                strokeWidth = width
            )
        }

        FlagLayout.RAYS -> {
            fillAll(spec.inkAt(4))
            for (ray in 0 until 4) {
                triangle(
                    0f, 1f,
                    size.width * ray / 4f, 0f,
                    size.width * (ray + 1) / 4f, 0f,
                    spec.inkAt(ray)
                )
            }
        }

        FlagLayout.SERRATED_HOIST -> {
            fillAll(spec.inkAt(1))
            block(0f, 0.38f, 0f, 1f, spec.inkAt(0))
            for (tooth in 0 until 5) {
                val top = tooth / 5f
                val bottom = (tooth + 1) / 5f
                triangle(0.26f, top, 0.38f, (top + bottom) / 2f, 0.26f, bottom, spec.inkAt(1))
            }
        }

        FlagLayout.TRAPEZOID_HOIST -> {
            for (band in 0 until 3) {
                hBand(band / 3f, (band + 1) / 3f, spec.inkAt(band))
            }
            val shape = Path().apply {
                moveTo(0f, 0f)
                lineTo(size.width * 0.30f, size.height * 0.42f)
                lineTo(size.width * 0.30f, size.height * 0.58f)
                lineTo(0f, size.height)
                close()
            }
            drawPath(shape, spec.inkAt(3))
        }

        FlagLayout.HOIST_BAR -> {
            for (band in 0 until 3) {
                hBand(band / 3f, (band + 1) / 3f, spec.inkAt(band + 1))
            }
            block(0f, 0.24f, 0f, 1f, spec.inkAt(0))
        }
    }
}

/** Where the mark's own centre goes, as a fraction of the flag. */
private fun FlagSpot.centerX(): Float = when (this) {
    FlagSpot.CENTER, FlagSpot.TOP -> 0.5f
    FlagSpot.CANTON -> 0.25f
    FlagSpot.HOIST -> 0.16f
    FlagSpot.FLY -> 0.72f
}

private fun FlagSpot.centerY(): Float = when (this) {
    FlagSpot.CENTER, FlagSpot.HOIST, FlagSpot.FLY -> 0.5f
    FlagSpot.CANTON -> 0.25f
    FlagSpot.TOP -> 0.28f
}

private fun DrawScope.drawMark(spec: FlagSpec) {
    if (spec.mark == FlagMark.NONE) return
    val color = spec.markColor()
    val cx = spec.spot.centerX()
    val cy = spec.spot.centerY()
    when (spec.mark) {
        FlagMark.NONE -> Unit
        // A star drawn off-centre has less room before the edge: the corner and
        // hoist spots are a quarter and a sixth of the way in.
        FlagMark.STAR -> star(cx, cy, if (spec.spot == FlagSpot.CENTER) 0.34f else 0.24f, color)
        // Four stars around the spot: the four small crosses of GE, and the
        // Southern Cross of an ensign when the spot is the fly half.
        FlagMark.STARS_FOUR -> {
            val spread = if (spec.spot == FlagSpot.CENTER) 0.22f else 0.10f
            diamond(cx - spread, cy - 0.20f, 0.05f, 0.11f, color)
            diamond(cx + spread, cy - 0.20f, 0.05f, 0.11f, color)
            diamond(cx - spread, cy + 0.20f, 0.05f, 0.11f, color)
            diamond(cx + spread, cy + 0.20f, 0.05f, 0.11f, color)
        }
        FlagMark.STARS_CLUSTER -> {
            star(cx, cy, 0.30f, color)
            diamond(cx + 0.22f, cy - 0.20f, 0.04f, 0.09f, color)
            diamond(cx + 0.26f, cy - 0.02f, 0.04f, 0.09f, color)
            diamond(cx + 0.22f, cy + 0.20f, 0.04f, 0.09f, color)
            diamond(cx + 0.12f, cy + 0.34f, 0.04f, 0.09f, color)
        }
        FlagMark.DISC -> disc(cx, cy, 0.20f, color)
        FlagMark.CRESCENT -> crescent(cx, cy, color)
        FlagMark.CRESCENT_STAR -> {
            crescent(cx - 0.04f, cy, color)
            star(cx + 0.20f, cy, 0.14f, color)
        }
        FlagMark.SHIELD -> shield(cx, cy, color)
        FlagMark.DIAMOND -> diamond(cx, cy, 0.11f, 0.24f, color)
        FlagMark.SUN -> sun(cx, cy, color)
        FlagMark.CROSS -> {
            block(cx - 0.05f, cx + 0.05f, cy - 0.20f, cy + 0.20f, color)
            block(cx - 0.16f, cx + 0.16f, cy - 0.07f, cy + 0.07f, color)
        }
    }
}

/** A five-pointed star, its radius a fraction of the flag's height. */
private fun DrawScope.star(cx: Float, cy: Float, radius: Float, color: Color) {
    val r = size.height * radius
    val inner = r * 0.42f
    val path = Path()
    for (point in 0 until 10) {
        val angle = (-90.0 + point * 36.0) * PI / 180.0
        val reach = if (point % 2 == 0) r else inner
        val x = size.width * cx + (cos(angle) * reach).toFloat()
        val y = size.height * cy + (sin(angle) * reach).toFloat()
        if (point == 0) path.moveTo(x, y) else path.lineTo(x, y)
    }
    path.close()
    drawPath(path, color)
}

/** A thick arc open to the fly, which is what a crescent is at this size. */
private fun DrawScope.crescent(cx: Float, cy: Float, color: Color) {
    val diameter = size.height * 0.46f
    drawArc(
        color = color,
        startAngle = 40f,
        sweepAngle = 280f,
        useCenter = false,
        topLeft = Offset(size.width * cx - diameter / 2f, size.height * cy - diameter / 2f),
        size = Size(diameter, diameter),
        style = Stroke(width = size.height * 0.13f, cap = StrokeCap.Round)
    )
}

/** A small coat of arms: a plate with a tapered foot. */
private fun DrawScope.shield(cx: Float, cy: Float, color: Color) {
    val path = Path().apply {
        moveTo(size.width * (cx - 0.06f), size.height * (cy - 0.20f))
        lineTo(size.width * (cx + 0.06f), size.height * (cy - 0.20f))
        lineTo(size.width * (cx + 0.06f), size.height * (cy + 0.06f))
        lineTo(size.width * cx, size.height * (cy + 0.22f))
        lineTo(size.width * (cx - 0.06f), size.height * (cy + 0.06f))
        close()
    }
    drawPath(path, color)
}

/** A disc with eight short rays: the sun these flags put in an upper corner. */
private fun DrawScope.sun(cx: Float, cy: Float, color: Color) {
    disc(cx, cy, 0.14f, color)
    val centre = Offset(size.width * cx, size.height * cy)
    for (ray in 0 until 8) {
        val angle = ray * PI / 4.0
        val inner = size.height * 0.20f
        val outer = size.height * 0.30f
        drawLine(
            color = color,
            start = Offset(centre.x + (cos(angle) * inner).toFloat(), centre.y + (sin(angle) * inner).toFloat()),
            end = Offset(centre.x + (cos(angle) * outer).toFloat(), centre.y + (sin(angle) * outer).toFloat()),
            strokeWidth = size.height * 0.045f,
            cap = StrokeCap.Round
        )
    }
}

/** A triangle given by its three corners, in fractions of the flag. */
private fun DrawScope.triangle(
    x1: Float, y1: Float,
    x2: Float, y2: Float,
    x3: Float, y3: Float,
    color: Color
) {
    val path = Path().apply {
        moveTo(size.width * x1, size.height * y1)
        lineTo(size.width * x2, size.height * y2)
        lineTo(size.width * x3, size.height * y3)
        close()
    }
    drawPath(path, color)
}

/** The triangle a hoist-side flag hangs off its left edge. */
private fun DrawScope.hoistTriangle(color: Color) {
    triangle(0f, 0f, size.width * 0.52f, 0.5f, 0f, 1f, color)
}

/** A band from the foot of the hoist to the head of the fly. */
private fun DrawScope.diagonalBand(color: Color, thickness: Float) {
    drawLine(
        color = color,
        start = Offset(0f, size.height),
        end = Offset(size.width, 0f),
        strokeWidth = size.height * thickness
    )
}

// --- The 1.4.1 drawings, kept as they were ----------------------------------

/**
 * Paints one hand-drawn flag into the whole canvas. Every case starts by filling
 * the rectangle, so no flag depends on what was drawn before it.
 */
private fun DrawScope.drawFlag(style: FlagStyle) {
    when (style) {
        // Taegeukgi: emerald field, dark bands for the trigrams, and a disc split
        // into the two halves the taegeuk is made of.
        FlagStyle.KR -> {
            fillAll(FLAG_LIGHT)
            hBand(0f, 0.12f, FLAG_DEEP)
            hBand(0.88f, 1f, FLAG_DEEP)
            disc(0.5f, 0.5f, 0.27f, FLAG_DEEP)
            halfDisc(0.5f, 0.5f, 0.27f, FLAG_MID)
        }
        // Stars and stripes: the stripes, then the canton over their left end.
        FlagStyle.US -> {
            for (stripe in 0 until 7) {
                val share = 1f / 7f
                hBand(stripe * share, (stripe + 1) * share, if (stripe % 2 == 0) FLAG_DEEP else FLAG_LIGHT)
            }
            block(0f, 0.42f, 0f, 0.5f, FLAG_MID)
        }
        // Hinomaru: the disc on a light field.
        FlagStyle.JP -> {
            fillAll(FLAG_LIGHT)
            disc(0.5f, 0.5f, 0.30f, FLAG_DEEP)
        }
        FlagStyle.DE -> {
            hBand(0f, 1f / 3f, FLAG_DEEP)
            hBand(1f / 3f, 2f / 3f, FLAG_LIGHT)
            hBand(2f / 3f, 1f, FLAG_MID)
        }
        // Union Jack: the cross, with the lighter core that keeps it from
        // reading as a plus sign on a plain field.
        FlagStyle.GB -> {
            fillAll(FLAG_DEEP)
            block(0.40f, 0.60f, 0f, 1f, FLAG_LIGHT)
            block(0f, 1f, 0.38f, 0.62f, FLAG_LIGHT)
            block(0.46f, 0.54f, 0f, 1f, FLAG_MID)
            block(0f, 1f, 0.46f, 0.54f, FLAG_MID)
        }
        // The square cross of the Swiss flag.
        FlagStyle.CH -> {
            fillAll(FLAG_DEEP)
            block(0.42f, 0.58f, 0.16f, 0.84f, FLAG_LIGHT)
            block(0.20f, 0.80f, 0.40f, 0.60f, FLAG_LIGHT)
        }
        // Red field and blue canton become dark field and sky canton, with the
        // sun as a emerald disc.
        FlagStyle.TW -> {
            fillAll(FLAG_DEEP)
            block(0f, 0.55f, 0f, 0.5f, FLAG_MID)
            disc(0.27f, 0.25f, 0.13f, FLAG_LIGHT)
        }
        // The tricolour and its checkered shield.
        FlagStyle.HR -> {
            fillAll(FLAG_LIGHT)
            hBand(0f, 0.30f, FLAG_DEEP)
            block(0.37f, 0.63f, 0.36f, 0.88f, FLAG_DEEP)
            block(0.39f, 0.50f, 0.40f, 0.62f, FLAG_MID)
            block(0.50f, 0.61f, 0.40f, 0.62f, FLAG_LIGHT)
            block(0.39f, 0.50f, 0.62f, 0.84f, FLAG_LIGHT)
            block(0.50f, 0.61f, 0.62f, 0.84f, FLAG_MID)
        }
        // The Nordic cross, with a lighter fimbriation on either side of it.
        FlagStyle.NO -> {
            fillAll(FLAG_DEEP)
            block(0.26f, 0.50f, 0f, 1f, FLAG_MID)
            block(0f, 1f, 0.38f, 0.62f, FLAG_MID)
            block(0.30f, 0.46f, 0f, 1f, FLAG_LIGHT)
            block(0f, 1f, 0.42f, 0.58f, FLAG_LIGHT)
        }
        FlagStyle.FR -> {
            vBand(0f, 1f / 3f, FLAG_DEEP)
            vBand(1f / 3f, 2f / 3f, FLAG_LIGHT)
            vBand(2f / 3f, 1f, FLAG_MID)
        }
        FlagStyle.NL -> {
            hBand(0f, 1f / 3f, FLAG_MID)
            hBand(1f / 3f, 2f / 3f, FLAG_LIGHT)
            hBand(2f / 3f, 1f, FLAG_DEEP)
        }
        // The pale between two dark bands, and the leaf as a diamond.
        FlagStyle.CA -> {
            fillAll(FLAG_DEEP)
            vBand(0.28f, 0.72f, FLAG_LIGHT)
            diamond(0.5f, 0.5f, 0.10f, 0.26f, FLAG_DEEP)
        }
        // The red band and the crescent, cut out of it by overpainting.
        FlagStyle.SG -> {
            fillAll(FLAG_LIGHT)
            hBand(0f, 0.5f, FLAG_MID)
            disc(0.24f, 0.25f, 0.13f, FLAG_DEEP)
            disc(0.29f, 0.25f, 0.10f, FLAG_MID)
        }
        // The union canton and the Southern Cross.
        FlagStyle.AU -> {
            fillAll(FLAG_DEEP)
            block(0f, 0.45f, 0f, 0.5f, FLAG_MID)
            disc(0.22f, 0.25f, 0.09f, FLAG_LIGHT)
            diamond(0.72f, 0.34f, 0.05f, 0.12f, FLAG_LIGHT)
            diamond(0.62f, 0.68f, 0.05f, 0.12f, FLAG_LIGHT)
            diamond(0.86f, 0.66f, 0.04f, 0.10f, FLAG_LIGHT)
        }
        FlagStyle.FI -> {
            fillAll(FLAG_LIGHT)
            block(0.30f, 0.46f, 0f, 1f, FLAG_DEEP)
            block(0f, 1f, 0.42f, 0.58f, FLAG_DEEP)
        }
        FlagStyle.SE -> {
            fillAll(FLAG_DEEP)
            block(0.30f, 0.46f, 0f, 1f, FLAG_LIGHT)
            block(0f, 1f, 0.42f, 0.58f, FLAG_LIGHT)
        }
        FlagStyle.CN -> {
            fillAll(FLAG_DEEP)
            diamond(0.24f, 0.28f, 0.10f, 0.20f, FLAG_LIGHT)
            diamond(0.44f, 0.16f, 0.04f, 0.08f, FLAG_MID)
        }
        FlagStyle.RU -> {
            hBand(0f, 1f / 3f, FLAG_LIGHT)
            hBand(1f / 3f, 2f / 3f, FLAG_DEEP)
            hBand(2f / 3f, 1f, FLAG_MID)
        }
        // The saffron band, the pale, and the wheel.
        FlagStyle.IN -> {
            fillAll(FLAG_MID)
            hBand(0f, 1f / 3f, FLAG_MID)
            hBand(1f / 3f, 2f / 3f, FLAG_LIGHT)
            disc(0.5f, 0.5f, 0.09f, FLAG_DEEP)
        }
        FlagStyle.BR -> {
            fillAll(FLAG_DEEP)
            diamond(0.5f, 0.5f, 0.44f, 0.46f, FLAG_LIGHT)
            disc(0.5f, 0.5f, 0.16f, FLAG_MID)
        }
        FlagStyle.PL -> {
            hBand(0f, 0.5f, FLAG_LIGHT)
            hBand(0.5f, 1f, FLAG_DEEP)
        }
        FlagStyle.IT -> {
            vBand(0f, 1f / 3f, FLAG_LIGHT)
            vBand(1f / 3f, 2f / 3f, FLAG_DEEP)
            vBand(2f / 3f, 1f, FLAG_MID)
        }
        // The two bands and the small coat of arms on the hoist.
        FlagStyle.ES -> {
            fillAll(FLAG_LIGHT)
            hBand(0f, 0.25f, FLAG_DEEP)
            hBand(0.75f, 1f, FLAG_DEEP)
            block(0.11f, 0.21f, 0.38f, 0.62f, FLAG_DEEP)
        }
        FlagStyle.VN -> {
            fillAll(FLAG_DEEP)
            diamond(0.5f, 0.5f, 0.28f, 0.34f, FLAG_LIGHT)
        }
        FlagStyle.UNKNOWN -> fillAll(FLAG_DEEP)
    }
}

private fun DrawScope.fillAll(color: Color) = drawRect(color, size = size)

private fun DrawScope.hBand(from: Float, to: Float, color: Color) {
    drawRect(
        color = color,
        topLeft = Offset(0f, size.height * from),
        size = Size(size.width, size.height * (to - from))
    )
}

private fun DrawScope.vBand(from: Float, to: Float, color: Color) {
    drawRect(
        color = color,
        topLeft = Offset(size.width * from, 0f),
        size = Size(size.width * (to - from), size.height)
    )
}

/** A rectangle given in fractions of the flag, which is what a canton is. */
private fun DrawScope.block(left: Float, right: Float, top: Float, bottom: Float, color: Color) {
    drawRect(
        color = color,
        topLeft = Offset(size.width * left, size.height * top),
        size = Size(size.width * (right - left), size.height * (bottom - top))
    )
}

/** A disc whose radius is a fraction of the flag's height. */
private fun DrawScope.disc(cx: Float, cy: Float, radius: Float, color: Color) {
    drawCircle(
        color = color,
        radius = size.height * radius,
        center = Offset(size.width * cx, size.height * cy)
    )
}

/** The lower half of such a disc, which is how a taegeuk reads at this size. */
private fun DrawScope.halfDisc(cx: Float, cy: Float, radius: Float, color: Color) {
    drawArc(
        color = color,
        startAngle = 0f,
        sweepAngle = 180f,
        useCenter = true,
        topLeft = Offset(size.width * cx - size.height * radius, size.height * cy - size.height * radius),
        size = Size(size.height * radius * 2f, size.height * radius * 2f)
    )
}

/** A four-pointed star, used where a flag has a star too small to draw round. */
private fun DrawScope.diamond(cx: Float, cy: Float, rx: Float, ry: Float, color: Color) {
    val centerX = size.width * cx
    val centerY = size.height * cy
    val path = Path().apply {
        moveTo(centerX, centerY - size.height * ry)
        lineTo(centerX + size.width * rx, centerY)
        lineTo(centerX, centerY + size.height * ry)
        lineTo(centerX - size.width * rx, centerY)
        close()
    }
    drawPath(path, color)
}
