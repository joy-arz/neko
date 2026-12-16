package dev.localreels.app

import dev.localreels.media.MediaItem
import kotlin.random.Random
import org.junit.Test

class LibraryFilterTest {
    private fun item(path: String, date: Long? = null): MediaItem {
        val video = path.endsWith(".mp4")
        return MediaItem("content://test/$path", path.substringAfterLast('/'), path,
            if (video) "video/mp4" else "image/jpeg", video, date)
    }

    private val root = item("Delta.jpg")
    private val nested = item("Trips/Beach/Day/alpha.mp4", 1)
    private val photo = item("Trips/Cyan.jpg", 9)
    private val sibling = item("Trips-extra/Beta.mp4", 9)
    private val files = listOf(root, nested, photo, sibling)

    @Test fun folderBoundariesAndAncestors() {
        check(directories(files).toSet() == setOf("Trips", "Trips/Beach", "Trips/Beach/Day", "Trips-extra"))
        check(LibraryFilter(directory = "").apply(files, emptySet()) == listOf(root))
        check(LibraryFilter(directory = "Trips").apply(files, emptySet()) == listOf(nested, photo))
        check(LibraryFilter(directory = "Missing").apply(files, emptySet()).isEmpty())
    }

    @Test fun intersectAndClear() {
        val favorites = setOf(nested.uri, sibling.uri, photo.uri)
        val filter = LibraryFilter(Order.NAME, Kind.VIDEO, true, "Trips")
        check(filter.apply(files, favorites) == listOf(nested))
        check(filter.apply(files, favorites - nested.uri).isEmpty())
        check(filter.copy(kind = Kind.PHOTO).apply(files, favorites) == listOf(photo))
        check(filter.clear() == LibraryFilter(Order.NAME))
        check(filter.clear().apply(files, favorites) == files)
    }

    @Test fun sortWithMissingAndEqualDates() {
        val shuffle = FeedOrder(null)
        check(Order.NAME.arrange(files, shuffle) == listOf(nested, sibling, photo, root))
        check(Order.NEWEST.arrange(files, shuffle) == listOf(sibling, photo, nested, root))
    }

    @Test fun shuffleStableAcrossFiltersAndRescan() {
        val order = LibraryFilter().order
        check(order == Order.SHUFFLE)
        val shuffle = FeedOrder(root.uri, Random(10))
        val original = order.arrange(files, shuffle)
        check(original.first() != root && original.toSet() == files.toSet())
        val videos = LibraryFilter(kind = Kind.VIDEO)
        check(videos.apply(original, emptySet()) == original.filter { it.video })
        val added = item("New.jpg")
        check(order.arrange(files.reversed() + added, shuffle) == original + added)
    }
}
