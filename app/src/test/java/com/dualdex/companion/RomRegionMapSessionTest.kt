package com.dualdex.companion

import com.dualdex.emulator.RomIdentity
import com.dualdex.pokemon.RegionId
import com.dualdex.pokemon.RegionMapGraphicsSpec
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Session isolation for the production region-map backdrop (synthetic ROM bytes only). */
class RomRegionMapSessionTest {
    private val shaA = "a".repeat(64)
    private val shaB = "b".repeat(64)
    private val region = RegionId.KANTO
    private val profile = RomHackProfile(
        id = "synthetic", name = "Synthetic", baseGame = "FireRed", gameId = 2,
        sha256Hashes = listOf(shaA, shaB), isVerified = true, memoryLayoutVerified = true
    )

    private fun spec(sha: String) = RegionMapGraphicsSpec(
        id = "synthetic_$sha".take(24), romSha256Allowlist = setOf(sha),
        tilesOffset = 0x20, tilesLz77 = false, tilemapOffset = 0x80, tilemapLz77 = false,
        paletteOffset = 0x100, paletteLz77 = false, paletteCount = 1, is8bpp = false,
        mapWidthTiles = 1, mapHeightTiles = 1, cropWidth = 8, cropHeight = 8
    )

    private fun rom(): ByteArray = ByteArray(0x200).also {
        it[0x20] = 0x11
        it[0x100 + 2] = 0x1F // BGR555 red, palette index 1
    }

    private fun session(vm: CompanionViewModel, sha: String, bytes: ByteArray?, withSpec: Boolean) =
        vm.setRomSession(
            RomCompatibility.verified(profile, sha), RomIdentity(sha, "Synthetic"),
            regionMapRomBytes = bytes,
            regionMapSpecs = if (withSpec) mapOf(region to spec(sha)) else emptyMap()
        )

    @Test fun defaultSessionHasNoBackdropAndHoldsNoRomReference() {
        val vm = CompanionViewModel()
        session(vm, shaA, rom(), withSpec = false)
        assertNull(vm.regionMapBackdrop(region))
        assertEquals(0, vm.romRegionMapCache.size())
    }

    @Test fun verifiedSpecDecodesAndClearsOnSwitchUnloadAndRebind() {
        val vm = CompanionViewModel()
        session(vm, shaA, rom(), withSpec = true)
        val decoded = vm.regionMapBackdrop(region)
        assertNotNull(decoded)
        assertEquals(shaA, decoded!!.romSha256)
        assertNull("other regions have no spec", vm.regionMapBackdrop(RegionId.JOHTO))

        val genA = vm.romRegionMapCache.bindingGeneration()
        session(vm, shaB, rom(), withSpec = false) // ROM B, no spec: A's map must not leak
        assertTrue(vm.romRegionMapCache.bindingGeneration() > genA)
        assertNull(vm.regionMapBackdrop(region))
        assertEquals(0, vm.romRegionMapCache.size())

        session(vm, shaA, rom(), withSpec = true)
        assertNotNull(vm.regionMapBackdrop(region))
        vm.clearRomSession()
        assertNull(vm.regionMapBackdrop(region))
        assertEquals(0, vm.romRegionMapCache.size())
        assertNull(vm.romRegionMapCache.activeRomSha256())
    }

    @Test fun specForAnotherRomOrCorruptBytesFailsClosed() {
        val vm = CompanionViewModel()
        vm.setRomSession(
            RomCompatibility.verified(profile, shaA), RomIdentity(shaA, "Synthetic"),
            regionMapRomBytes = rom(), regionMapSpecs = mapOf(region to spec(shaB))
        )
        assertNull(vm.regionMapBackdrop(region))
        val truncated = ByteArray(0x40)
        vm.setRomSession(
            RomCompatibility.verified(profile, shaA), RomIdentity(shaA, "Synthetic"),
            regionMapRomBytes = truncated, regionMapSpecs = mapOf(region to spec(shaA))
        )
        assertNull(vm.regionMapBackdrop(region))
    }

    @Test fun staleGenerationLookupFailsClosed() {
        val vm = CompanionViewModel()
        session(vm, shaA, rom(), withSpec = true)
        val staleGen = vm.romRegionMapCache.bindingGeneration()
        session(vm, shaA, rom(), withSpec = true)
        assertNull(vm.romRegionMapCache.getMap(shaA, spec(shaA), staleGen))
        assertNotNull(vm.regionMapBackdrop(region))
    }

    @Test fun mapBagPokedexScreensContainZeroRawDialogCalls() {
        var dir: File? = File("").absoluteFile
        while (dir != null && !File(dir, "ci.sh").isFile) dir = dir.parentFile
        val root = requireNotNull(dir) { "repository root not found" }
        val forbidden = listOf(
            Regex("\\bAlertDialog\\b"), Regex("\\bDialog\\("), Regex("\\bPopupWindow\\b"),
            Regex("\\bDialogFragment\\b"), Regex("WindowManager\\.addView"), Regex("\\.error\\s*=")
        )
        for (name in listOf("MapScreenView", "BagTrainerScreenView", "PokedexScreenView", "RegionMapView")) {
            val f = File(root, "app/src/main/java/com/dualdex/companion/ui/$name.kt")
            assertTrue("$name.kt must exist", f.isFile)
            val src = f.readText()
            for (p in forbidden) assertFalse("$name.kt matches ${p.pattern}", p.containsMatchIn(src))
        }
    }
}
