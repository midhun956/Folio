package com.example.frogreader.data.online.repository

import com.example.frogreader.data.online.*
import com.example.frogreader.data.online.providers.*
import com.example.frogreader.data.online.network.NetworkClient

class ProviderManager(http: NetworkClient, settings: OnlineSettings, key: String = "") {
    val all = buildList {
        add(GutendexProvider(http))
        add(OpdsProvider(http, Catalog("gutenberg", "Gutenberg OPDS", "https://www.gutenberg.org/ebooks/search.opds/")))
        add(OpenLibraryProvider(http))
        add(OpdsProvider(http, Catalog("wiki", "Wikisource", "https://ws-export.wmcloud.org/opds/en/Ready_for_export.xml")))
        add(GoogleBooksProvider(http, key))
        settings.catalogs.forEach { add(OpdsProvider(http, it)) }
    }.sortedBy { provider -> settings.order.indexOf(provider.info.id).takeIf { it >= 0 } ?: Int.MAX_VALUE }

    val active = all.filter { settings.enabled && it.info.id !in settings.disabled && (it.info.id != "google" || key.isNotBlank()) }
    val search = SearchManager(active)
    fun provider(id: String) = active.find { it.info.id == id }
}
