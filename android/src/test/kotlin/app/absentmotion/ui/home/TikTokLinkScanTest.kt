package app.absentmotion.ui.home

import org.junit.Assert.assertEquals
import org.junit.Test

class TikTokLinkScanTest {
    @Test fun findsAndDeduplicatesLinksInOrder() {
        val text = "preset drive.google.com/file/d/abc/view and https://drive.google.com/file/d/abc/view again, " +
            "alight https://alightcreative.com/project/xyz. also https://example.com/page."
        val links = scanLinks("see https://drive.google.com/file/d/abc/view plus $text")
        assertEquals(
            listOf(
                "https://drive.google.com/file/d/abc/view",
                "https://alightcreative.com/project/xyz",
                "https://example.com/page",
            ),
            links,
        )
    }

    @Test fun classifiesDriveAndAlight() {
        val links = listOf(
            "https://drive.google.com/file/d/abc/view",
            "https://drive.usercontent.google.com/download?id=x",
            "https://app.alightcreative.com/project/123",
            "https://example.com/other",
        )
        assertEquals(links.take(2), driveLinksOf(links))
        assertEquals(listOf(links[2]), alightLinksOf(links))
    }

    @Test fun mergedSourcesStayDeduplicated() {
        val desc = scanLinks("files https://drive.google.com/file/d/one/view")
        val comments = scanLinks("mirror https://drive.google.com/file/d/one/view and https://drive.google.com/file/d/two/view")
        assertEquals(
            listOf("https://drive.google.com/file/d/one/view", "https://drive.google.com/file/d/two/view"),
            (desc + comments).distinct(),
        )
    }
}
