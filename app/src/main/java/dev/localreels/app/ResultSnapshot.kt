package dev.localreels.app

import dev.localreels.source.CatalogPages
import dev.localreels.source.NativeFilter

internal data class ResultSnapshot(
    val query: String,
    val category: String?,
    val filter: NativeFilter,
    val encryptedDns: Boolean,
    val pages: CatalogPages
) {
    fun matches(term: String, categoryUrl: String?, options: NativeFilter, doh: Boolean) =
        query == term && category == categoryUrl && filter == options && encryptedDns == doh
}
