package app.absentmotion.editor

import org.junit.Assert.assertEquals
import org.junit.Test

class PreviewSizeTest {
    @Test fun fullPreviewKeepsDisplayResolutionAbove1080p() {
        assertEquals(3840 to 2160, cacheFrameSize(3840, 2160, 1f, 1))
    }

    @Test fun halfQualityUsesHalfTheDisplaySize() {
        assertEquals(1920 to 1080, cacheFrameSize(3840, 2160, 1f, 2))
    }
}