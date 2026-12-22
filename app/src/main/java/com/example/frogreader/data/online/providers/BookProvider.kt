package com.example.frogreader.data.online.providers

import com.example.frogreader.data.online.*
import com.example.frogreader.data.online.network.*
import kotlinx.serialization.json.*
import okhttp3.HttpUrl.Companion.toHttpUrl

enum class Capability { TITLE, AUTHOR, ISBN, YEAR, LANGUAGE, DOWNLOAD, TRENDING, POPULAR, CATEGORY, BROWSE }
class ProviderInfo(val id: String, val name: String, vararg val features: Capability)

interface BookProvider {
    val info: ProviderInfo
    suspend fun search(query: SearchQuery): Page
    suspend fun details(book: OnlineBook): OnlineBook = book
    fun download(book: OnlineBook, format: Format): Acquisition? =
        book.links.firstOrNull { book.source == info.id && it.format == format && secureUrl(it.url) != null }
}

internal fun url(base: String, vararg parameters: Pair<String, String?>) = base.toHttpUrl().newBuilder().apply {
    for ((name, value) in parameters) if (!value.isNullOrBlank()) setQueryParameter(name, value)
}.build().toString()

internal fun JsonObject.str(key: String) = (get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()
internal fun JsonObject.obj(key: String) = get(key) as? JsonObject ?: JsonObject(emptyMap())
internal fun JsonObject.list(key: String) = (get(key) as? JsonArray).orEmpty()
internal fun JsonObject.strings(key: String) = list(key).mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
internal fun JsonObject.required(key: String) = get(key) as? JsonArray ?: throw OnlineError(Problem.INVALID)
internal fun JsonObject.field(key: String) = str(key).ifBlank { throw OnlineError(Problem.INVALID) }
internal fun JsonObject.link(key: String) = secureUrl(str(key))?.toString()
internal fun String.json() = Json.parseToJsonElement(this).jsonObject
