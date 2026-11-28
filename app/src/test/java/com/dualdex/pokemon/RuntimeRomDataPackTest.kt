package com.dualdex.pokemon

import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.pokemon.unbound.UnboundSpeciesTable
import com.dualdex.romhack.RomHackProfile
import java.io.File
import java.io.RandomAccessFile
import org.junit.Assert.*
import org.junit.Test

class RuntimeRomDataPackTest {
    @Test
    fun expansionHydratesPackedMovesPointerNamesInlineItemsAndFixedPointChart() {
        val (rom, config) = fixture(expansion = true)
        val pack = hydrate(RuntimeRomPackHydrator(), rom, config)

        assertEquals("Sylveon", pack.getSpecies(1)?.name)
        assertEquals(PokemonType.FAIRY, pack.getSpeciesByName(" sYLVeOn ")?.type1)
        assertEquals(PokemonType.STELLAR, pack.getSpecies(1)?.type2)
        assertEquals(65, pack.getSpecies(1)?.baseHP)
        assertEquals(300, pack.getMoveByName(" light of RUIN ")?.power)
        assertEquals(MoveCategory.SPECIAL, pack.getMove(1)?.category)
        assertEquals(20, pack.getMove(1)?.pp)
        assertEquals(RuntimeItemEntry(1, "Master Ball"), pack.getItem(1))
        assertEquals("Master Ball", pack.getItemName(1))
        assertTrue(pack.hasFairyType)
        assertTrue(pack.hasStellarType)
        assertTrue(pack.hasPhysicalSpecialSplit)
        assertTrue(pack.isSpeciesAuthoritative(1))
        assertTrue(pack.isMoveAuthoritative(1))
        assertFalse(pack.isSpeciesAuthoritative(25))
        assertFalse(pack.isMoveAuthoritative(33))
        assertFalse(pack.allowGlobalFallback)
        assertNull(pack.getSpeciesByName("Pikachu"))
        assertNull(pack.getMoveByName("Tackle"))
        assertNull(pack.getItem(90))
        assertEquals("Unknown Species #25", pack.resolveSpecies(25).name)
        assertEquals("Unknown Move #33", pack.resolveMove(33).name)
        assertEquals(2.0, pack.getEffectiveness(PokemonType.FAIRY, PokemonType.DRAGON), 0.0)
        assertEquals(0.0, pack.getEffectiveness(PokemonType.DRAGON, PokemonType.FAIRY), 0.0)
    }

    @Test
    fun cfruHydratesByteFieldsAndBothNeutralMatrixEncodings() {
        for (neutral in listOf(1, 10)) {
            val (rom, config) = fixture(expansion = false, cfruNeutral = neutral)
            val pack = hydrate(RuntimeRomPackHydrator(), rom, config)
            assertEquals(65, pack.getSpeciesByName("CLEFAIRY")?.baseHP)
            assertEquals(PokemonType.FAIRY, pack.getSpecies(1)?.type1)
            assertEquals(PokemonType.FAIRY, pack.getMove(1)?.type)
            assertEquals(75, pack.getMoveByName("moonblast")?.power)
            assertEquals(MoveCategory.SPECIAL, pack.getMove(1)?.category)
            assertEquals("Master Ball", pack.getItemName(1))
            assertEquals(2.0, pack.getEffectiveness(PokemonType.FAIRY, PokemonType.DRAGON), 0.0)
            assertEquals(0.5, pack.getEffectiveness(PokemonType.DARK, PokemonType.STEEL), 0.0)
            assertEquals(1.0, pack.getEffectiveness(PokemonType.GHOST, PokemonType.STEEL), 0.0)
        }
    }

    @Test
    fun activeHashIsIsolatedAndInactivePacksAreEvictedInLruOrder() {
        val (rom, config) = fixture(expansion = true)
        val hydrator = RuntimeRomPackHydrator()
        val original = hydrate(hydrator, rom, config)
        val otherRom = rom.copyOf().apply { this[SPECIES + 32] = 87 }
        val other = hydrate(hydrator, otherRom, config)
        assertNotEquals(original.romSha256, other.romSha256)
        assertEquals(87, other.getSpecies(1)?.baseHP)
        assertNull(hydrator.activePackFor(original.romSha256))
        assertSame(other, hydrator.activePackFor(other.romSha256.uppercase()))
        assertNull(hydrator.activePackFor("0".repeat(64)))

        hydrator.clearActive()
        assertNull(hydrator.activePackFor(other.romSha256))
        assertSame(original, hydrate(hydrator, rom, config))
        for (marker in 1..3) {
            hydrate(hydrator, rom.copyOf().apply { this[0] = marker.toByte() }, config)
        }
        assertSame(original, hydrate(hydrator, rom, config))
        assertNotSame(other, hydrate(hydrator, otherRom, config))
        hydrator.clearAll()
        assertNull(hydrator.activePackFor(other.romSha256))
        assertNotSame(original, hydrate(hydrator, rom, config))
    }

    @Test
    fun corruptTruncatedMismatchedAndOversizedInputsFailClosed() {
        val (rom, config) = fixture(expansion = true)
        val hydrator = RuntimeRomPackHydrator()
        val pack = hydrate(hydrator, rom, config)
        val malformed = listOf(
            rom.copyOf(SPECIES + 10),
            rom.copyOf().apply { this[SPECIES + 32 + 6] = 0x7F },
            rom.copyOf().apply { putWord(this, ITEMS + 56 + 0x0C, 0x02000400) },
            rom.copyOf().apply { this[CHART + (21 + 1) * 2 + 1] = 0x7F },
            ByteArray(RuntimeRomPackHydrator.MAX_ROM_BYTES + 1)
        )
        for (invalid in malformed) {
            assertTrue(hydrator.hydrate(invalid, config) is HydrationResult.Unavailable)
            assertNull(hydrator.activePackFor(pack.romSha256))
        }

        assertTrue(hydrator.hydrate(rom, config, "0".repeat(64)) is HydrationResult.Unavailable)
        // A different spec for the same SHA must be validated even after a successful cache hit.
        val invalidSpec = config.copy(tables = config.tables.copy(layoutRevisionId = "bad"))
        assertTrue(hydrator.hydrate(rom, invalidSpec) is HydrationResult.Unavailable)
        assertNull(hydrator.activePackFor(pack.romSha256))

        val file = File.createTempFile("runtime-pack-fixture", ".gba")
        try {
            file.writeBytes(rom)
            assertSame(pack, (hydrator.hydrate(file, config, pack.romSha256.uppercase()) as HydrationResult.Success).pack)
            RandomAccessFile(file, "rw").use { it.setLength(RuntimeRomPackHydrator.MAX_ROM_BYTES.toLong() + 1) }
            assertTrue(hydrator.hydrate(file, config) is HydrationResult.Unavailable)
            assertTrue(file.delete())
            assertTrue(hydrator.hydrate(file, config) is HydrationResult.Unavailable)
        } finally {
            file.delete()
        }
    }

    @Test
    fun vanillaTriplesUseNeutralForUnlistedPairsAndRejectConflicts() {
        val (rom, config) = fixture(expansion = false)
        val triples = byteArrayOf(0, 5, 5, 10, 12, 20, -2, -2, 0, 0, 7, 0, -1, -1, 0)
        triples.copyInto(rom, CHART)
        val tripleConfig = config.copy(typeChart = RuntimeTypeChartSpec(
            address(CHART), triples.size / 3, RuntimeTypeChartEncoding.GEN3_TRIPLES
        ))
        val hydrator = RuntimeRomPackHydrator()
        val pack = hydrate(hydrator, rom, tripleConfig)
        assertEquals(0.0, pack.getEffectiveness(PokemonType.NORMAL, PokemonType.GHOST), 0.0)
        assertEquals(1.0, pack.getEffectiveness(PokemonType.FIRE, PokemonType.WATER), 0.0)
        rom[CHART + 10] = 5
        assertTrue(hydrator.hydrate(rom, tripleConfig) is HydrationResult.Unavailable)
        assertNull(hydrator.activePackFor(pack.romSha256))
    }

    @Test
    fun defaultsUseConfiguredMechanicsAndThePackCopiesInputMaps() {
        val species = mutableMapOf(1 to SpeciesInfo(1, "Test", PokemonType.GRASS))
        val pack = RuntimeRomDataPack(
            "0".repeat(64), "test", 3, false, false,
            species, emptyMap(), emptyMap(), null, Gen3VanillaDataPack
        )
        species.clear()
        assertEquals("Test", pack.getSpecies(1)?.name)
        assertEquals(0.5, pack.getEffectiveness(PokemonType.GHOST, PokemonType.STEEL), 0.0)
        assertEquals(1.0, pack.getEffectiveness(PokemonType.DRAGON, PokemonType.FAIRY), 0.0)

        val (rom, config) = fixture(expansion = false)
        val modern = hydrate(RuntimeRomPackHydrator(), rom, config.copy(typeChart = null))
        assertEquals(1.0, modern.getEffectiveness(PokemonType.GHOST, PokemonType.STEEL), 0.0)
        assertEquals(0.0, modern.getEffectiveness(PokemonType.DRAGON, PokemonType.FAIRY), 0.0)
    }

    @Test
    fun registryKeepsPinnedPacksAndReleasesTheSessionBindingOnUnload() {
        val (rom, config) = fixture(expansion = false)
        val pack = hydrate(RuntimeRomPackHydrator(), rom, config)
        val hash = pack.romSha256
        val profile = RomHackProfile(id = "fixture", name = "Test", baseGame = "FireRed", gameId = 2, engine = "CFRU")
        val vanilla = RomHackProfile.DEFAULT_FIRERED
        val hns = profile.copy(gameDataPackId = "heart_and_soul")
        val unbound = profile.copy(gameDataPackId = "unbound_exact")
        try {
            GameDataPackRegistry.registerRuntimePack(hash.uppercase(), pack)
            assertSame(ModernDataPack, GameDataPackRegistry.getForProfile(profile))
            assertSame(ModernDataPack, GameDataPackRegistry.resolveForSession(profile, "0".repeat(64)))
            assertSame(pack, GameDataPackRegistry.getForProfile(profile, hash))
            assertSame(Gen3VanillaDataPack, GameDataPackRegistry.resolveForSession(vanilla, hash))
            assertSame(HeartAndSoul205DataPack, GameDataPackRegistry.resolveForSession(hns, hash))
            assertEquals("unverified", GameDataPackRegistry.resolveForSession(unbound, hash).id)
            assertSame(UnboundDataPack, GameDataPackRegistry.getForProfile(unbound, UnboundSpeciesTable.ROM_SHA256))

            var loaded = true
            GameDataPackRegistry.registerRuntimePack(hash, pack, vanilla.id) { loaded }
            assertSame(pack, GameDataPackRegistry.resolveForSession(vanilla, hash))
            assertSame(ModernDataPack, GameDataPackRegistry.resolveForSession(profile, hash))
            loaded = false
            assertSame(Gen3VanillaDataPack, GameDataPackRegistry.resolveForSession(vanilla, hash))
            loaded = true
            assertSame(Gen3VanillaDataPack, GameDataPackRegistry.resolveForSession(vanilla, hash))
        } finally {
            GameDataPackRegistry.clearRuntimePack(hash)
        }
    }

    private fun hydrate(hydrator: RuntimeRomPackHydrator, rom: ByteArray, config: RuntimeRomTableConfig): RuntimeRomDataPack {
        val result = hydrator.hydrate(rom, config)
        assertTrue(result.toString(), result is HydrationResult.Success)
        return (result as HydrationResult.Success).pack
    }

    private fun fixture(expansion: Boolean, cfruNeutral: Int = 10): Pair<ByteArray, RuntimeRomTableConfig> {
        val rom = ByteArray(0x4000)
        val speciesStride = if (expansion) 32 else 28
        val moveStride = if (expansion) 32 else 12
        val itemStride = if (expansion) 56 else 44
        val fairy = if (expansion) 19 else 23
        val dragon = if (expansion) 17 else 16
        val dark = if (expansion) 18 else 17
        val steel = if (expansion) 9 else 8
        val dimension = if (expansion) 21 else 24

        for (id in 1 until COUNT) {
            val species = SPECIES + id * speciesStride
            byteArrayOf(65, 60, 65, 60, 110, 130.toByte(), fairy.toByte(), (if (expansion) 20 else fairy).toByte())
                .copyInto(rom, species)
            val speciesName = if (id == 1) (if (expansion) "Sylveon" else "Clefairy") else "Test Mon"
            val moveName = if (id == 1) (if (expansion) "Light of Ruin" else "Moonblast") else "Test Move"
            val move = MOVES + id * moveStride
            if (expansion) {
                val speciesText = TEXT + id * 32
                val moveText = TEXT + 0x200 + id * 32
                putText(rom, speciesText, speciesName)
                putWord(rom, species + 16, address(speciesText).toInt())
                putText(rom, moveText, moveName)
                putWord(rom, move, address(moveText).toInt())
                putHalfWord(rom, move + 0x0A, (300 shl 7) or (1 shl 5) or fairy)
                putHalfWord(rom, move + 0x0C, 100)
                rom[move + 0x0E] = 20
            } else {
                putText(rom, SPECIES_NAMES + id * 11, speciesName)
                putText(rom, MOVE_NAMES + id * 13, moveName)
                byteArrayOf(75, fairy.toByte(), 100, 15).copyInto(rom, move + 1)
                rom[move + 10] = 1
            }
        }

        val description = TEXT + 0x400
        putText(rom, description, "Test Description")
        val item = ITEMS + itemStride
        putText(rom, item + if (expansion) 0x14 else 0, "Master Ball")
        putWord(rom, item + if (expansion) 0x0C else 0x14, address(description).toInt())

        fun cell(attack: Int, defend: Int, multiplier: Int) {
            val index = attack * dimension + defend
            if (expansion) putHalfWord(rom, CHART + index * 2, multiplier * 0x1000 / 10)
            else rom[CHART + index] = (if (multiplier == 10) cfruNeutral else multiplier).toByte()
        }
        for (attack in 0 until dimension) {
            for (defend in 0 until dimension) cell(attack, defend, 10)
        }
        cell(fairy, dragon, 20)
        cell(dragon, fairy, 0)
        cell(dark, steel, 5)

        return rom to RuntimeRomTableConfig(
            tables = RuntimeRomTableSpec(
                id = if (expansion) "expansion_v1_9_fixture" else "cfru_fixture",
                species = SpeciesTableSpec(
                    address(SPECIES), speciesStride, COUNT,
                    namesAddress = if (expansion) null else address(SPECIES_NAMES),
                    inlineNameOffset = if (expansion) 16 else null,
                    inlineNameIsPointer = expansion
                ),
                moves = MoveTableSpec(
                    address(MOVES), moveStride, COUNT,
                    categoryRule = if (expansion) MoveCategoryRule.PACKED_BITFIELD else MoveCategoryRule.BYTE_FIELD,
                    splitOffset = if (expansion) null else 10,
                    namesAddress = if (expansion) null else address(MOVE_NAMES),
                    inlineNameOffset = if (expansion) 0 else null,
                    inlineNameIsPointer = expansion
                ),
                typeMapping = if (expansion) null else RuntimeRomTableReader.CFRU_TYPE_MAP,
                layoutVersion = if (expansion) TableLayoutVersion.EXPANSION_V1_9_BITFIELD
                    else TableLayoutVersion.GEN3_VANILLA_BYTE,
                items = ItemTableSpec(address(ITEMS), itemStride, count = 2)
            ),
            generation = if (expansion) 9 else 8,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            steelResistsGhostDark = false,
            typeChart = RuntimeTypeChartSpec(
                address(CHART), dimension,
                if (expansion) RuntimeTypeChartEncoding.EXPANSION_UQ4_12_MATRIX
                else RuntimeTypeChartEncoding.CFRU_BYTE_MATRIX
            ),
            hasStellarType = expansion
        )
    }

    private fun putText(rom: ByteArray, offset: Int, text: String) {
        for ((index, char) in text.withIndex()) {
            rom[offset + index] = when (char) {
                in 'A'..'Z' -> 0xBB + (char - 'A')
                in 'a'..'z' -> 0xD5 + (char - 'a')
                ' ' -> 0
                else -> error("Unsupported fixture glyph")
            }.toByte()
        }
        rom[offset + text.length] = 0xFF.toByte()
    }

    private fun putHalfWord(rom: ByteArray, offset: Int, value: Int) {
        rom[offset] = value.toByte()
        rom[offset + 1] = (value ushr 8).toByte()
    }

    private fun putWord(rom: ByteArray, offset: Int, value: Int) {
        putHalfWord(rom, offset, value)
        putHalfWord(rom, offset + 2, value ushr 16)
    }

    private fun address(offset: Int): Long = RuntimeRomTableReader.ROM_BASE + offset

    companion object {
        private const val COUNT = 16
        private const val SPECIES = 0x200
        private const val MOVES = 0x600
        private const val ITEMS = 0xA00
        private const val SPECIES_NAMES = 0xC00
        private const val MOVE_NAMES = 0xD00
        private const val CHART = 0x1000
        private const val TEXT = 0x1800
    }
}
