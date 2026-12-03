package com.listamia.app.data

import kotlinx.serialization.Serializable
import java.util.Locale
import java.util.UUID

@Serializable
internal data class CatalogCategory(
    val id: String, val title: String, val color: Int?, val icon: String, val position: Int, val hidden: Boolean,
)

@Serializable internal data class CatalogReply(val epoch: String, val categories: List<CatalogCategory>, val accepted: Boolean = false)
@Serializable internal data class CatalogEdit(val epoch: String, val expected: List<CatalogCategory>, val categories: List<CatalogCategory>)

internal val catalogDefaults = listOf(
    CatalogCategory("WORK", "Работа", null, "folder", 0, false),
    CatalogCategory("PERSONAL", "Личные", null, "notebook", 1, false),
)

internal fun canonicalCatalog(items: List<CatalogCategory>): List<CatalogCategory> {
    val ids = items.map { it.id }.toSet()
    return (catalogDefaults.filter { it.id !in ids } + items).sortedBy { it.id }
}

internal fun validCatalog(items: List<CatalogCategory>): Boolean {
    val icons = setOf("folder", "calendar", "star", "list", "clock", "notebook", "image", "pen", "chart", "sparkles")
    return items.size <= 50 && items.map { it.id }.distinct().size == items.size &&
        items.map { it.title.lowercase(Locale.ROOT) }.distinct().size == items.size &&
        items.all { item ->
            val builtIn = catalogDefaults.firstOrNull { it.id == item.id }
            (if (builtIn != null) item.title == builtIn.title else runCatching { UUID.fromString(item.id).toString() == item.id }.getOrDefault(false)) &&
                item.title.trim() == item.title && item.title.length in 1..40 && item.title.none(Char::isISOControl) &&
                item.icon in icons && item.position in 0..49 && (item.color == null || (item.color ushr 24) == 255)
        }
}
