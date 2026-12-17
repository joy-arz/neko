package dev.localreels.app

import dev.localreels.source.Listing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WebDownloadQueueTest {
    @Test fun preservesOrderAndDistinctClipsFromTheSameAlbum() {
        val first = clip(1)
        val second = clip(2)
        val third = clip(3)

        assertEquals(listOf(second, first, third),
            webDownloadQueue(listOf(second, first, second.copy(title = "Duplicate"), third)))
    }

    @Test fun leavesAnOverflowEntrySoTheModelCanRejectOversizedBatches() {
        val entries = (1..MAX_WEB_DOWNLOAD_BATCH + 30).map(::clip)
        val queue = webDownloadQueue(entries + entries)

        assertEquals(MAX_WEB_DOWNLOAD_BATCH + 1, queue.size)
        assertEquals(entries.take(MAX_WEB_DOWNLOAD_BATCH + 1), queue)
    }

    @Test fun emptyAndAtLimitSelectionsStayUnchanged() {
        val entries = (1..MAX_WEB_DOWNLOAD_BATCH).map(::clip)

        assertTrue(webDownloadQueue(emptyList()).isEmpty())
        assertEquals(entries, webDownloadQueue(entries))
    }

    @Test fun selectAllAcrossBatchesPreservesEveryDistinctUrl() {
        val entries = (1..121).map(::clip)
        val selection = VideoSelection()
        selection.toggle(entries[4])
        selection.toggle(entries[0])
        assertEquals(listOf(entries[0], entries[4]), selection.selected(entries))
        selection.toggle(entries[4])
        assertEquals(listOf(entries.first()), selection.selected(entries))
        selection.all(entries)
        val batches = downloadBatches(selection.selected(entries) + entries)
        assertEquals(listOf(50, 50, 21), batches.map { it.size })
        assertEquals(entries, batches.flatten())
        selection.clear()
        assertTrue(!selection.active)
    }

    private fun clip(index: Int) = Listing(
        "https://example.test/album${if (index == 1) "" else "#video-$index"}",
        "Synthetic clip",
        "Video $index",
    )
}
