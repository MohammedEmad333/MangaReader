package com.mangareader.app

import com.mangareader.app.ExtensionTrustPolicy.Approval
import com.mangareader.app.ExtensionTrustPolicy.InstallDecision
import com.mangareader.app.ExtensionTrustPolicy.LoadDecision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URL

class ExtensionTrustPolicyTest {
    private val keyA = "a".repeat(64)
    private val keyB = "b".repeat(64)
    private val apkBytes = "PK\u0003\u0004 pretend apk".toByteArray()
    private val apkHash = ExtensionTrustPolicy.sha256Hex(apkBytes)

    private fun install(
        expectedSha256: String? = null,
        apkSigners: Set<String> = setOf(keyA),
        repoSigner: String? = keyA,
        repoSignerChanged: Boolean = false,
        known: Set<String> = emptySet(),
        installed: Set<String> = emptySet(),
        approvals: Set<Approval> = emptySet(),
    ) = ExtensionTrustPolicy.decideInstall(
        packageName = "eu.kanade.tachiyomi.extension.en.test",
        apkSha256 = apkHash,
        expectedSha256 = expectedSha256,
        apkSigners = apkSigners,
        repoSigner = repoSigner,
        repoSignerChanged = repoSignerChanged,
        knownSigners = known,
        approvals = approvals,
        installedSigners = installed,
    )

    // ---------- install ----------

    @Test fun validApkFromVerifiedRepoIsAllowed() {
        assertEquals(InstallDecision.Allowed, install(expectedSha256 = apkHash))
    }

    @Test fun modifiedApkFailsPublishedChecksum() {
        val tampered = ExtensionTrustPolicy.sha256Hex(apkBytes + 0)
        assertTrue(install(expectedSha256 = tampered) is InstallDecision.Refused)
    }

    @Test fun checksumComparisonIgnoresCase() {
        assertEquals(InstallDecision.Allowed, install(expectedSha256 = apkHash.uppercase()))
    }

    @Test fun apkSignedByOtherKeyThanRepositoryIsRefused() {
        assertTrue(install(apkSigners = setOf(keyB), repoSigner = keyA) is InstallDecision.Refused)
    }

    @Test fun unsignedOrUnreadableSignatureIsRefused() {
        assertTrue(install(apkSigners = emptySet()) is InstallDecision.Refused)
    }

    @Test fun repositoryThatChangedItsDeclaredKeyIsRefused() {
        assertTrue(install(repoSignerChanged = true) is InstallDecision.Refused)
    }

    @Test fun updateWithSameKeyIsAllowed() {
        assertEquals(InstallDecision.Allowed, install(known = setOf(keyA), installed = setOf(keyA)))
    }

    @Test fun updateWithDifferentKeyThanInstalledCopyIsRefused() {
        val result = install(apkSigners = setOf(keyB), repoSigner = keyB, known = setOf(keyA), installed = setOf(keyA))
        assertTrue(result is InstallDecision.Refused)
        // Approval cannot override what Android would refuse anyway.
        val approved = install(
            apkSigners = setOf(keyB), repoSigner = keyB, known = setOf(keyA), installed = setOf(keyA),
            approvals = setOf(Approval.SIGNER_CHANGED),
        )
        assertTrue(approved is InstallDecision.Refused)
    }

    @Test fun reinstallWithChangedKeyNeedsExplicitApproval() {
        val result = install(apkSigners = setOf(keyB), repoSigner = keyB, known = setOf(keyA))
        assertEquals(Approval.SIGNER_CHANGED, (result as InstallDecision.NeedsApproval).approval)
        assertEquals(
            InstallDecision.Allowed,
            install(apkSigners = setOf(keyB), repoSigner = keyB, known = setOf(keyA), approvals = setOf(Approval.SIGNER_CHANGED)),
        )
    }

    @Test fun unverifiedRepositoryNeedsApprovalAndNamesTheKey() {
        val result = install(repoSigner = null) as InstallDecision.NeedsApproval
        assertEquals(Approval.UNVERIFIED_REPOSITORY, result.approval)
        assertTrue(result.message.contains("aa:aa"))
        assertEquals(InstallDecision.Allowed, install(repoSigner = null, approvals = setOf(Approval.UNVERIFIED_REPOSITORY)))
    }

    @Test fun approvingUnverifiedRepoDoesNotApproveKeyChange() {
        val result = install(apkSigners = setOf(keyB), repoSigner = null, known = setOf(keyA), approvals = setOf(Approval.UNVERIFIED_REPOSITORY))
        assertEquals(Approval.SIGNER_CHANGED, (result as InstallDecision.NeedsApproval).approval)
    }

    // ---------- load ----------

    @Test fun loadDecisions() {
        assertEquals(LoadDecision.Trusted, ExtensionTrustPolicy.decideLoad(setOf(keyA), setOf(keyA), migrated = true))
        assertEquals(LoadDecision.TrustOnMigration, ExtensionTrustPolicy.decideLoad(setOf(keyA), null, migrated = false))
        assertTrue(ExtensionTrustPolicy.decideLoad(setOf(keyA), null, migrated = true) is LoadDecision.Untrusted)
        assertTrue(ExtensionTrustPolicy.decideLoad(setOf(keyB), setOf(keyA), migrated = true) is LoadDecision.SignerChanged)
        // Migration never overrides an existing, conflicting record.
        assertTrue(ExtensionTrustPolicy.decideLoad(setOf(keyB), setOf(keyA), migrated = false) is LoadDecision.SignerChanged)
        assertEquals(LoadDecision.Unsigned, ExtensionTrustPolicy.decideLoad(emptySet(), setOf(keyA), migrated = true))
    }

    @Test fun keyRotationLineageKeepsTrust() {
        // signingCertificateHistory lists old and new certificates.
        assertEquals(LoadDecision.Trusted, ExtensionTrustPolicy.decideLoad(setOf(keyA, keyB), setOf(keyA), migrated = true))
    }

    // ---------- helpers ----------

    @Test fun fingerprintsAreNormalised() {
        val colon = keyA.chunked(2).joinToString(":").uppercase()
        assertEquals(keyA, ExtensionTrustPolicy.normalizeFingerprint(colon))
        assertNull(ExtensionTrustPolicy.normalizeFingerprint(""))
        assertNull(ExtensionTrustPolicy.normalizeFingerprint("abc"))
        assertNull(ExtensionTrustPolicy.normalizeFingerprint("z".repeat(64)))
    }

    @Test fun repoMetadataIsFoundBesideTheIndex() {
        assertEquals(
            "https://raw.githubusercontent.com/keiyoushi/extensions/repo/repo.json",
            repoMetadataUrl(
                "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json",
                "https://raw.githubusercontent.com/keiyoushi/extensions/repo/index.min.json",
            ),
        )
        assertEquals("https://x.example/repo.json", repoMetadataUrl("https://x.example/repo.json?v=1", "https://x.example/index.min.json"))
        assertNull(repoMetadataUrl("http://x.example/index.min.json", "http://x.example/index.min.json"))
    }

    @Test fun projectRepositoryIsPinnedToItsVerifiedKey() {
        assertEquals(
            BuiltInExtensionRepos.SERIESHUB_SIGNER,
            BuiltInExtensionRepos.pinnedSigner("https://raw.githubusercontent.com/MohammedEmad333/MangaReader/main/repo/index.min.json"),
        )
        assertNull(BuiltInExtensionRepos.pinnedSigner("https://raw.githubusercontent.com/someone/else/main/repo/index.min.json"))
        assertEquals(BuiltInExtensionRepos.SERIESHUB_SIGNER, ExtensionTrustPolicy.normalizeFingerprint(BuiltInExtensionRepos.SERIESHUB_SIGNER))
    }

    // ---------- download policy (package, size, redirects) ----------

    @Test fun packageNameMustMatch() {
        ExtensionApkDownloadPolicy.requireMatchingPackage("a.b.c", "a.b.c")
        listOf(null, "a.b.d", "A.B.C").forEach { actual ->
            try {
                ExtensionApkDownloadPolicy.requireMatchingPackage("a.b.c", actual)
                fail("expected mismatch for $actual")
            } catch (_: IOException) {
            }
        }
    }

    @Test fun oversizedApkIsRejected() {
        try {
            ExtensionApkDownloadPolicy.copyWithLimit(ByteArrayInputStream(ByteArray(11)), ByteArrayOutputStream(), maxBytes = 10)
            fail()
        } catch (_: IOException) {
        }
    }

    @Test fun insecureRedirectIsRejected() {
        try {
            ExtensionApkDownloadPolicy.redirectUrl(URL("https://repo.example/a.apk"), "http://evil.example/a.apk", 0)
            fail()
        } catch (_: IOException) {
        }
    }

    @Test fun fatalVmErrorsAreRethrownButExtensionErrorsAreNot() {
        rethrowIfFatal(NotImplementedError())
        rethrowIfFatal(AssertionError())
        rethrowIfFatal(StackOverflowError())
        try {
            rethrowIfFatal(OutOfMemoryError())
            fail()
        } catch (_: OutOfMemoryError) {
        }
    }
}
