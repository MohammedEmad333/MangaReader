package com.mangareader.app

/**
 * Signing keys pinned in the app for repositories this project publishes.
 *
 * A pin here wins over whatever the repository's repo.json says, so changing
 * the published metadata cannot redirect trust to another key.
 *
 * SERIESHUB_SIGNER is the SHA-256 of the certificate that signs this
 * project's own extension APKs (CI's secret-backed release.keystore, alias
 * "yomu"). It was read from the APK Signature Scheme v2 block of
 * serieshub-cima4u-v17.7.apk and serieshub-watanflix-v17.6.apk on the
 * `latest` release (both identical), and cross-checked with apksigner. If the
 * release key is ever rotated, this must change in the same release.
 *
 * No third-party repository is pinned: the app ships without default repos,
 * so their keys are pinned on first use from their own repo.json instead.
 */
internal object BuiltInExtensionRepos {
    const val SERIESHUB_SIGNER = "55c2530072c03e5738d31cb005f60156a9b8170f3457c551abd88c8e0d391701"

    private val pins = mapOf(
        "https://raw.githubusercontent.com/MohammedEmad333/MangaReader/main/repo/" to SERIESHUB_SIGNER,
    )

    fun pinnedSigner(repoUrl: String): String? {
        val url = repoUrl.trim()
        return pins.entries.firstOrNull { (prefix, _) -> url.startsWith(prefix) }?.value
    }
}
