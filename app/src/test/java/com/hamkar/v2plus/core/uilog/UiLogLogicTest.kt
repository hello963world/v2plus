package com.hamkar.v2plus.core.uilog

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UiLogLogicTest {

    // ---------- BoundedRing ----------

    @Test
    fun ringEvictsOldestAndStaysBounded() {
        val ring = BoundedRing<Int>(3)
        repeat(5) { ring.push(it) }
        assertEquals(listOf(2, 3, 4), ring.snapshot())
        assertEquals(3, ring.size())
    }

    // ---------- FrameStats ----------

    @Test
    fun frameStatsCountsAgainstThe60FpsBudget() {
        val stats = FrameStats("Home")
        var t = 1_000L
        repeat(60) { stats.add(16, t); t += 16 }      // clean 60 fps
        stats.add(60, t); t += 60                      // long frame
        stats.add(120, t); t += 120                    // long frame
        val severe = stats.add(400, t)                 // freeze
        assertTrue(severe)
        assertEquals(63, stats.frames)
        assertEquals(3, stats.droppedFrames)
        assertEquals(3, stats.longFrames50)
        assertEquals(2, stats.longFrames100)
        assertEquals(1, stats.severeFrames)
        assertEquals(400, stats.worstMs)
        assertEquals(1, stats.severeEvents().size)
    }

    @Test
    fun frameStatsFpsAndPercentiles() {
        val stats = FrameStats("Locations")
        var t = 0L
        // 100 frames of exactly 10 ms, one per 10 ms of wall time
        // (first-to-last span is 99 intervals = 990 ms).
        repeat(100) { stats.add(10, t); t += 10 }
        assertEquals(101.0, stats.fps(), 0.1)
        assertEquals(10, stats.percentile(50))
        assertEquals(10, stats.percentile(99))
        val line = stats.summaryLine()
        assertTrue(line.contains("screen=Locations"))
        assertTrue(line.contains("fps=101.0"))
        assertTrue(line.contains("p90=10ms"))
    }

    @Test
    fun frameStatsIgnoresNegativeFrames() {
        val stats = FrameStats("Home")
        assertFalse(stats.add(-5, 0))
        assertEquals(0, stats.frames)
    }

    // ---------- AnomalyDedup ----------

    @Test
    fun dedupLogsOncePerShowAndResets() {
        val dedup = AnomalyDedup()
        assertTrue(dedup.shouldLog("a"))
        assertFalse(dedup.shouldLog("a"))
        assertTrue(dedup.shouldLog("b"))
        dedup.reset()
        assertTrue(dedup.shouldLog("a"))
    }

    // ---------- CrashRecord ----------

    @Test
    fun crashRecordRoundTrips() {
        val record = CrashRecord(
            timeMs = 1765000000123L,
            thread = "main",
            screen = "MainActivity/home",
            exception = "java.lang.IllegalStateException: boom",
            stack = "java.lang.IllegalStateException: boom\n" +
                "\tat com.example.Foo.bar(Foo.kt:12)\n" +
                "path with \\backslash and \\n literal",
            actions = listOf("tap view=Button id=fab", "panel show locations"),
        )
        val parsed = CrashRecord.parse(record.serialize())
        assertEquals(record, parsed)
    }

    @Test
    fun crashRecordLastInFindsTheLastBlock() {
        val first = CrashRecord(1L, "t1", "A", "E1", "s1", listOf("a1"))
        val second = CrashRecord(2L, "t2", "B", "E2", "s2", listOf("a2"))
        val text = "noise\n" + first.serialize() + "\nmore\n" + second.serialize()
        val found = CrashRecord.lastIn(text)
        assertEquals("E2", found?.exception)
        assertEquals(listOf("a2"), found?.actions)
    }

    // ---------- capForClipboard ----------

    @Test
    fun clipboardCapLeavesSmallPayloadsAlone() {
        val small = "x".repeat(1000)
        assertEquals(small, capForClipboard(small, 128 * 1024))
    }

    @Test
    fun clipboardCapBoundsHugePayloadsWithMarker() {
        val huge = "H".repeat(50_000) + "M".repeat(300_000) + "T".repeat(50_000)
        val capped = capForClipboard(huge, 128 * 1024)
        assertTrue(capped.length <= 128 * 1024)
        assertTrue(capped.contains("TRUNCATED FOR CLIPBOARD"))
        assertTrue(capped.startsWith("H"))
        assertTrue(capped.endsWith("T"))
    }

    // ---------- LayoutAuditor ----------

    private fun node(
        path: String = "root/0",
        cls: String = "TextView",
        id: String = "",
        text: String = "",
        visible: Boolean = true,
        left: Int = 0, top: Int = 0, w: Int = 100, h: Int = 40,
        pw: Int = 400, ph: Int = 800,
        parentCls: String = "LinearLayout",
        elev: Float = 0f,
        card: Boolean = false,
        cardDepth: Int = -1,
        header: Boolean = false,
    ) = ViewNodeSnapshot(
        path, cls, id, text, visible, left, top, w, h, pw, ph,
        parentCls, elev, card, cardDepth, header,
    )

    private fun kinds(nodes: List<ViewNodeSnapshot>, maxElev: Float = 24f): List<String> =
        LayoutAuditor.audit("Home", nodes, maxElev).map { it.kind }

    @Test
    fun auditorFlagsDuplicateHeaders() {
        val nodes = listOf(
            node(path = "root/0", id = "main_toolbar", header = true, text = "V2PLUS"),
            node(path = "root/1", id = "home_header", header = true, text = "V2PLUS", top = 60),
        )
        val found = kinds(nodes)
        assertTrue(found.contains("duplicate_header"))
        assertTrue(found.contains("duplicate_title_text"))
    }

    @Test
    fun auditorIgnoresToolbarPlusSearchOnlyHeaderBlock() {
        // The Per-App Tunneling screen exactly as shipped (and as
        // flagged on the owner's phone): a real toolbar carrying
        // the only title, plus the header_view block whose entire
        // content is the "Search apps" input. The block is a
        // sub-header, not a second title bar — no duplicate_header.
        // The search field even holds typed text here, to prove
        // input content never counts as a title.
        val nodes = listOf(
            node(
                path = "root/0/0", cls = "MaterialToolbar",
                id = "bypass_toolbar_light", header = true, text = "",
            ),
            node(
                path = "root/1", cls = "LinearLayout",
                id = "header_view", header = true, text = "", top = 60, h = 80,
            ),
            node(
                path = "root/1/0", cls = "TextInputLayout",
                id = "", text = "", top = 72, h = 56,
            ),
            node(
                path = "root/1/0/0", cls = "TextInputEditText",
                id = "bypass_search", text = "telegram", top = 72, h = 56,
            ),
        )
        val found = kinds(nodes)
        assertFalse(found.contains("duplicate_header"))
        assertFalse(found.contains("duplicate_title_text"))
    }

    @Test
    fun auditorFlagsToolbarPlusTitledHeaderBlock() {
        // The true double: a toolbar AND a header block that
        // renders its own title. The block and its title TextView
        // are one unit, so the count is exactly two headers.
        val nodes = listOf(
            node(
                path = "root/0", cls = "MaterialToolbar",
                id = "main_toolbar", header = true, text = "",
            ),
            node(
                path = "root/1", cls = "LinearLayout",
                id = "home_header", header = true, text = "", top = 60, h = 80,
            ),
            node(
                path = "root/1/0", cls = "TextView",
                id = "home_title", header = true, text = "V2PLUS", top = 72,
            ),
        )
        val anomalies = LayoutAuditor.audit("Home", nodes, 24f)
        val dup = anomalies.filter { it.kind == "duplicate_header" }
        assertEquals(1, dup.size)
        assertTrue(dup[0].detail.contains("count=2"))
        assertTrue(dup[0].detail.contains("main_toolbar"))
        assertTrue(dup[0].detail.contains("home_header"))
    }

    @Test
    fun auditorPassesSingleTitledHeaderBlock() {
        // One header block with a title and no toolbar: a block
        // and its own title are one header, never a duplicate.
        val nodes = listOf(
            node(
                path = "root/0", cls = "LinearLayout",
                id = "home_header", header = true, text = "", h = 80,
            ),
            node(
                path = "root/0/0", cls = "TextView",
                id = "home_title", header = true, text = "V2PLUS", top = 12,
            ),
        )
        assertFalse(kinds(nodes).contains("duplicate_header"))
    }

    @Test
    fun auditorFlagsExcessElevationAndNestedCardShadows() {
        val nodes = listOf(
            node(path = "root/0", id = "weird", elev = 40f),
            node(
                path = "root/1/0", cls = "CardView", id = "inner_card",
                elev = 4f, card = true, cardDepth = 1,
            ),
        )
        val found = kinds(nodes)
        assertTrue(found.contains("excess_elevation"))
        assertTrue(found.contains("nested_card_shadow"))
    }

    @Test
    fun auditorFlagsOverlapClipAndZeroSize() {
        val nodes = listOf(
            node(path = "root/0", id = "a", left = 0, top = 0, w = 200, h = 100),
            node(path = "root/1", id = "b", left = 100, top = 50, w = 200, h = 100),
            node(path = "root/2", id = "wide", left = 0, top = 300, w = 500, h = 40),
            node(path = "root/3", id = "ghost", left = 0, top = 400, w = 0, h = 0),
        )
        val found = kinds(nodes)
        assertTrue(found.contains("sibling_overlap"))
        assertTrue(found.contains("out_of_parent_bounds"))
        assertTrue(found.contains("visible_zero_size"))
    }

    @Test
    fun auditorExemptsDesignedMapPinChipOverlap() {
        // Home map card (design D6): the centred pin and the
        // bottom-start server label chip are stacked in one
        // FrameLayout by design; a long server name makes the chip
        // cover most of the decorative pin (device: 45-63%).
        val nodes = listOf(
            node(path = "root/0/1", id = "home_map_pin", cls = "ImageView",
                left = 455, top = 126, w = 79, h = 79, pw = 990, ph = 332),
            node(path = "root/0/2", id = "home_map_chip",
                left = 34, top = 150, w = 650, h = 84, pw = 990, ph = 332),
        )
        assertEquals(emptyList<String>(), kinds(nodes))
    }

    @Test
    fun auditorStillFlagsGenericSiblingOverlap() {
        // Same geometry as the map pin/chip pair, unrelated ids:
        // the exemption is id-scoped, not a blanket overlap pass.
        val nodes = listOf(
            node(path = "root/0/1", id = "photo", cls = "ImageView",
                left = 455, top = 126, w = 79, h = 79),
            node(path = "root/0/2", id = "caption",
                left = 34, top = 150, w = 650, h = 84),
        )
        assertTrue(kinds(nodes).contains("sibling_overlap"))
    }

    @Test
    fun auditorExemptsEmptyActionMenuViewZeroSize() {
        // Appcompat toolbar menu container: 0 wide while VISIBLE is
        // its normal state when the menu has no action items.
        val nodes = listOf(
            node(path = "root/0/0", cls = "ActionMenuView", w = 0, h = 158),
        )
        assertEquals(emptyList<String>(), kinds(nodes))
    }

    @Test
    fun auditorStillFlagsRealButtonZeroSize() {
        val nodes = listOf(
            node(path = "root/0/3", cls = "MaterialButton", id = "log_clear",
                w = 0, h = 135),
        )
        assertTrue(kinds(nodes).contains("visible_zero_size"))
    }

    @Test
    fun auditorPassesACleanTree() {
        val nodes = listOf(
            node(path = "root/0", id = "main_toolbar", header = true, text = "V2PLUS"),
            node(path = "root/1", id = "card", cls = "CardView", card = true, elev = 2f, top = 60, h = 120),
            node(path = "root/2", id = "label", text = "Servers", top = 200),
            node(path = "root/3", id = "hero_background", cls = "ImageView", left = 0, top = 0, w = 400, h = 800),
        )
        assertEquals(emptyList<String>(), kinds(nodes))
    }

    @Test
    fun auditorSkipsScrollChildrenAndSpacers() {
        val nodes = listOf(
            node(
                path = "root/0/0", id = "row", top = 5000, h = 100,
                parentCls = "RecyclerView", ph = 800,
            ),
            node(path = "root/1", id = "spacer_gap", cls = "Space", w = 0, h = 16),
        )
        assertEquals(emptyList<String>(), kinds(nodes))
    }
}
