package dev.localreels.app

import dev.localreels.media.MediaItem
import kotlin.random.Random

/** Preserve existing pages when a scan adds or removes files during this session. */
internal class FeedOrder(private val previous: String?, private val random: Random = Random.Default) {
    private var order = emptyList<String>()

    @Synchronized fun update(files: List<MediaItem>): List<MediaItem> {
        val remaining = files.associateByTo(linkedMapOf()) { it.uri }
        val sorted = order.mapNotNullTo(ArrayList(files.size)) { remaining.remove(it) }
        val firstLoad = sorted.isEmpty()
        sorted.addAll(remaining.values.shuffled(random))
        if (firstLoad && sorted.size > 1 && sorted.first().uri == previous) {
            java.util.Collections.swap(sorted, 0, random.nextInt(1, sorted.size))
        }
        order = sorted.map { it.uri }
        return sorted
    }
}
