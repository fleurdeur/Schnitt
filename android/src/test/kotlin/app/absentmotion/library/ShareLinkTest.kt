package app.absentmotion.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.URI

class ShareLinkTest {
    @Test fun findsAlightLinkInsideCaption() {
        val text = "my preset https://www.tiktok.com/@maker/video/123?is_from_webapp=1 https://alight.link/AbC123"
        assertEquals("https://alight.link/AbC123", sharedProjectLink(text).toString())
    }

    @Test fun turnsDriveFilePagesIntoDirectDownload() {
        val link = URI("https://drive.google.com/file/d/1AbCdEfGhIjKlMnOp/view?usp=sharing")
        assertEquals("https://drive.google.com/uc?export=download&id=1AbCdEfGhIjKlMnOp", directDownloadLink(link).toString())
    }

    @Test fun turnsDriveOpenPagesIntoDirectDownload() {
        val link = URI("https://drive.google.com/open?id=1AbCdEfGhIjKlMnOp")
        assertEquals("https://drive.google.com/uc?export=download&id=1AbCdEfGhIjKlMnOp", directDownloadLink(link).toString())
    }

    @Test fun guessesDropboxDownload() {
        val link = URI("https://www.dropbox.com/s/abc/project.xml?dl=0")
        assertEquals("https://www.dropbox.com/s/abc/project.xml?dl=1", directDownloadLink(link).toString())
    }

    @Test fun ignoresSocialPagesWithoutProject() {
        assertNull(sharedProjectLink("https://www.tiktok.com/@maker/video/123"))
    }
}