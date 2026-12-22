# Adding a Folio provider

## Built-in sources

| Source | Search and access |
| --- | --- |
| [Gutendex](https://gutendex.com/) | Popular titles, title or author, language, topic, direct Project Gutenberg formats for records marked copyright false. Gutendex recommends your own instance for long-term use. |
| [Open Library](https://openlibrary.org/developers/api) | Works, trending, authors, ISBN and first publication year. The catalog or borrowing page remains external. API calls are spaced by at least one second. |
| [Project Gutenberg OPDS](https://www.gutenberg.org/ebooks/search.opds/) | User-initiated search, then a per-book feed with format links. No recursive scraping or bulk downloads. |
| [Wikisource](https://en.wikisource.org/wiki/Help:OPDS) | English ready-for-export feed, filtered locally. Only advertised supported acquisitions appear. |
| [Google Books](https://developers.google.com/books/docs/v1/using) | Optional metadata and preview links. Enable the source and enter an API key for the current app process. |
| Personal OPDS | Trusted HTTPS Atom feed, navigation subsections, relative next links, direct acquisitions and optional search URL template. |

Use **Settings → Discover → Personal OPDS feed**. Supply the HTTPS OPDS URL provided by your server, including its library path. A Calibre server can expose its OPDS root behind HTTPS. Kavita can provide an individual OPDS URL for a user. Select the source and search with an empty query to browse. Use a URL containing `{searchTerms}` for server-side searches. Plain feeds are filtered by the loaded page. Nested catalogs require browsing to the appropriate subsection. Use an acquisition feed directly for the best results.

Private servers need a certificate trusted by Android. OPDS 2 JSON, HTTP Basic sign-in, self-signed certificates without a trusted chain, and cross-origin acquisition links are outside the current adapter. Username and password URL userinfo are rejected. No personal server is required.

## Implementation contract

1. Add a BookProvider in data/online/providers. Give it a permanent ID and a display name. Declare only supported capabilities. Register it in ProviderManager and preserve existing saved IDs and ordering.
2. Build URLs with the shared query builder. Use NetworkClient for requests. Keep pagination tokens opaque. Only resolve links from a trusted HTTPS origin and restrict external navigation to HTTPS. Never log API keys, search text or signed URLs.
3. Return a Page of OnlineBook records. Use a stable upstream ID, a title and optional fields. Keep unavailable metadata empty. Supply an ISBN only when it identifies the relevant edition. Throw an OnlineError on protocol failure. Return an empty page for a successful query with no matches. Propagate coroutine cancellation.
4. Keep catalog, preview and loan links separate from acquisitions. Only offer direct file links when the provider explicitly authorizes them. OPDS accepts the standard acquisition and open-access relations for supported MIME types. The optional `sha256` attribute on an acquisition link is a local extension for trusted catalogs. Map documented digest fields to a 64-character hexadecimal SHA-256. Never treat an ETag as a cryptographic digest.
5. Provide a details method for additional metadata when the search response is incomplete. Handle temporary URL resolution inside the adapter. The reading engine must not know about catalogs.
6. Test with local response fixtures for success, paging, malformed data, untrusted links, restricted access and cancellation. Check upstream rate limits and attribution before enabling a new source.

Related recommendations currently use matching authors in loaded results. Provider-specific recommendation services are not required.
