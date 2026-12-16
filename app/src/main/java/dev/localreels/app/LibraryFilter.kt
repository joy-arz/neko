package dev.localreels.app

import dev.localreels.media.MediaItem

internal enum class Order(val label: String) { SHUFFLE("Shuffle"), NEWEST("Newest"), NAME("Name A–Z") }
internal enum class Kind(val label: String) { ALL("All"), VIDEO("Videos"), PHOTO("Photos") }

internal data class LibraryFilter(
    val order: Order = Order.SHUFFLE,
    val kind: Kind = Kind.ALL,
    val favoritesOnly: Boolean = false,
    // null includes the whole tree. The empty path means files directly in the root.
    val directory: String? = null,
    val query: String = "",
) {
    val restricted get() = query.isNotBlank() || favoritesOnly || kind != Kind.ALL || directory != null
    fun clear() = LibraryFilter(order)

    fun apply(files: List<MediaItem>, favorites: Set<String>): List<MediaItem> {
        if (!restricted) return files
        val prefix = directory?.let { "$it/" }
        val term = query.trim()
        return files.filter { file ->
            file.name.contains(term, ignoreCase = true) &&
            (kind == Kind.ALL || (kind == Kind.VIDEO) == file.video) &&
                (!favoritesOnly || file.uri in favorites) &&
                when (directory) {
                    null -> true
                    "" -> '/' !in file.relativePath
                    else -> file.relativePath.startsWith(requireNotNull(prefix))
                }
        }
    }
}

private val byName = compareBy(String.CASE_INSENSITIVE_ORDER, MediaItem::name)
    .thenBy { it.relativePath }.thenBy { it.uri }
private val byDate = compareByDescending<MediaItem> { it.modifiedAt }.then(byName)

internal fun Order.arrange(files: List<MediaItem>, shuffle: FeedOrder) = when (this) {
    Order.SHUFFLE -> shuffle.update(files)
    Order.NEWEST -> files.sortedWith(byDate)
    Order.NAME -> files.sortedWith(byName)
}

internal fun directories(files: List<MediaItem>): List<String> {
    val paths = mutableSetOf<String>()
    files.forEach { file ->
        var path = file.relativePath.substringBeforeLast('/', "")
        while (path.isNotEmpty() && paths.add(path)) path = path.substringBeforeLast('/', "")
    }
    return paths.sortedWith(String.CASE_INSENSITIVE_ORDER)
}

internal class LibraryProjection(
    val filter: LibraryFilter,
    val items: List<MediaItem>,
    val files: List<MediaItem>,
) {
    fun readyFor(selection: LibraryFilter, current: List<MediaItem>, target: String?) =
        filter == selection && (target == null || (items == current && files.any { it.uri == target }))
}
