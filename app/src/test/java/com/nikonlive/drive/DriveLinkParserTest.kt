package com.nikonlive.drive

import com.nikonlive.drive.drive.DriveLinkParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DriveLinkParserTest {

    @Test
    fun extractsFolderIdFromStandardDriveUrl() {
        val url = "https://drive.google.com/drive/folders/1AbCdEfGhIjKlMnOpQrStUvWxYz?usp=sharing"
        assertEquals("1AbCdEfGhIjKlMnOpQrStUvWxYz", DriveLinkParser.extractFolderId(url))
    }

    @Test
    fun extractsFolderIdFromMultiAccountDriveUrl() {
        val url = "https://drive.google.com/drive/u/0/folders/1XyZ_9876543210-abcDE"
        assertEquals("1XyZ_9876543210-abcDE", DriveLinkParser.extractFolderId(url))
    }

    @Test
    fun acceptsRawFolderIdAndBuildsShareableUrl() {
        val rawId = "1AbCdEfGhIjKlMnOpQrStUvWxYz"
        assertEquals(
            "https://drive.google.com/drive/folders/$rawId?usp=sharing",
            DriveLinkParser.toShareableFolderUrl(rawId)
        )
        assertNull(DriveLinkParser.extractFolderId("invalid"))
    }
}
