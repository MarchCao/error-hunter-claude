package top.haice.errorhunter.claude

import org.junit.Assert.*
import org.junit.Test
import top.haice.errorhunter.claude.data.PageRegionSuggestions

class PageRegionSuggestionsTest {
    @Test fun sparseMarksProposeSeparateContextBands() {
        val rows=IntArray(1000)
        for(y in 200..209)rows[y]=12
        for(y in 700..710)rows[y]=15
        val proposals=PageRegionSuggestions.fromRedRows(rows,800,90)
        assertEquals(2,proposals.size)
        assertTrue(proposals.all{it.rotation==90})
        assertTrue(proposals[0].top<.2f && proposals[0].bottom<.8f)
        assertTrue(proposals[1].top<.7f && proposals[1].bottom<.3f)
        assertTrue(1-proposals[0].bottom<proposals[1].top)
    }
    @Test fun denseOrUnreliableInputsFallBackToManual() {
        assertTrue(PageRegionSuggestions.fromRedRows(IntArray(1000){500},800,0).isEmpty())
        assertTrue(PageRegionSuggestions.fromRedRows(IntArray(1000),800,0).isEmpty())
        assertTrue(PageRegionSuggestions.fromRedRows(IntArray(20){10},800,0).isEmpty())
        assertTrue(PageRegionSuggestions.fromRedRows(IntArray(1000){-1},800,0).isEmpty())
        assertTrue(PageRegionSuggestions.isRed(0xffbc3030.toInt()))
        assertFalse(PageRegionSuggestions.isRed(0xffeeeeee.toInt()))
        assertFalse(PageRegionSuggestions.isRed(0xff303030.toInt()))
        assertFalse(PageRegionSuggestions.isRed(0xff3333bb.toInt()))
    }
}
