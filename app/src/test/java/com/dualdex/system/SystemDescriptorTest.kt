package com.dualdex.system

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class SystemDescriptorTest {

    private val kib = 1024L
    private val mib = 1024L * 1024L

    private val gba = SystemDescriptor.forSystem(SystemId.GBA)
    private val gb = SystemDescriptor.forSystem(SystemId.GB)
    private val gbc = SystemDescriptor.forSystem(SystemId.GBC)
    private val nds = SystemDescriptor.forSystem(SystemId.NDS)

    @Test
    fun systemIdsAreStableLowercaseKeys() {
        assertEquals(listOf(SystemId.GBA, SystemId.GB, SystemId.GBC, SystemId.NDS), SystemId.values().toList())
        assertEquals(listOf("gba", "gb", "gbc", "nds"), SystemId.values().map { it.id })
    }

    @Test
    fun registryHasExactlyOneDescriptorPerSystem() {
        assertEquals(SystemId.values().toList(), SystemDescriptor.all().map { it.id })
        for (id in SystemId.values()) {
            assertEquals(id, SystemDescriptor.forSystem(id).id)
            assertSame(SystemDescriptor.forSystem(id), SystemDescriptor.forSystem(id))
        }
    }

    @Test
    fun namesAndExtensions() {
        assertEquals(
            listOf("Game Boy Advance", "Game Boy", "Game Boy Color", "Nintendo DS"),
            listOf(gba, gb, gbc, nds).map { it.displayName }
        )
        assertEquals(listOf("GBA", "GB", "GBC", "NDS"), listOf(gba, gb, gbc, nds).map { it.shortName })
        assertEquals(listOf("gba", "gb", "gbc", "nds"), listOf(gba, gb, gbc, nds).map { it.canonicalExtension })
        assertEquals(setOf("gba", "agb", "bin"), gba.romExtensions)
        assertEquals(setOf("gb", "sgb"), gb.romExtensions)
        assertEquals(setOf("gbc"), gbc.romExtensions)
        assertEquals(setOf("nds"), nds.romExtensions)
        assertEquals(setOf("gba", "agb", "bin", "gb", "sgb", "gbc", "nds"), SystemDescriptor.allRomExtensions())

        for (descriptor in SystemDescriptor.all()) {
            assertEquals(descriptor.id.id, descriptor.canonicalExtension)
            assertTrue(descriptor.canonicalExtension in descriptor.romExtensions)
            for (extension in descriptor.romExtensions) {
                assertEquals(extension, extension.lowercase())
                assertFalse(extension.startsWith("."))
            }
        }
        // No extension is claimed by two systems.
        assertEquals(
            SystemDescriptor.allRomExtensions().size,
            SystemDescriptor.all().sumOf { it.romExtensions.size }
        )
    }

    @Test
    fun nativeDimensionsAndAspectRatios() {
        assertEquals(240 to 160, gba.nativeWidth to gba.nativeHeight)
        assertEquals(160 to 144, gb.nativeWidth to gb.nativeHeight)
        assertEquals(160 to 144, gbc.nativeWidth to gbc.nativeHeight)
        assertEquals(256 to 192, nds.nativeWidth to nds.nativeHeight)

        assertEquals(3 to 2, gba.aspectRatioNumerator to gba.aspectRatioDenominator)
        assertEquals(10 to 9, gb.aspectRatioNumerator to gb.aspectRatioDenominator)
        assertEquals(10 to 9, gbc.aspectRatioNumerator to gbc.aspectRatioDenominator)
        assertEquals(4 to 3, nds.aspectRatioNumerator to nds.aspectRatioDenominator)

        assertEquals(1.5f, gba.defaultAspectRatio, 0f)
        assertEquals(10f / 9f, gb.defaultAspectRatio, 1e-6f)
        assertEquals(10f / 9f, gbc.defaultAspectRatio, 1e-6f)
        assertEquals(4f / 3f, nds.defaultAspectRatio, 1e-6f)

        // The declared ratio is the native pixel ratio for every system.
        for (descriptor in SystemDescriptor.all()) {
            assertEquals(
                descriptor.id.id,
                descriptor.nativeWidth * descriptor.aspectRatioDenominator,
                descriptor.nativeHeight * descriptor.aspectRatioNumerator
            )
        }
    }

    @Test
    fun retroAchievementsConsoleIdsMatchRcConsoles() {
        assertEquals(5, gba.retroAchievementsConsoleId)
        assertEquals(4, gb.retroAchievementsConsoleId)
        assertEquals(6, gbc.retroAchievementsConsoleId)
        assertEquals(18, nds.retroAchievementsConsoleId)
    }

    @Test
    fun romSaveAndRewindBudgets() {
        assertEquals(32 * mib, gba.maxRomBytes)
        assertEquals(8 * mib, gb.maxRomBytes)
        assertEquals(8 * mib, gbc.maxRomBytes)
        assertEquals(512 * mib, nds.maxRomBytes)

        assertEquals(128 * kib, gba.maxSaveBytes)
        assertEquals(128 * kib + 48, gb.maxSaveBytes)
        assertEquals(128 * kib + 48, gbc.maxSaveBytes)
        assertEquals(8 * mib, nds.maxSaveBytes)

        for (descriptor in listOf(gba, gb, gbc)) {
            assertTrue(descriptor.rewindSupportedByDefault)
            assertEquals(32 * mib, descriptor.rewindBudgetBytes)
        }
        assertFalse(nds.rewindSupportedByDefault)
        assertEquals(0L, nds.rewindBudgetBytes)
    }

    @Test
    fun onlyMgbaSystemsAreRunnableByTheBundledCore() {
        for (descriptor in listOf(gba, gb, gbc)) {
            assertTrue(descriptor.shortName, descriptor.emulationSupportedByBundledCore)
        }
        assertFalse(nds.emulationSupportedByBundledCore)
    }

    @Test
    fun fromExtensionIsCaseInsensitiveAndAcceptsLeadingDot() {
        val expected = mapOf(
            "gba" to SystemId.GBA, "agb" to SystemId.GBA, "bin" to SystemId.GBA,
            "gb" to SystemId.GB, "sgb" to SystemId.GB, "gbc" to SystemId.GBC, "nds" to SystemId.NDS
        )
        for ((extension, id) in expected) {
            for (variant in listOf(extension, extension.uppercase(), ".$extension", " .${extension.uppercase()} ")) {
                assertEquals(variant, id, SystemDescriptor.fromExtension(variant)?.id)
            }
        }
        assertEquals(SystemId.GBC, SystemDescriptor.fromExtension("GbC")?.id)

        for (rejected in listOf(null, "", " ", ".", "..gba", "sav", "srm", "tmp", "bak", "txt", "zip", "gba.bak", "x.gba")) {
            assertNull("$rejected", SystemDescriptor.fromExtension(rejected))
        }
    }

    @Test
    fun fromFilenameMatchesTheLastExtensionOfTheLastSegment() {
        val expected = mapOf(
            "Emerald.gba" to SystemId.GBA,
            "EMERALD.GBA" to SystemId.GBA,
            "Emerald.Agb" to SystemId.GBA,
            "dump.bin" to SystemId.GBA,
            "Red.gb" to SystemId.GB,
            "Red.SGB" to SystemId.GB,
            "Pokemon.Crystal.gbc" to SystemId.GBC,
            "Platinum.NDS" to SystemId.NDS,
            "  Platinum.nds  " to SystemId.NDS,
            "/storage/emulated/0/ROMs/gb/Red.gb" to SystemId.GB,
            "roms.gba/Crystal.gbc" to SystemId.GBC,
            "file:///sd/My%20Roms/Platinum.nds" to SystemId.NDS,
            "content://prov/tree/primary%3AROMs/document/primary%3AROMs%2FCrystal.gbc" to SystemId.GBC,
            "content://prov/document/primary:ROMs/Emerald.gba" to SystemId.GBA,
            "primary:Red.gb" to SystemId.GB,
            ".hidden.gb" to SystemId.GB,
            "My Hack (1).gba" to SystemId.GBA
        )
        for ((name, id) in expected) {
            assertEquals(name, id, SystemDescriptor.fromFilename(name)?.id)
            assertTrue(name, SystemDescriptor.isSupportedRomFilename(name))
        }
    }

    @Test
    fun fromFilenameRejectsNonRomNames() {
        for (name in listOf(
            null, "", "   ", "gba", "Emerald", "Emerald.", ".", "..",
            ".gba", ".gb", ".gbc", ".nds", "/roms/.gba", "primary:.nds",
            "Emerald.sav", "Emerald.srm", "Emerald.tmp", "Emerald.txt", "Emerald.zip",
            "Emerald.gba.bak", "Emerald.gba.tmp", "Crystal.gbc.sav", "Emerald.gba.part",
            ".dualdex_patch_token.tmp",
            "/roms.gba/", "/roms.gba/readme", "content://prov/document/msf%3A1234",
            "file:///sd/roms/Emerald.gba/"
        )) {
            assertNull("$name", SystemDescriptor.fromFilename(name))
            assertFalse("$name", SystemDescriptor.isSupportedRomFilename(name))
        }
    }

    @Test
    fun canonicalExtensionForNormalizesAliasesAndFallsBack() {
        assertEquals("gba", SystemDescriptor.canonicalExtensionFor("Emerald.gba"))
        assertEquals("gba", SystemDescriptor.canonicalExtensionFor("Emerald.AGB"))
        assertEquals("gba", SystemDescriptor.canonicalExtensionFor("dump.bin"))
        assertEquals("gb", SystemDescriptor.canonicalExtensionFor("Red.sgb"))
        assertEquals("gbc", SystemDescriptor.canonicalExtensionFor("/roms/Pokemon.Crystal.GBC"))
        assertEquals("nds", SystemDescriptor.canonicalExtensionFor("content://prov/doc/primary%3APlatinum.nds"))

        // Unknown names use the fallback, which defaults to GBA.
        for (name in listOf(null, "", "Emerald", "Emerald.sav", "Emerald.gbc.bak", ".gbc")) {
            assertEquals("$name", "gba", SystemDescriptor.canonicalExtensionFor(name))
            assertEquals("$name", "nds", SystemDescriptor.canonicalExtensionFor(name, SystemId.NDS))
            assertEquals("$name", "gb", SystemDescriptor.canonicalExtensionFor(name, fallback = SystemId.GB))
        }
        // A recognized name wins over the fallback.
        assertEquals("gbc", SystemDescriptor.canonicalExtensionFor("Crystal.gbc", SystemId.NDS))
    }

    @Test
    fun fromFilenameRejectsEncodedAndBackslashDotfiles() {
        for (name in listOf(
            "content://prov/tree/primary%3AROMs/document/primary%3AROMs%2F.gbc",
            "content://prov/document/primary%3A.nds",
            "primary%3AROMs%2F.gba",
            "C:\\roms\\.gba",
            "C:\\roms\\.gbc",
            "content://prov/document/primary%3AROMs%2F.gba?inline=1"
        )) {
            assertNull(name, SystemDescriptor.fromFilename(name))
        }
        assertEquals(SystemId.GBC, SystemDescriptor.fromFilename("C:\\roms\\Crystal.gbc")?.id)
    }

    @Test
    fun fromFilenameIgnoresUriQueryFragmentAndEncodedWhitespace() {
        assertEquals(SystemId.GBC, SystemDescriptor.fromFilename("content://prov/roms/Crystal.gbc?inline=1")?.id)
        assertEquals(SystemId.NDS, SystemDescriptor.fromFilename("file:///sd/Platinum.nds#v1")?.id)
        assertEquals(SystemId.GB, SystemDescriptor.fromFilename("file:///sd/Red.gb%20")?.id)
        // An encoded '#' or '?' is part of the name, not a fragment or query.
        assertEquals(SystemId.GBA, SystemDescriptor.fromFilename("content://prov/document/Pokemon%20%231.gba")?.id)
        assertNull(SystemDescriptor.fromFilename("content://prov/roms/Crystal.gbc%3Fx.sav"))
    }

    @Test
    fun plainFilenamesKeepHashPlusAndLiteralPercent() {
        assertEquals(SystemId.GBA, SystemDescriptor.fromFilename("Pokemon #1.gba")?.id)
        assertEquals(SystemId.GBC, SystemDescriptor.fromFilename("Crystal+.gbc")?.id)
        assertEquals(SystemId.GBC, SystemDescriptor.fromFilename("Pokemon 100%.gbc")?.id)
        assertEquals(SystemId.GBA, SystemDescriptor.fromFilename("Pokemon ?.gba")?.id)
        assertEquals("Pokemon #1.gba", SystemDescriptor.lastNameSegment("Pokemon #1.gba"))
    }

    @Test
    fun lastNameSegmentKeepsColonsThatBelongToTheFileName() {
        val name = "Pokemon FireRed: Rocket Edition.gba"
        val encoded = "Pokemon%20FireRed%3A%20Rocket%20Edition.gba"
        for (source in listOf(
            name,
            "/sd/ROMs/$name",
            "C:\\roms\\$name",
            "primary:$name",
            "primary:ROMs/$name",
            "file:///sd/ROMs/$encoded",
            "content://prov/document/primary%3A$encoded",
            "content://prov/document/primary%3AROMs%2F$encoded",
            "content://prov/document/1A2B-3C4D%3A$encoded",
            "content://prov/document/raw%3A%2Fstorage%2F$encoded",
            "content://prov/tree/primary%3AROMs/document/primary%3AROMs%2F$encoded?inline=1",
            "content://prov/document/$encoded"
        )) {
            assertEquals(source, name, SystemDescriptor.lastNameSegment(source))
        }
        // Only a SAF document id has a volume; elsewhere the text before ':' is part of the name.
        assertEquals("FireRed:Rocket.gba", SystemDescriptor.lastNameSegment("content://prov/roms/FireRed%3ARocket.gba"))
        assertEquals("Red.gb", SystemDescriptor.lastNameSegment("content://prov/document/primary%3ARed.gb"))
        assertEquals("1234", SystemDescriptor.lastNameSegment("content://prov/document/msf%3A1234"))
        assertNull(SystemDescriptor.lastNameSegment("content://prov/document/primary%3A"))
        assertNull(SystemDescriptor.lastNameSegment("content://prov/"))
    }

    @Test
    fun decodePercentEscapesIsSafeForLiteralPercentPlusAndUtf8() {
        assertEquals("Pokemon 100%.gba", SystemDescriptor.decodePercentEscapes("Pokemon 100%.gba"))
        assertEquals("Crystal+.gbc", SystemDescriptor.decodePercentEscapes("Crystal+.gbc"))
        assertEquals("primary:ROMs/.gbc", SystemDescriptor.decodePercentEscapes("primary%3AROMs%2F.gbc"))
        assertEquals("My Game.gba", SystemDescriptor.decodePercentEscapes("My%20Game.gba"))
        assertEquals("Pok\u00e9mon.gba", SystemDescriptor.decodePercentEscapes("Pok%C3%A9mon.gba"))
        assertEquals("100%", SystemDescriptor.decodePercentEscapes("100%"))
        assertEquals("%4", SystemDescriptor.decodePercentEscapes("%4"))
        assertEquals("%zz.gba", SystemDescriptor.decodePercentEscapes("%zz.gba"))
        // A run that is not valid UTF-8 stays literal instead of becoming U+FFFD.
        assertEquals("%C3.gba", SystemDescriptor.decodePercentEscapes("%C3.gba"))
    }
}
