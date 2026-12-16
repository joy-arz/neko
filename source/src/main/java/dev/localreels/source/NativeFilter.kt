package dev.localreels.source

import okhttp3.HttpUrl

enum class NativeOrder(val label: String, val rule: String?, val hub: String?) {
    DEFAULT("Default", null, null),
    NEW("Newest", "post_date", "newest"),
    VIEWS("Most viewed", "video_viewed", "mostviewed"),
    RATING("Top rated", "rating", "rating"),
    LENGTH("Longest", "duration", null),
    RANDOM("Random", "pseudo_rand", null),
    FEATURED("Featured", null, "featured");

    fun supports(site: Site, searching: Boolean = false) = this == DEFAULT || when (site) {
        Site.REDGIFS -> this == NEW || this == RATING
        Site.EROME -> this == NEW
        Site.RULE34 -> rule != null
        Site.PORNHUB -> hub != null
        Site.KINGBOKEP -> searching && this == NEW
        Site.KANTOTPLUS -> this == NEW || this == RANDOM
        Site.SEBOKEP -> seboKey != null
        else -> false
    }

    internal val seboKey: String? get() = when (this) {
        NEW -> "latest"
        VIEWS -> "most-viewed"
        RATING -> "popular"
        LENGTH -> "longest"
        RANDOM -> "random"
        else -> null
    }
}

enum class WindowFilter(val label: String, val key: String?) {
    ANY("Any time", null), WEEK("This week", "weekly"), MONTH("This month", "monthly"), ALL("All time", "alltime")
}

data class NativeFilter(val order: NativeOrder = NativeOrder.DEFAULT, val window: WindowFilter = WindowFilter.ANY) {
    val active get() = order != NativeOrder.DEFAULT
    internal fun apply(site: Site, url: HttpUrl): HttpUrl {
        require(site.accepts(url) && order.supports(site, url.encodedPath == "/search/"))
        require(window == WindowFilter.ANY || (site == Site.PORNHUB && active))
        if (!active) return url
        return url.newBuilder().apply {
            when {
                site == Site.EROME -> if (url.encodedPath == "/search") setQueryParameter("o", "new")
                    else encodedPath("/explore/new")
                site == Site.KINGBOKEP -> setQueryParameter("sort", "desc")
                site == Site.KANTOTPLUS -> setQueryParameter("filter", if (order == NativeOrder.NEW) "latest" else "random")
                site == Site.SEBOKEP -> setQueryParameter("filter", order.seboKey)
                site == Site.RULE34 -> setQueryParameter("sort_by", order.rule)
                url.encodedPath == "/webmasters/search" -> {
                    setQueryParameter("ordering", order.hub)
                    window.key?.let { setQueryParameter("period", it) }
                }
                else -> {
                    val value = when (order) {
                        NativeOrder.VIEWS -> "mv"
                        NativeOrder.NEW -> "mr"
                        NativeOrder.RATING -> "tr"
                        NativeOrder.FEATURED -> "ht"
                        else -> error("Invalid order")
                    }
                    setQueryParameter("o", value)
                    window.key?.let { setQueryParameter("t", it.take(1)) }
                }
            }
        }.build()
    }
}
