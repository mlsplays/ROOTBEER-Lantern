package com.rootbeergroup.rootbeer.mods

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ModRulesTest {

    @Test
    fun `same signer is a verified update`() {
        val (trust, reason) = ModRules.classify(
            installedSigner = "abc",
            archiveSigner = "abc",
            deviceSdk = 34,
            minSdk = 30,
            archiveAbis = listOf("arm64-v8a"),
            deviceAbis = listOf("arm64-v8a"),
        )
        assertEquals(TrustClass.VERIFIED, trust)
        assertTrue(reason.contains("genuine update"))
    }

    @Test
    fun `a new package is community, not verified`() {
        val (trust, _) = ModRules.classify(
            installedSigner = null,
            archiveSigner = "abc",
            deviceSdk = 34,
            minSdk = 30,
            archiveAbis = emptyList(),
            deviceAbis = listOf("arm64-v8a"),
        )
        assertEquals(TrustClass.COMMUNITY, trust)
    }

    @Test
    fun `a different signer is experimental`() {
        val (trust, reason) = ModRules.classify(
            installedSigner = "abc",
            archiveSigner = "def",
            deviceSdk = 34,
            minSdk = 30,
            archiveAbis = emptyList(),
            deviceAbis = listOf("arm64-v8a"),
        )
        assertEquals(TrustClass.EXPERIMENTAL, trust)
        assertTrue(reason.contains("differs"))
    }

    @Test
    fun `a newer minimum sdk is experimental`() {
        val (trust, _) = ModRules.classify(
            installedSigner = "abc",
            archiveSigner = "abc",
            deviceSdk = 30,
            minSdk = 34,
            archiveAbis = emptyList(),
            deviceAbis = listOf("arm64-v8a"),
        )
        assertEquals(TrustClass.EXPERIMENTAL, trust)
    }

    @Test
    fun `a foreign abi is experimental`() {
        val (trust, _) = ModRules.classify(
            installedSigner = "abc",
            archiveSigner = "abc",
            deviceSdk = 34,
            minSdk = 30,
            archiveAbis = listOf("x86_64"),
            deviceAbis = listOf("arm64-v8a"),
        )
        assertEquals(TrustClass.EXPERIMENTAL, trust)
    }

    @Test
    fun `compatibility marks sdk and abi blockers`() {
        val items = ModRules.compatibility(
            deviceSdk = 30,
            deviceAbis = listOf("arm64-v8a"),
            minSdk = 34,
            targetSdk = 29,
            archiveAbis = listOf("x86"),
            installedSigner = null,
            archiveSigner = "x",
        )
        assertTrue(items.any { it.severity == Severity.BLOCKER && it.label == "Minimum SDK" })
        assertTrue(items.any { it.severity == Severity.BLOCKER && it.label == "Native ABI" })
        assertTrue(items.any { it.severity == Severity.WARN && it.label == "Target SDK" })
    }

    @Test
    fun `a matching abi is not a blocker`() {
        val items = ModRules.compatibility(
            deviceSdk = 34,
            deviceAbis = listOf("arm64-v8a"),
            minSdk = 30,
            targetSdk = 34,
            archiveAbis = listOf("arm64-v8a", "armeabi-v7a"),
            installedSigner = "abc",
            archiveSigner = "abc",
        )
        assertEquals(0, items.count { it.severity == Severity.BLOCKER })
    }
}
