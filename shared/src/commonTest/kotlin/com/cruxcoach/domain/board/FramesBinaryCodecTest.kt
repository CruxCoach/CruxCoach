package com.cruxcoach.domain.board

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class FramesBinaryCodecTest {

    private fun roundtrip(text: String) {
        val encoded = FramesBinaryCodec.encode(text)
        val decoded = FramesBinaryCodec.decode(encoded)
        assertEquals(text, decoded, "Roundtrip failed for: $text")
    }

    @Test
    fun emptyString() {
        roundtrip("")
        assertEquals(0, FramesBinaryCodec.encode("").size)
    }

    @Test
    fun singleHold() {
        roundtrip("p1234r14")
    }

    @Test
    fun boulderTenHolds() {
        roundtrip("p1091r15p1096r15p1163r12p1200r14p1205r14p1280r13p1350r12p1400r15p1450r14p1500r12")
    }

    @Test
    fun routeMultiFrameWithRemovals() {
        roundtrip("p100r42p200r45,x100p300r43,x200p400r44")
    }

    @Test
    fun routeTwoFrames() {
        roundtrip("p500r42p600r43,p700r44p800r45")
    }

    @Test
    fun maxPlacementId() {
        roundtrip("p65535r12p15999r15")
    }

    @Test
    fun singleFrameIdWhoseLowByteMatchesMultiFrameMagic() {
        roundtrip("p255r12p511r14")
    }

    @Test
    fun quantumPlacementIdsUseLosslessTextFallback() {
        val text = "p19100001r12p19100002r14"

        val encoded = FramesBinaryCodec.encode(text)

        assertTrue(encoded.contentEquals(text.encodeToByteArray()))
        assertEquals(text, FramesBinaryCodec.decode(encoded))
    }

    @Test
    fun sqliteTextBlobTrailingNulIsRemovedAtDecodeBoundary() {
        val text = "p1006017r12p1006023r12p1001012r13p1006142r14"
        val sqliteTextBlob = text.encodeToByteArray() + byteArrayOf(0)

        assertEquals(text, FramesBinaryCodec.decode(sqliteTextBlob))
        assertEquals(4, BoardClimbParser.parseSingleFrameStrict(
            FramesBinaryCodec.decode(sqliteTextBlob),
        )?.size)
    }

    @Test
    fun quantumMultiFrameWithRemovalsUsesLosslessTextFallback() {
        val text = "p19100001r42p19100002r45,x19100001p19100003r43"

        val encoded = FramesBinaryCodec.encode(text)

        assertTrue(encoded.contentEquals(text.encodeToByteArray()))
        assertEquals(text, FramesBinaryCodec.decode(encoded))
    }

    @Test
    fun placementIdZero() {
        roundtrip("p0r12")
    }

    @Test
    fun allBoulderRoleIds() {
        roundtrip("p100r12p200r13p300r14p400r15")
    }

    @Test
    fun allRouteRoleIds() {
        roundtrip("p100r42p200r43p300r44p400r45")
    }

    @Test
    fun largeClimb80Holds() {
        val holds = (1..80).joinToString("") { "p${1000 + it}r${12 + (it % 4)}" }
        roundtrip(holds)
    }

    @Test
    fun multiFrameFiveFrames() {
        val frames = (0..4).joinToString(",") { i ->
            val base = 100 + i * 100
            if (i == 0) "p${base}r42p${base + 50}r43"
            else "x${base - 100}p${base}r42p${base + 50}r43"
        }
        roundtrip(frames)
    }

    @Test
    fun singleFrameCompactSize() {
        // 5 holds × 3 bytes = 15 bytes (vs ~40 chars TEXT)
        val text = "p1091r15p1096r15p1163r12p1200r14p1205r14"
        val encoded = FramesBinaryCodec.encode(text)
        assertEquals(15, encoded.size)
    }

    @Test
    fun multiFrameHasHeader() {
        val text = "p100r42p200r45,x100p300r43"
        val encoded = FramesBinaryCodec.encode(text)
        // Header: 1 (magic) + 1 (count) + 2*2 (frame lengths) = 6
        // Frame 1: 2 holds = 6 bytes, Frame 2: 2 entries = 6 bytes
        assertEquals(18, encoded.size)
        assertEquals(0xFF.toByte(), encoded[0]) // magic byte
        assertEquals(2.toByte(), encoded[1]) // frame count
    }

    // Rows as the Kilter catalogue has them: a quote in front of later frames, never a closing one.
    private val quotedRoute =
        "p1090r15p1141r12p1143r13p1195r13p1461r15,\"p1133r13p1141r13p1147r13p1163r13p1455r15p1458r15p1459r15,\"x1090x1141x1143p1183r13p1456r15"
    private val quotedPauses =
        "p1110r15p1145r15p1165r15p1198r12p1200r12p1235r13p1286r13p1287r13p1302r13p1387r14,\",\",\",\""

    @Test
    fun strayQuotesOfARouteAreRemoved() {
        val text = FramesBinaryCodec.decode(quotedRoute.encodeToByteArray())

        assertEquals(quotedRoute.replace("\"", ""), text)
        val frames = BoardClimbParser.parseMultiFrames(text)
        assertEquals(3, frames.size)
        assertEquals(listOf(1090, 1141, 1143, 1195, 1461), frames[0].map { it.placementId })
        assertEquals(listOf(15, 12, 13, 13, 15), frames[0].map { it.roleId })
        // The second frame changes the role of 1141 and adds six holds, the third takes three away.
        assertEquals(11, frames[1].size)
        assertEquals(13, frames[1].single { it.placementId == 1141 }.roleId)
        assertEquals(10, frames[2].size)
        assertTrue(frames[2].none { it.placementId in listOf(1090, 1141, 1143) })
    }

    @Test
    fun strayQuotesAreRemovedBeforeTheNulOfASqliteText() {
        assertEquals(
            quotedPauses.replace("\"", ""),
            FramesBinaryCodec.decode(quotedPauses.encodeToByteArray() + byteArrayOf(0)),
        )
    }

    @Test
    fun quotedRouteWithAnEmptyFrameKeepsItsOtherFrames() {
        val text = FramesBinaryCodec.decode(
            "p1156r12p1157r12,\",\"x1156p1207r13,p1220r13,\"p1254r13".encodeToByteArray(),
        )

        assertEquals("p1156r12p1157r12,,x1156p1207r13,p1220r13,p1254r13", text)
        assertEquals(listOf(2, 2, 3, 4), BoardClimbParser.parseMultiFrames(text).map { it.size })
    }

    @Test
    fun aRouteWrittenWithQuotesIsReadWithoutThem() {
        assertEquals(quotedRoute.replace("\"", ""), FramesBinaryCodec.decode(FramesBinaryCodec.encode(quotedRoute)))
    }

    @Test
    fun binaryBlobWithTheByteOfAQuoteStaysBinary() {
        // 0x22 as low byte, high byte and role
        roundtrip("p34r12p290r13p1058r14")
        roundtrip("p8704r12p8738r34p1091r34")
        roundtrip("p34r34,x34p290r34")
        // Every byte is one that text may have, a comma's in front of a quote's among them,
        // but the whole is not the shape of a route.
        roundtrip("p12334r44p8754r48")
        roundtrip("p8748r44p8748r44")
        roundtrip("p12400r44p8754r114p12337r48")
    }

    @Test
    fun aQuoteAnywhereElseIsNotText() {
        for (text in listOf("\"p1r12p2r13,p3r14", "p1r12\",p3r14", "p1r12p\"2r13", "p1r12,\"\"p3r14", "p1r12\"")) {
            assertTrue(FramesBinaryCodec.decode(text.encodeToByteArray()) != text.replace("\"", ""), text)
        }
    }
}
