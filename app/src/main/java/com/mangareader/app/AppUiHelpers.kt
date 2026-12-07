package com.mangareader.app

import eu.kanade.tachiyomi.network.interceptor.CleartextCredentialInterceptor
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.style.TextOverflow
import eu.kanade.tachiyomi.source.online.HttpSource

@Composable
internal fun NavLabel(text: String) {
    Text(
        text = text,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.labelSmall
    )
}

internal fun Source.siteUrl(): String? =
    ((this as? TachiyomiSourceAdapter)?.catalogueSource as? HttpSource)
        ?.baseUrl
        ?.takeIf { it.isNotBlank() }

/**
 * True for a plain-HTTP address on a remote (non-local-network) host: the case
 * that gets an unencrypted-connection warning. Local servers such as Komga or
 * Kavita on the user's own network are exempt, as in the network layer.
 */
internal fun isCleartextSiteUrl(url: String?): Boolean {
    val parsed = url?.trim()?.toHttpUrlOrNull() ?: return false
    return !parsed.isHttps && !CleartextCredentialInterceptor.isLocalNetworkHost(parsed.host)
}

/**
 * A series-specific Cloudflare challenge must be opened at the series URL,
 * not merely at the source homepage. Some hosts allow the homepage while
 * challenging the protected manga route.
 */
internal fun challengeUrlForSeries(seriesUrl: String?, siteUrl: String?): String? =
    seriesUrl?.takeIf { it.isNotBlank() }
        ?: siteUrl?.takeIf { it.isNotBlank() }
