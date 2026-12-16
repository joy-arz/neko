package dev.localreels.app

import dev.localreels.source.Site
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class WebDownloadFolderTest {
    @Test fun sourceNamesAreSingleSafePathComponents() {
        assertEquals("EroMe", sourceDownloadFolder(Site.EROME))
        assertEquals("RedGIFs", sourceDownloadFolder(Site.REDGIFS))
        for (site in Site.entries) {
            val folder = sourceDownloadFolder(site)
            assertFalse(folder.isBlank() || folder in setOf(".", "..") || '/' in folder || '\\' in folder)
        }
    }
}
