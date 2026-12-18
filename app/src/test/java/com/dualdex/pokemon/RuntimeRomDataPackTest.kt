package com.dualdex.pokemon

import com.dualdex.companion.CompanionViewModel
import com.dualdex.emulator.LibretroCoreCoordinator
import com.dualdex.emulator.RomIdentity
import com.dualdex.emulator.bindSyntheticRom
import com.dualdex.emulator.syntheticRomBridge
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.rowe.RoweDataPack
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.pokemon.unbound.UnboundSpeciesTable
import com.dualdex.romhack.RomCompatibility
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

    @Test
    fun defaultReviewedConfigsRegistersRoweExactHashAndPermitsExactSessionHydration() {
        val configs = RuntimeRomPackHydrator.defaultReviewedConfigs()
        val roweConfig = configs[RoweDataPack.ROM_SHA256.lowercase()]
        assertNotNull("defaultReviewedConfigs must contain R.O.W.E. exact SHA-256", roweConfig)
        assertEquals(RoweDataPack.runtimeTableConfig(), roweConfig)
        assertEquals(RoweDataPack.FORM_POINTER_TABLE_ADDRESS, roweConfig?.formPointerTableAddress)

        val roweProfile = RomHackProfile(
            id = "rowe",
            name = "Pokemon R.O.W.E. v2.1.9.1",
            baseGame = "Emerald",
            gameId = 10,
            engine = "pokeemerald-expansion",
            hasPhysSpecSplit = true,
            steelResistsGhostDark = false,
            isVerified = true,
            memoryLayoutVerified = true,
            sha256Hashes = listOf(RoweDataPack.ROM_SHA256),
            gameDataPackId = RoweDataPack.id
        )
        assertTrue(GameDataPackRegistry.permitsRuntimeTables(roweProfile))

        val rowePack = RuntimeRomDataPack(
            romSha256 = RoweDataPack.ROM_SHA256,
            id = "rowe_2_1_9_1_runtime",
            generation = 9,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            speciesById = mapOf(252 to SpeciesInfo(252, "Treecko", PokemonType.GRASS)),
            movesById = emptyMap(),
            itemsById = emptyMap(),
            typeChart = null
        )
        try {
            GameDataPackRegistry.registerRuntimePack(RoweDataPack.ROM_SHA256, rowePack, roweProfile.id) { true }
            assertSame(rowePack, GameDataPackRegistry.resolveForSession(roweProfile, RoweDataPack.ROM_SHA256))
            // Mismatched hash must still fail closed to unverified and never return a runtime pack.
            assertEquals("unverified", GameDataPackRegistry.resolveForSession(roweProfile, "0".repeat(64)).id)
        } finally {
            GameDataPackRegistry.clearRuntimePack(RoweDataPack.ROM_SHA256)
        }
        // Without an active hydrated pack, falls back to static RoweDataPack on exact hash.
        assertSame(RoweDataPack, GameDataPackRegistry.resolveForSession(roweProfile, RoweDataPack.ROM_SHA256))
    }

    @Test
    fun reviewedRomConfigsAssemblesModularEntriesAndRejectsInvalidOrDuplicateHashes() {
        val (_, configA) = fixture(expansion = true)
        val (_, configB) = fixture(expansion = false)
        val hashA = "A".repeat(64)
        val hashB = "b".repeat(64)

        val assembled = ReviewedRomConfigs.assemble(
            listOf(
                ReviewedRomConfigs.Entry(id = "hack_a", sha256 = hashA, configProvider = { configA }),
                ReviewedRomConfigs.Entry(id = "hack_b", sha256 = hashB, configProvider = { configB })
            )
        )
        assertEquals(setOf(hashA.lowercase(), hashB), assembled.keys)
        assertEquals(configA, assembled[hashA.lowercase()])
        assertEquals(configB, assembled[hashB])

        // Invalid SHA-256 fails closed.
        assertThrows(IllegalArgumentException::class.java) {
            ReviewedRomConfigs.assemble(
                listOf(ReviewedRomConfigs.Entry(id = "bad_hash", sha256 = "not-a-sha256", configProvider = { configA }))
            )
        }

        // Duplicate SHA-256 across entries (even differing in case) fails closed.
        assertThrows(IllegalArgumentException::class.java) {
            ReviewedRomConfigs.assemble(
                listOf(
                    ReviewedRomConfigs.Entry(id = "hack_a", sha256 = hashA, configProvider = { configA }),
                    ReviewedRomConfigs.Entry(id = "hack_dup", sha256 = hashA.lowercase(), configProvider = { configB })
                )
            )
        }
    }

    @Test
    fun vanillaGen3HydrationMapsInternalRow277ToNationalDex252WithoutMisidentification() {
        val speciesCount = 412
        val moveCount = 17
        val speciesOff = 0x200
        val speciesNamesOff = 0x4000
        val movesOff = 0x6000
        val moveNamesOff = 0x6400
        val rom = ByteArray(0x8000)

        // Populate vanilla Gen 3 rows: 1..251 (Kanto/Johto) and 277..411 (Hoenn);
        // leave rows 252..276 all-zero as in FireRed/Emerald ROMs.
        for (rowId in (1..251) + (277..411)) {
            val row = speciesOff + rowId * 28
            val name = when (rowId) {
                1 -> "Bulbasaur"
                251 -> "Celebi"
                277 -> "Treecko"
                305 -> "Swellow"
                392 -> "Ralts"
                411 -> "Chimecho"
                else -> "Mon$rowId"
            }
            val type1 = when (rowId) {
                277 -> 0x0C // Grass
                305 -> 0x00 // Normal
                392, 411 -> 0x0E // Psychic
                else -> 0x00
            }
            val type2 = when (rowId) {
                305 -> 0x02 // Flying
                else -> type1
            }
            byteArrayOf(40, 45, 35, 70, 65, 55, type1.toByte(), type2.toByte()).copyInto(rom, row)
            putTextWithDigits(rom, speciesNamesOff + rowId * 11, name)
        }
        for (moveId in 1 until moveCount) {
            val row = movesOff + moveId * 12
            byteArrayOf(35, 0x00, 95, 35).copyInto(rom, row + 1)
            putTextWithDigits(rom, moveNamesOff + moveId * 13, "Move$moveId")
        }

        val vanillaConfig = RuntimeRomTableConfig(
            tables = RuntimeRomTableSpec(
                id = "vanilla_emerald_fixture",
                species = SpeciesTableSpec(
                    baseStatsAddress = address(speciesOff),
                    baseStatsStride = 28,
                    count = speciesCount,
                    namesAddress = address(speciesNamesOff),
                    namesStride = 11
                ),
                moves = MoveTableSpec(
                    movesAddress = address(movesOff),
                    movesStride = 12,
                    count = moveCount,
                    categoryRule = MoveCategoryRule.BY_TYPE_GEN3,
                    namesAddress = address(moveNamesOff),
                    namesStride = 13
                ),
                layoutVersion = TableLayoutVersion.GEN3_VANILLA_BYTE
            ),
            generation = 3,
            hasFairyType = false,
            hasPhysicalSpecialSplit = false,
            steelResistsGhostDark = true
        )

        val pack = hydrate(RuntimeRomPackHydrator(), rom, vanillaConfig)

        // Internal ROM row lookup (used by GBA RAM party/battle structs)
        assertEquals("Bulbasaur", pack.getSpecies(1)?.name)
        assertEquals("Celebi", pack.getSpecies(251)?.name)
        assertNull("Empty Gen 3 slot 252 must not resolve as a species", pack.getSpecies(252))
        assertEquals("Treecko", pack.getSpecies(277)?.name)
        assertEquals(PokemonType.GRASS, pack.getSpecies(277)?.type1)
        assertEquals("Swellow", pack.getSpecies(305)?.name)
        assertEquals("Chimecho", pack.getSpecies(411)?.name)

        // National Dex lookup (used by Pokédex)
        assertEquals("Bulbasaur", pack.getSpeciesByNationalDex(1)?.name)
        assertEquals("Celebi", pack.getSpeciesByNationalDex(251)?.name)
        assertEquals("Treecko", pack.getSpeciesByNationalDex(252)?.name)
        assertEquals(277, pack.getSpeciesByNationalDex(252)?.id)
        assertEquals("Swellow", pack.getSpeciesByNationalDex(277)?.name)
        assertEquals(305, pack.getSpeciesByNationalDex(277)?.id)
        assertEquals("Ralts", pack.getSpeciesByNationalDex(280)?.name)
        assertEquals(392, pack.getSpeciesByNationalDex(280)?.id)
        assertEquals("Chimecho", pack.getSpeciesByNationalDex(358)?.name)
        assertEquals(411, pack.getSpeciesByNationalDex(358)?.id)

        // Bidirectional helper checks
        assertEquals(252, pack.nationalDexForSpecies(277))
        assertEquals(277, pack.romSpeciesIdForNationalDex(252))
        assertEquals(358, pack.nationalDexForSpecies(411))
        assertEquals(411, pack.romSpeciesIdForNationalDex(358))
        assertNull(pack.nationalDexForSpecies(252))
    }

    @Test
    fun companionViewModelDropsRetainedHydratedPackOnCoreUnloadAndRomSwitch() {
        val (rom, config) = fixture(expansion = false)
        val pack = hydrate(RuntimeRomPackHydrator(), rom, config)
        val hash = pack.romSha256
        val profile = RomHackProfile(
            id = "fixture_cfru",
            name = "Fixture CFRU",
            baseGame = "FireRed",
            gameId = 2,
            engine = "CFRU",
            hasPhysSpecSplit = true,
            isVerified = true,
            memoryLayoutVerified = true,
            sha256Hashes = listOf(hash)
        )
        val identityA = RomIdentity(hash, "Fixture CFRU A", md5 = "a".repeat(32))
        val identityB = RomIdentity("b".repeat(64), "Fixture CFRU B", md5 = "b".repeat(32))
        val core = LibretroCoreCoordinator(bridge = syntheticRomBridge())
        val vm = CompanionViewModel(coreCoordinator = core)

        fun awaitWatcherGeneration(expectedGeneration: Long) {
            val deadlineNs = System.nanoTime() + 2_000_000_000L
            while (vm.observedCoreGeneration() != expectedGeneration && System.nanoTime() < deadlineNs) {
                Thread.sleep(5L)
            }
            assertEquals(
                "generationWatcherJob did not observe core generation $expectedGeneration",
                expectedGeneration,
                vm.observedCoreGeneration()
            )
        }

        try {
            // 1. Load ROM A and register its hydrated pack bound to the core's load token.
            bindSyntheticRom(core, identityA)
            val loadTokenA = core.raRom.value
            assertNotNull(loadTokenA)
            GameDataPackRegistry.registerRuntimePack(hash, pack, profile.id) {
                core.raRom.value === loadTokenA
            }
            vm.setRomSession(RomCompatibility.verified(profile, hash), identityA)
            assertSame(pack, vm.activeGameDataPack)

            // Start ONLY generationWatcherJob (no pollingJob / zero pollTick calls) and assert
            // directly on retainedGameDataPackForTest() (bypassing getter reconciliation) so the
            // watcher itself is proven to preserve same-ROM state transitions and clear on unload/switch.
            vm.startGenerationWatcherOnlyForTest()
            awaitWatcherGeneration(core.stateGeneration)

            // 1b. Same-ROM core state transitions (reset, save-state load, SRAM load) advance
            // stateGeneration without unloading or switching the ROM and MUST preserve the
            // retained RuntimeRomDataPack strictly inside generationWatcherJob.
            core.resetCore()
            awaitWatcherGeneration(core.stateGeneration)
            assertSame("resetCore with active watcher must preserve retained pack", pack, vm.retainedGameDataPackForTest())

            core.loadState("synthetic.ss0")
            awaitWatcherGeneration(core.stateGeneration)
            assertSame("loadState with active watcher must preserve retained pack", pack, vm.retainedGameDataPackForTest())

            core.loadSaveRam("synthetic.sav")
            awaitWatcherGeneration(core.stateGeneration)
            assertSame("loadSaveRam with active watcher must preserve retained pack", pack, vm.retainedGameDataPackForTest())

            // 1c. Refreshing PC Boxes on the same bound ROM must NOT discard the hydrated pack.
            vm.refreshPcBox(0)
            val pcDeadline = System.nanoTime() + 2_000_000_000L
            while (vm.pcBoxSnapshot.value.availability == PcBoxAvailability.LOADING && System.nanoTime() < pcDeadline) {
                Thread.sleep(5L)
            }
            assertSame("refreshPcBox on matching ROM must preserve retained pack", pack, vm.retainedGameDataPackForTest())

            // Verify Gen3VanillaDataPack maps between National Dex and Gen III ROM rows consistently.
            assertEquals(277, Gen3VanillaDataPack.romSpeciesIdForNationalDex(252)) // Treecko
            assertEquals(305, Gen3VanillaDataPack.romSpeciesIdForNationalDex(277)) // Swellow
            assertEquals(411, Gen3VanillaDataPack.romSpeciesIdForNationalDex(358)) // Chimecho
            assertEquals("Treecko", Gen3VanillaDataPack.getSpeciesByRomSpeciesId(277)?.name)
            assertEquals(PokemonType.GRASS, Gen3VanillaDataPack.getSpeciesByRomSpeciesId(277)?.type1)
            assertEquals("Swellow", Gen3VanillaDataPack.getSpeciesByRomSpeciesId(305)?.name)
            assertNull(Gen3VanillaDataPack.getSpeciesByRomSpeciesId(252))

            // 2. Unloading the core while only the watcher is running must drop the retained
            // RuntimeRomDataPack BEFORE calling the activeGameDataPack getter.
            core.unloadRom()
            awaitWatcherGeneration(core.stateGeneration)
            assertNotSame(pack, vm.retainedGameDataPackForTest())
            assertSame(ModernDataPack, vm.retainedGameDataPackForTest())
            assertSame(ModernDataPack, vm.activeGameDataPack)

            // 3. Reload ROM A, then switch directly to ROM B on the core while only the watcher is
            // running: retained pack for A must be invalidated directly by the watcher.
            bindSyntheticRom(core, identityA)
            val loadTokenA2 = core.raRom.value
            GameDataPackRegistry.registerRuntimePack(hash, pack, profile.id) {
                core.raRom.value === loadTokenA2
            }
            vm.setRomSession(RomCompatibility.verified(profile, hash), identityA)
            awaitWatcherGeneration(core.stateGeneration)
            assertSame(pack, vm.retainedGameDataPackForTest())

            bindSyntheticRom(core, identityB)
            awaitWatcherGeneration(core.stateGeneration)
            assertNotSame(pack, vm.retainedGameDataPackForTest())
            assertSame(ModernDataPack, vm.retainedGameDataPackForTest())
            assertSame(ModernDataPack, vm.activeGameDataPack)
        } finally {
            vm.stopPolling()
            GameDataPackRegistry.clearRuntimePack(hash)
        }
    }

    @Test
    fun staleSameRomPcBoxRefreshReachesGenerationBranchWithoutEvictingHydratedPack() {
        val (rom, config) = fixture(expansion = false)
        val pack = hydrate(RuntimeRomPackHydrator(), rom, config)
        val hash = pack.romSha256
        val profile = RomHackProfile(
            id = "fixture_cfru",
            name = "Fixture CFRU",
            baseGame = "FireRed",
            gameId = 2,
            engine = "CFRU",
            hasPhysSpecSplit = true,
            isVerified = true,
            memoryLayoutVerified = true,
            sha256Hashes = listOf(hash)
        )
        val identity = RomIdentity(hash, "Fixture CFRU A", md5 = "a".repeat(32))
        var pcBoxReadCalls = 0
        val core = object : LibretroCoreCoordinator(bridge = syntheticRomBridge()) {
            override fun readPcBoxFromCore(gameId: Int, boxIndex: Int): PcBoxSnapshot {
                pcBoxReadCalls++
                return PcBoxSnapshot.unavailable(PcBoxAvailability.UNREADABLE)
            }
        }
        // Intentionally do NOT start generationWatcherJob so pcBoxRequest cannot be cleared
        // before refreshPcBox acquires the core lock; this deterministically exercises the
        // `loaded.coreGeneration != request.coreGeneration` branch inside refreshPcBox().
        val vm = CompanionViewModel(coreCoordinator = core)

        try {
            bindSyntheticRom(core, identity)
            val loadToken = core.raRom.value
            assertNotNull(loadToken)
            GameDataPackRegistry.registerRuntimePack(hash, pack, profile.id) {
                core.raRom.value === loadToken
            }
            vm.setRomSession(RomCompatibility.verified(profile, hash), identity)
            assertSame(pack, vm.retainedGameDataPackForTest())

            // Deterministically advance core generation on the same bound ROM AFTER refreshPcBox
            // captures PcBoxRequest(gen1) and BEFORE coordinator.executeExclusive(50L) acquires
            // the uncontested lock — zero thread-timing race or 50ms timeout flakiness.
            val hookInvoked = java.util.concurrent.CountDownLatch(1)
            vm.onBeforePcBoxExecuteForTest = {
                core.resetCore()
                hookInvoked.countDown()
            }

            vm.refreshPcBox(0)
            assertTrue(hookInvoked.await(5, java.util.concurrent.TimeUnit.SECONDS))

            val deadline = System.nanoTime() + 2_000_000_000L
            while (vm.pcBoxSnapshot.value.availability == PcBoxAvailability.LOADING && System.nanoTime() < deadline) {
                Thread.sleep(5L)
            }
            assertEquals(
                "Stale same-ROM PC Box refresh must reach stale-generation branch (UNSUPPORTED)",
                PcBoxAvailability.UNSUPPORTED,
                vm.pcBoxSnapshot.value.availability
            )
            assertEquals("Stale same-ROM refresh must perform zero native PC Box reads", 0, pcBoxReadCalls)
            assertSame(
                "Stale same-ROM PC Box refresh must preserve hydrated pack",
                pack,
                vm.retainedGameDataPackForTest()
            )
        } finally {
            vm.onBeforePcBoxExecuteForTest = null
            GameDataPackRegistry.clearRuntimePack(hash)
        }
    }

    private fun putTextWithDigits(rom: ByteArray, offset: Int, text: String) {
        for ((index, char) in text.withIndex()) {
            rom[offset + index] = when (char) {
                in 'A'..'Z' -> 0xBB + (char - 'A')
                in 'a'..'z' -> 0xD5 + (char - 'a')
                in '0'..'9' -> 0xA1 + (char - '0')
                ' ' -> 0
                else -> error("Unsupported fixture glyph: $char")
            }.toByte()
        }
        rom[offset + text.length] = 0xFF.toByte()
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
