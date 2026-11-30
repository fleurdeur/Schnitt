package app.absentmotion.export

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class ExportBitrateTest {
    private val base = ExportSettings(shortSide = 1080, fps = 30)

    @Test fun explicitBitrateReachesOneThousandMegabits() {
        val s = base.copy(rateMode = RateMode.Bitrate, bitrateMbps = 1000)
        assertEquals(1_000_000_000, videoBitrate(3840, 2160, s))
        assertEquals(1_000_000_000, videoBitrate(1920, 1080, s))
    }

    @Test fun bitsPerPixelControlsExactRate() {
        val s = base.copy(rateMode = RateMode.Pixels, bitsPerPixel = 0.25f)
        assertEquals(15_552_000, videoBitrate(1920, 1080, s))
        assertEquals(0.25, videoBitsPerPixel(1920, 1080, s), 1e-9)
    }

    @Test fun qualityModeAllowsHighBitDepthExports() {
        val s = base.copy(quality = 1f)
        assertEquals(995_328_000, videoBitrate(1920, 1080, s))
        assertEquals(16.0, videoBitsPerPixel(1920, 1080, s), 1e-9)
    }

    @Test fun rateControlsSurvivePreferences() {
        val s = base.copy(rateMode = RateMode.Pixels, bitsPerPixel = 0.42f, bitrateMbps = 175)
        val restored = settingsFromJson(JSONObject(settingsToJson(s).toString()), base)
        assertEquals(RateMode.Pixels, restored.rateMode)
        assertEquals(0.42f, restored.bitsPerPixel, 1e-6f)
        assertEquals(175, restored.bitrateMbps)
    }
}