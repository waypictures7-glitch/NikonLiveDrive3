package com.nikonlive.drive.drive

/**
 * Parses Google Drive folder URLs or raw folder IDs and generates clean shareable URLs
 * suitable for QR codes.
 */
object DriveLinkParser {

    private val folderUrlRegex = Regex("drive\\.google\\.com/(?:drive/(?:u/\\d+/)?folders|open\\?id=)([A-Za-z0-9_-]{10,})")
    private val foldersSegmentRegex = Regex("/folders/([A-Za-z0-9_-]{10,})")
    private val rawIdRegex = Regex("^[A-Za-z0-9_-]{15,}$")

    fun extractFolderId(input: String?): String? {
        if (input.isNullOrBlank()) return null
        val trimmed = input.trim()

        foldersSegmentRegex.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        folderUrlRegex.find(trimmed)?.groupValues?.getOrNull(1)?.let { return it }
        if (rawIdRegex.matches(trimmed)) return trimmed
        return null
    }

    fun toShareableFolderUrl(folderIdOrUrl: String?): String? {
        val id = extractFolderId(folderIdOrUrl) ?: return null
        return "https://drive.google.com/drive/folders/$id?usp=sharing"
    }
}
