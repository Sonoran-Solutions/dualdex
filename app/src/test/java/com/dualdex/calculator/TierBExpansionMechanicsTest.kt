package com.dualdex.calculator

import com.dualdex.pokemon.GameDataPackRegistry
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.RuntimeRomDataPack
import com.dualdex.pokemon.SpeciesInfo
import com.dualdex.pokemon.rowe.RoweDataPack
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Kotlin side of the extended Expansion Tier-B mechanics: which requests are admitted, which exact
 * operands reach `expansion_tierb_calc_bundle.js`, and that anything unstated is refused. The bundle
 * tests execute the serialized request in the shipped asset under node and accept the response through
 * the production parser; the engine's roll arithmetic is pinned by
 * `tools/calc-bundler/test_expansion_tierb.js`.
 */
class TierBExpansionMechanicsTest {
    private val expansion = syntheticProfile("emerald_imperium_synthetic", "pokeemerald-expansion", 8, "a", cfru = false)
    private val cfru = syntheticProfile("radical_red_verified_synthetic", "CFRU", 7, "b", cfru = true)
    private val bundle = repoFile("app/src/main/assets/expansion_tierb_calc_bundle.js").readText()

    private fun syntheticProfile(id: String, engine: String, gameId: Int, shaDigit: String, cfru: Boolean) = RomHackProfile(
        id = id, name = id, baseGame = "Emerald", gameId = gameId, engine = engine, hasPhysSpecSplit = true,
        steelResistsGhostDark = false, cfruOffsets = cfru, sha256Hashes = listOf(shaDigit.repeat(64)),
        isVerified = true, memoryLayoutVerified = true, gameDataPackId = "modern"
    )

    private fun repoFile(path: String): File =
        generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }.map { File(it, path) }.first { it.isFile }

    private fun build(request: DamageCalculationRequest, profile: RomHackProfile = expansion): CalcRequestOutcome {
        val hash = profile.sha256Hashes.first()
        val trust = RuntimeRomTrust.from(RomCompatibility.verified(profile, hash), hash)
        return CalcRequestBoundary.build(profile, trust, request)
    }

    /** Both abilities and items stated (as neutral), so every extended mechanic has its context. */
    private fun stated(
        move: String,
        attacker: CalcPokemonInput = CalcPokemonInput("Sylveon"),
        defender: CalcPokemonInput = CalcPokemonInput("Snorlax"),
        field: CalcFieldInput = CalcFieldInput()
    ) = DamageCalculationRequest(
        attacker = attacker.copy(ability = attacker.ability ?: "None", item = attacker.item ?: "None"),
        defender = defender.copy(ability = defender.ability ?: "None", item = defender.item ?: "None"),
        move = CalcMoveInput(move),
        field = field
    )

    /** Nothing stated about abilities or items. */
    private fun bare(move: String, attacker: CalcPokemonInput = CalcPokemonInput("Sylveon")) =
        DamageCalculationRequest(attacker = attacker, defender = CalcPokemonInput("Snorlax"), move = CalcMoveInput(move))

    private fun operands(request: DamageCalculationRequest, profile: RomHackProfile = expansion): JSONObject {
        val outcome = build(request, profile)
        assertTrue("Expected Ready for $request, got $outcome", outcome is CalcRequestOutcome.Ready)
        val ready = outcome as CalcRequestOutcome.Ready
        assertEquals(CalcSupport.ESTIMATED, ready.verdict.support)
        val json = JSONObject(buildCalcRequestJson(ready.request)).getJSONObject("expansion")
        for (key in json.keys()) assertTrue("engine must know operand $key", bundle.contains("\"$key\""))
        return json
    }

    private fun assertRefused(reason: CalcLimitation, request: DamageCalculationRequest, profile: RomHackProfile = expansion) {
        val outcome = build(request, profile)
        assertTrue("Expected refusal for $request, got $outcome", outcome is CalcRequestOutcome.Refused)
        assertTrue(
            "Expected $reason, got ${(outcome as CalcRequestOutcome.Refused).verdict.blockingLimitations}",
            reason in outcome.verdict.blockingLimitations
        )
    }

    /** Loads the shipped assets in [DamageCalculator] order and answers one request per input line. */
    private fun runBundle(requests: List<String>): List<String> {
        val script = """
            const fs = require('fs'), vm = require('vm');
            for (const path of process.argv.slice(1)) vm.runInThisContext(fs.readFileSync(path, 'utf8'));
            const lines = fs.readFileSync(0, 'utf8').split('\n').filter(Boolean);
            process.stdout.write(lines.map(line => DualDexCalc.calculateDamage(line)).join('\n'));
        """.trimIndent()
        val assets = listOf("calc_bundle.js", "unbound_calc_bundle.js", "expansion_tierb_calc_bundle.js")
            .map { repoFile("app/src/main/assets/$it").path }
        val process = ProcessBuilder(listOf("node", "-e", script) + assets).redirectErrorStream(true).start()
        process.outputStream.bufferedWriter().use { it.write(requests.joinToString("\n")) }
        val output = process.inputStream.bufferedReader().readText()
        assertEquals(output.take(2000), 0, process.waitFor())
        return output.lines().also { assertEquals(requests.size, it.size) }
    }

    /** Kotlin request -> JSON -> shipped bundle -> production parser and authorization checks. */
    private fun execute(requests: List<DamageCalculationRequest>, profile: RomHackProfile = expansion): List<DamageCalculationResponse> {
        val ready = requests.map { request ->
            val outcome = build(request, profile)
            assertTrue("Expected Ready for $request, got $outcome", outcome is CalcRequestOutcome.Ready)
            outcome as CalcRequestOutcome.Ready
        }
        return ready.zip(runBundle(ready.map { buildCalcRequestJson(it.request) })).map { (outcome, json) ->
            CalcAuthorizedExecution.calculate(outcome.verdict) { parseCalcResponseJson(it, json) }.also {
                assertTrue("${it.error}: ${buildCalcRequestJson(outcome.request)}", it.success)
            }
        }
    }

    private fun execute(request: DamageCalculationRequest, profile: RomHackProfile = expansion) =
        execute(listOf(request), profile).single()

    private val effectMoves = mapOf(
        "Psyshock" to "TargetDefense", "Psystrike" to "TargetDefense", "Secret Sword" to "TargetDefense",
        "Body Press" to "BodyPress", "Foul Play" to "FoulPlay", "Sacred Sword" to "IgnoreTargetStages",
        "Darkest Lariat" to "IgnoreTargetStages", "Chip Away" to "IgnoreTargetStages",
        "Knock Off" to "KnockOff", "Acrobatics" to "Acrobatics", "Eruption" to "UserHpPower",
        "Water Spout" to "UserHpPower", "Flail" to "Flail", "Reversal" to "Flail", "Facade" to "Facade",
        "Brine" to "Brine", "Venoshock" to "Venoshock", "Hex" to "Hex", "Stored Power" to "StoredPower",
        "Power Trip" to "StoredPower", "Weather Ball" to "WeatherBall", "Earthquake" to "GrassyTerrainHalved",
        "Bulldoze" to "GrassyTerrainHalved", "Freeze-Dry" to "FreezeDry", "Flying Press" to "FlyingPress",
        "Seismic Toss" to "LevelDamage", "Night Shade" to "LevelDamage", "Super Fang" to "HalfTargetHp",
        "Dragon Rage" to "DragonRage", "Sonic Boom" to "SonicBoom"
    )
    private val multiHitMoves = mapOf(
        "Double Kick" to "Two", "Bonemerang" to "Two", "Dual Chop" to "Two", "Dual Wingbeat" to "Two",
        "Bullet Seed" to "TwoToFive", "Rock Blast" to "TwoToFive", "Scale Shot" to "TwoToFive", "Pin Missile" to "TwoToFive"
    )

    @Test
    fun `special moves reach the engine with their mechanic only when both abilities are stated`() {
        for ((moves, key) in listOf(effectMoves to "moveEffect", multiHitMoves to "multiHit")) {
            for ((move, wire) in moves) {
                assertEquals(move, wire, operands(stated(move)).getString(key))
                assertTrue("engine must know $wire", bundle.contains("\"$wire\""))
                val unstated = bare(move)
                assertRefused(CalcLimitation.TIER_B_MOVE_NOT_MODELLED, unstated)
                assertRefused(CalcLimitation.TIER_B_MOVE_NOT_MODELLED, unstated.copy(attacker = CalcPokemonInput("Sylveon", ability = "None")))
                assertRefused(CalcLimitation.TIER_B_MOVE_NOT_MODELLED, stated(move), cfru)
            }
        }
        assertFalse(operands(stated("Moonblast")).has("moveEffect"))
    }

    @Test
    fun `moves that read state a request cannot carry stay refused`() {
        for (move in listOf(
            "Low Kick", "Grass Knot", "Heavy Slam", "Heat Crash", "Gyro Ball", "Electro Ball", "Magnitude",
            "Tera Blast", "Shell Side Arm", "Population Bomb", "Triple Axel", "Expanding Force", "Hydro Steam",
            "Brick Break", "Guillotine", "Swords Dance"
        )) assertRefused(CalcLimitation.TIER_B_MOVE_NOT_MODELLED, stated(move))
    }

    @Test
    fun `item moves need the item they read to be stated`() {
        assertEquals("Assault Vest", operands(stated("Knock Off", defender = CalcPokemonInput("Snorlax", item = "assault vest"))).getString("defenderItem"))
        assertEquals("None", operands(stated("Acrobatics")).getString("attackerItem"))
        val knockOff = stated("Knock Off")
        assertRefused(CalcLimitation.TIER_B_MOVE_NOT_MODELLED, knockOff.copy(defender = knockOff.defender.copy(item = null)))
        val acrobatics = stated("Acrobatics")
        assertRefused(CalcLimitation.TIER_B_MOVE_NOT_MODELLED, acrobatics.copy(attacker = acrobatics.attacker.copy(item = null)))
        for (item in listOf("Booster Energy", "Griseous Orb")) {
            assertRefused(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED, stated("Knock Off", defender = CalcPokemonInput("Snorlax", item = item)))
        }
    }

    @Test
    fun `stat, HP, and stage operands come from the participant the move reads`() {
        val attacker = CalcPokemonInput("Corviknight", curHP = 60, boosts = StatBlock(atk = 1, def = 2, spa = -3, spe = 1))
        val defender = CalcPokemonInput("Snorlax", curHP = 70, boosts = StatBlock(atk = -2))
        val press = operands(stated("Body Press", attacker, defender))
        assertEquals(125, press.getInt("attackerDefense")) // base 105, 31 IV, 0 EV, level 50
        assertEquals(2, press.getInt("attackerDefenseStage"))
        val foul = operands(stated("Foul Play", attacker, defender))
        assertEquals(130, foul.getInt("defenderAttack")) // base 110
        assertEquals(-2, foul.getInt("defenderAttackStage"))
        assertEquals("negative stages do not count", 4, operands(stated("Stored Power", attacker, defender)).getInt("attackerBoostCount"))
        assertEquals(60, operands(stated("Eruption", attacker, defender)).getInt("attackerHp"))
        assertEquals(70, operands(stated("Super Fang", attacker, defender)).getInt("defenderHp"))
        assertEquals("placeholder power", 1, operands(stated("Seismic Toss", attacker, defender)).getInt("power"))
    }

    @Test
    fun `recoil, sound, slicing, wind, and priority flags follow the move`() {
        assertTrue(operands(stated("Brave Bird")).getBoolean("isRecoil"))
        assertFalse(operands(stated("Moonblast")).getBoolean("isRecoil"))
        for ((move, flag) in mapOf(
            "Hyper Voice" to "isSound", "Dark Pulse" to "isPulse", "Night Slash" to "isSlicing",
            "Shadow Ball" to "isBallistic", "Hurricane" to "isWind", "Aqua Jet" to "isPriority"
        )) {
            assertTrue(move, operands(stated(move)).getBoolean(flag))
            assertFalse(operands(stated("Moonblast")).getBoolean(flag))
        }
    }

    @Test
    fun `terrain needs abilities and items and derives grounding from them`() {
        fun terrain(name: String, attacker: CalcPokemonInput = CalcPokemonInput("Sylveon"), defender: CalcPokemonInput = CalcPokemonInput("Snorlax"), move: String = "Moonblast") =
            stated(move, attacker, defender, CalcFieldInput(terrain = name))
        for (name in listOf("Electric", "Grassy", "Misty", "Psychic")) {
            val json = operands(terrain(name))
            assertEquals(name, json.getString("terrain"))
            assertTrue(json.getBoolean("attackerGrounded"))
            assertTrue(json.getBoolean("defenderGrounded"))
            assertRefused(CalcLimitation.FIELD_CONDITION_NOT_MODELLED, terrain(name), cfru)
        }
        assertFalse(operands(terrain("Misty", defender = CalcPokemonInput("Dragonite"))).getBoolean("defenderGrounded"))
        assertTrue(operands(terrain("Misty", defender = CalcPokemonInput("Dragonite", item = "Iron Ball"))).getBoolean("defenderGrounded"))
        assertFalse(operands(terrain("Misty", defender = CalcPokemonInput("Snorlax", item = "Air Balloon"))).getBoolean("defenderGrounded"))
        assertFalse(operands(terrain("Electric", attacker = CalcPokemonInput("Rotom", ability = "Levitate"))).getBoolean("attackerGrounded"))
        assertTrue(operands(terrain("Misty", attacker = CalcPokemonInput("Haxorus", ability = "Mold Breaker"), defender = CalcPokemonInput("Rotom", ability = "Levitate"))).getBoolean("defenderGrounded"))
        assertTrue(operands(terrain("Grassy", move = "Grassy Glide")).getBoolean("isPriority"))
        assertFalse(operands(terrain("Electric", move = "Grassy Glide")).getBoolean("isPriority"))

        val unknownItem = terrain("Electric")
        assertRefused(CalcLimitation.FIELD_CONDITION_NOT_MODELLED, unknownItem.copy(defender = unknownItem.defender.copy(item = null)))
        assertRefused(CalcLimitation.FIELD_CONDITION_NOT_MODELLED, unknownItem.copy(attacker = unknownItem.attacker.copy(ability = null)))
        assertRefused(CalcLimitation.FIELD_CONDITION_NOT_MODELLED, terrain("electric"))
    }

    @Test
    fun `extended weather needs stated abilities and never reaches CFRU`() {
        for (weather in listOf("Snow", "Hail", "Harsh Sunlight", "Heavy Rain", "Strong Winds")) {
            val request = stated("Moonblast", field = CalcFieldInput(weather = weather))
            assertEquals(weather, operands(request).getString("weather"))
            assertTrue("engine must know $weather", bundle.contains("\"$weather\""))
            assertRefused(CalcLimitation.FIELD_CONDITION_NOT_MODELLED, request.copy(attacker = CalcPokemonInput("Sylveon")))
            assertRefused(CalcLimitation.FIELD_CONDITION_NOT_MODELLED, request, cfru)
        }
        assertRefused(CalcLimitation.FIELD_CONDITION_NOT_MODELLED, stated("Moonblast", field = CalcFieldInput(weather = "snow")))
    }

    @Test
    fun `non-burn statuses are named exactly and need stated abilities`() {
        for ((status, wire) in mapOf(
            "psn" to "Poison", "tox" to "Toxic", "par" to "Paralysis", "slp" to "Sleep", "frz" to "Freeze", "frostbite" to "Frostbite"
        )) {
            val request = stated("Facade", CalcPokemonInput("Sylveon", status = status), CalcPokemonInput("Snorlax", status = status))
            val json = operands(request)
            assertEquals(wire, json.getString("attackerStatus"))
            assertEquals(wire, json.getString("defenderStatus"))
            assertFalse(json.getBoolean("attackerBurned"))
            assertRefused(CalcLimitation.STATUS_NOT_MODELLED, bare("Moonblast", CalcPokemonInput("Sylveon", status = status)))
        }
        assertTrue(operands(stated("Facade", CalcPokemonInput("Sylveon", status = "brn"))).getBoolean("attackerBurned"))
        assertRefused(CalcLimitation.STATUS_NOT_MODELLED, stated("Facade", CalcPokemonInput("Sylveon", status = CalcInputPreparation.UNKNOWN_STATUS)))
    }

    @Test
    fun `new abilities and items pass by exact canonical name`() {
        for (ability in listOf(
            "Pixilate", "Mold Breaker", "Unaware", "Scrappy", "Mind's Eye", "Ice Scales", "Fluffy", "Punk Rock", "Gorilla Tactics",
            "Defeatist", "Water Bubble", "Steelworker", "Steely Spirit", "Transistor", "Dragon's Maw", "Rocky Payload",
            "Sharpness", "Sword of Ruin", "Orichalcum Pulse", "Hadron Engine", "Thermal Exchange", "Purifying Salt", "Earth Eater",
            "Well-Baked Body", "Wind Rider", "Good as Gold", "Heatproof", "Prism Armor", "Shadow Shield", "Mega Launcher",
            "Neuroforce", "Toxic Boost", "Flare Boost", "Marvel Scale", "Grass Pelt", "Flower Gift", "Compound Eyes", "Parental Bond"
        )) {
            assertEquals(ability, operands(stated("Moonblast", CalcPokemonInput("Sylveon", ability = ability.uppercase()))).getString("attackerAbility"))
            assertTrue("engine must know $ability", bundle.contains("\"$ability\"") || bundle.contains("$ability:"))
        }
        for (item in listOf("Chople Berry", "Fairy Gem", "Flame Plate", "Punching Glove", "Loaded Dice", "Deep Sea Scale")) {
            assertEquals(item, operands(stated("Moonblast", defender = CalcPokemonInput("Snorlax", item = item.lowercase()))).getString("defenderItem"))
        }
        for (ability in listOf("Wonder Guard", "Protean", "Disguise", "Neutralizing Gas")) {
            assertRefused(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED, stated("Moonblast", CalcPokemonInput("Sylveon", ability = ability)))
        }
        assertRefused(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED, stated("Moonblast", defender = CalcPokemonInput("Snorlax", item = "Leftovers")))
    }

    @Test
    fun `abilities that read unrecorded battle history are refused`() {
        for (ability in listOf("Supreme Overlord", "Slow Start", "Stakeout", "Analytic", "Protosynthesis", "Quark Drive")) {
            assertRefused(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED, stated("Moonblast", CalcPokemonInput("Sylveon", ability = ability)))
        }
        for (ability in listOf("Protosynthesis", "Quark Drive")) {
            assertRefused(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED, stated("Moonblast", defender = CalcPokemonInput("Snorlax", ability = ability)))
        }
        operands(stated("Moonblast", defender = CalcPokemonInput("Snorlax", ability = "Supreme Overlord")))
        assertRefused(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED, stated("Weather Ball", CalcPokemonInput("Sylveon", ability = "Flash Fire")))
        assertRefused(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED, stated("Brine", CalcPokemonInput("Sylveon", ability = "Parental Bond")))
    }

    @Test
    fun `live reads without HP or accuracy stages are refused where the mechanic reads them`() {
        fun live(species: String, id: Int, type: PokemonType, ability: String = "None") = CalcPokemonInput(
            species, ability = ability, item = "None", boosts = StatBlock(), origin = CalcInputOrigin.LIVE_READ,
            unbound = CalcUnboundParticipant(speciesId = id, stats = CalcRawStats(90, 90, 80, 145, 150), maxHp = 180, types = listOf(type))
        )
        val attacker = live("Sylveon", 700, PokemonType.FAIRY)
        val defender = live("Snorlax", 143, PokemonType.NORMAL)
        fun limits(move: String, a: CalcPokemonInput = attacker, d: CalcPokemonInput = defender): Set<CalcLimitation> =
            linkedSetOf<CalcLimitation>().also {
                TierBCalcInputs.prepareExpansion(expansion, DamageCalculationRequest(attacker = a, defender = d, move = CalcMoveInput(move)), it)
            }
        assertEquals(emptySet<CalcLimitation>(), limits("Moonblast"))
        for (move in listOf("Eruption", "Flail", "Super Fang", "Brine", "Stored Power")) {
            assertTrue(move, CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in limits(move))
        }
        assertTrue(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in limits("Moonblast", a = live("Sylveon", 700, PokemonType.FAIRY, "Defeatist")))
        assertTrue(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in limits("Moonblast", d = live("Snorlax", 143, PokemonType.NORMAL, "Shadow Shield")))
        assertEquals(emptySet<CalcLimitation>(), limits("Eruption", a = attacker.copy(curHP = 90)))
        assertTrue(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in limits("Stored Power", a = attacker.copy(curHP = 90)))
    }

    @Test
    fun `species-locked items state whether the holder qualifies`() {
        assertTrue(operands(stated("Moonblast", CalcPokemonInput("Pikachu", item = "Light Ball"))).getBoolean("attackerItemSpeciesMatch"))
        assertFalse(operands(stated("Moonblast", CalcPokemonInput("Sylveon", item = "Light Ball"))).getBoolean("attackerItemSpeciesMatch"))
        assertTrue(operands(stated("Moonblast", defender = CalcPokemonInput("Clamperl", item = "Deep Sea Scale"))).getBoolean("defenderItemSpeciesMatch"))
        assertFalse(operands(stated("Moonblast")).has("attackerItemSpeciesMatch"))
    }

    @Test
    fun `Doubles stays refused because target count and partner state are not in the request`() {
        assertRefused(
            CalcLimitation.FIELD_CONDITION_NOT_MODELLED,
            stated("Moonblast", field = CalcFieldInput(gameType = CalcGameTypes.DOUBLES))
        )
    }

    @Test
    fun `Photon Geyser is adaptive and ignores the target ability`() {
        val json = operands(stated("Photon Geyser", defender = CalcPokemonInput("Snorlax", ability = "Thick Fat")))
        assertEquals("Adaptive", json.getString("category"))
        assertTrue(json.getBoolean("ignoresTargetAbility"))
    }

    @Test
    fun `R O W E split 3 moves resolve as Adaptive for 344, 729, and 825 only`() {
        val rowe = ProfileLoader.parseProfile(repoFile("app/src/main/assets/profiles/rowe.json").readText())
        RoweDataPack.clearHydratedRom()
        val volt = operands(stated("Volt Tackle", CalcPokemonInput("Pikachu")), rowe)
        assertEquals("Adaptive", volt.getString("category"))
        assertEquals("R.O.W.E. power, not upstream's 120", 90, volt.getInt("power"))
        assertTrue(volt.getBoolean("isRecoil"))
        assertEquals("upstream packs keep it Physical", "Physical", operands(stated("Volt Tackle", CalcPokemonInput("Pikachu"))).getString("category"))

        val pack = RuntimeRomDataPack(
            romSha256 = RoweDataPack.ROM_SHA256, id = "rowe_runtime", generation = 9, hasFairyType = true, hasPhysicalSpecialSplit = true,
            speciesById = mapOf(
                143 to SpeciesInfo(143, "Snorlax", PokemonType.NORMAL, null, 160, 110, 65, 65, 110, 30),
                700 to SpeciesInfo(700, "Sylveon", PokemonType.FAIRY, null, 95, 65, 65, 110, 130, 60)
            ),
            movesById = mapOf(
                729 to MoveInfo(729, "Shell Side Arm", PokemonType.POISON, MoveCategory.SPECIAL, 90, 100, 10, categoryVerified = false),
                825 to MoveInfo(825, "Seasonal Beam", PokemonType.NORMAL, MoveCategory.SPECIAL, 80, 100, 10, categoryVerified = false),
                // Unverified categories that R.O.W.E.'s table does not mark adaptive must not slip through.
                585 to MoveInfo(585, "Moonblast", PokemonType.FAIRY, MoveCategory.SPECIAL, 95, 100, 15, categoryVerified = false),
                344 to MoveInfo(344, "Volt Tackle", PokemonType.ELECTRIC, MoveCategory.PHYSICAL, 90, 100, 15, categoryVerified = false)
            ),
            itemsById = emptyMap(), typeChart = null
        )
        try {
            GameDataPackRegistry.registerRuntimePack(RoweDataPack.ROM_SHA256, pack, rowe.id) { true }
            for (move in listOf("Volt Tackle", "Shell Side Arm", "Seasonal Beam")) {
                assertEquals(move, "Adaptive", operands(stated(move), rowe).getString("category"))
                assertRefused(CalcLimitation.TIER_B_MOVE_NOT_MODELLED, bare(move), rowe)
            }
            assertRefused(CalcLimitation.TIER_B_MOVE_NOT_MODELLED, stated("Moonblast"), rowe)
            assertRefused(CalcLimitation.TIER_B_MODIFIER_NOT_MODELLED,
                stated("Shell Side Arm", defender = CalcPokemonInput("Snorlax", ability = "Fluffy")), rowe)
        } finally {
            GameDataPackRegistry.clearRuntimePack(RoweDataPack.ROM_SHA256)
        }
    }

    @Test
    fun `every admitted move, ability, and item executes in the shipped bundle`() {
        val requests = mutableListOf<DamageCalculationRequest>()
        val refused = mutableSetOf<String>()
        fun add(label: String, request: DamageCalculationRequest) {
            if (build(request) is CalcRequestOutcome.Ready) requests += request else refused += label
        }
        fun mon(species: String, ability: String = "None", item: String = "None", status: String? = null) =
            CalcPokemonInput(species, ability = ability, item = item, status = status)

        for (move in TierBCalcInputs.expansionOrdinaryMoveFlagsByName.keys + TierBCalcInputs.extendedMovesByName.keys) {
            add(move, stated(move))
            add(move, stated(move, mon("Pikachu", "Sharpness", "Light Ball", "par"), mon("Snorlax", "Bulletproof", "None", "frostbite"),
                CalcFieldInput(terrain = "Psychic", weather = "Snow")))
            add("Parental Bond $move", stated(move, mon("Pikachu", "Parental Bond", "Life Orb"), mon("Snorlax", "Fluffy", "Chople Berry")))
        }
        for (ability in TierBCalcInputs.expansionAbilitiesByLowercase.values) {
            add("attacker $ability", stated("Moonblast", mon("Sylveon", ability)))
            add("defender $ability", stated("Fire Punch", defender = mon("Snorlax", ability), field = CalcFieldInput(weather = "Sun")))
            add("both $ability", stated("Tackle", mon("Sylveon", ability), mon("Snorlax", ability), CalcFieldInput(terrain = "Grassy")))
        }
        for (item in TierBCalcInputs.expansionItemsByLowercase.values) {
            add("attacker $item", stated("Acrobatics", mon("Sylveon", item = item)))
            add("defender $item", stated("Knock Off", defender = mon("Snorlax", item = item)))
        }

        assertEquals(EXPECTED_REFUSALS.sorted(), refused.sorted())
        assertEquals(requests.size, execute(requests).size)
    }

    @Test
    fun `executed damage follows the stated mechanic`() {
        fun max(request: DamageCalculationRequest) = execute(request).maxDamage
        fun mon(species: String, ability: String? = null, item: String? = null, status: String? = null, curHP: Int? = null) =
            CalcPokemonInput(species, ability = ability, item = item, status = status, curHP = curHP)
        fun assertRatio(label: String, expected: Double, base: DamageCalculationRequest, changed: DamageCalculationRequest) {
            val plain = max(base)
            assertTrue("$label needs a meaningful baseline, got $plain", plain >= 20)
            assertEquals(label, expected, max(changed).toDouble() / plain, 0.08)
        }
        val moonblast = stated("Moonblast")
        val thunderbolt = stated("Thunderbolt")
        assertRatio("Electric Terrain", 1.3, thunderbolt, thunderbolt.copy(field = CalcFieldInput(terrain = "Electric")))
        assertRatio("Frostbite", 0.5, moonblast, stated("Moonblast", mon("Sylveon", status = "frostbite")))
        val iceTarget = mon("Glaceon")
        assertRatio("Snow Defense", 1 / 1.5, stated("Tackle", mon("Ursaring"), iceTarget),
            stated("Tackle", mon("Ursaring"), iceTarget, CalcFieldInput(weather = "Snow")))
        assertRatio("Singles Light Screen", 0.5, moonblast, moonblast.copy(field = CalcFieldInput(defenderSide = SideConditions(isLightScreen = true))))
        assertRatio("Knock Off", 1.5, stated("Knock Off"), stated("Knock Off", defender = mon("Snorlax", item = "Life Orb")))
        assertRatio("Acrobatics", 0.5, stated("Acrobatics"), stated("Acrobatics", mon("Sylveon", item = "Eviolite")))
        assertRatio("Facade", 2.0, stated("Facade"), stated("Facade", mon("Sylveon", status = "brn")))
        assertRatio("Resist Berry", 0.5, stated("Close Combat"), stated("Close Combat", defender = mon("Snorlax", item = "Chople Berry")))
        assertRatio("Gem", 1.3, moonblast, stated("Moonblast", mon("Sylveon", item = "Fairy Gem")))
        assertRatio("Ice Scales", 0.5, moonblast, stated("Moonblast", defender = mon("Snorlax", ability = "Ice Scales")))
        assertRatio("Eruption at half HP", 0.5, stated("Eruption", mon("Typhlosion", curHP = 153)),
            stated("Eruption", mon("Typhlosion", curHP = 76)))

        val pixilate = execute(stated("Hyper Voice", mon("Sylveon", ability = "Pixilate")))
        assertEquals("Fairy", pixilate.moveType)
        val weatherBall = execute(stated("Weather Ball", field = CalcFieldInput(weather = "Rain")))
        assertEquals("Water" to 100, weatherBall.moveType to weatherBall.movePower)
        assertEquals(List(16) { 50 }, execute(stated("Seismic Toss")).range)
        assertEquals(List(16) { 35 }, execute(stated("Super Fang", defender = mon("Snorlax", curHP = 70))).range)
        assertEquals(List(16) { 0 }, execute(stated("Quick Attack", field = CalcFieldInput(terrain = "Psychic"))).range)

        // Snorlax has 65 base Defense and 110 base Sp. Def, so Psyshock must beat a stronger special move.
        assertTrue(max(stated("Psyshock")) > max(stated("Psychic")))
        val twoToFive = execute(stated("Bullet Seed"))
        assertTrue("spans two to five strikes", twoToFive.maxDamage >= 2 * twoToFive.minDamage)
        val skillLink = execute(stated("Bullet Seed", mon("Sylveon", ability = "Skill Link")))
        assertEquals("five strikes set the same maximum", twoToFive.maxDamage, skillLink.maxDamage)
        assertTrue(skillLink.minDamage > twoToFive.minDamage)
    }

    @Test
    fun `R O W E adaptive category follows the higher staged attacking stat`() {
        val rowe = ProfileLoader.parseProfile(repoFile("app/src/main/assets/profiles/rowe.json").readText())
        RoweDataPack.clearHydratedRom()
        fun category(atk: Int, spa: Int) = execute(
            stated("Volt Tackle", CalcPokemonInput("Pikachu", boosts = StatBlock(atk = atk, spa = spa))), rowe
        ).moveCategory
        assertEquals("Physical", category(atk = 2, spa = 0))
        assertEquals("Special", category(atk = 0, spa = 2))
    }

    @Test
    fun `engine operands no request can state are refused by the engine when missing`() {
        val ready = build(stated("Rock Slide")) as CalcRequestOutcome.Ready
        fun patched(gameType: String = CalcGameTypes.SINGLES, vararg operands: Pair<String, Any>) =
            JSONObject(buildCalcRequestJson(ready.request)).also { json ->
                json.getJSONObject("field").put("gameType", gameType)
                operands.forEach { (key, value) -> json.getJSONObject("expansion").put(key, value) }
            }.toString()
        val partnerState = arrayOf<Pair<String, Any>>(
            "helpingHand" to false, "friendGuard" to false, "battery" to false, "powerSpot" to false,
            "steelySpirit" to false, "otherFieldAbilities" to JSONArray()
        )
        val results = runBundle(listOf(
            patched(),
            patched(CalcGameTypes.DOUBLES),
            patched(CalcGameTypes.DOUBLES, "isSpread" to true, "targetCount" to 2, *partnerState),
            patched(CalcGameTypes.SINGLES, "helpingHand" to true),
            patched(CalcGameTypes.SINGLES, "moveEffect" to "TargetWeight"),
            patched(CalcGameTypes.SINGLES, "moveEffect" to "TargetWeight", "defenderWeight" to 4600),
            patched(CalcGameTypes.SINGLES, "moveEffect" to "WeightRatio", "defenderWeight" to 4600),
            patched(CalcGameTypes.SINGLES, "moveEffect" to "GyroBall")
        )).map(::JSONObject)
        assertEquals(listOf(true, false, true, false, false, true, false, false), results.map { it.getBoolean("success") })
        assertEquals(0.75, results[2].getInt("maxDamage").toDouble() / results[0].getInt("maxDamage"), 0.05)
        assertEquals("460 kg", 120, results[5].getInt("movePower"))
    }

    private companion object {
        /** Table entries that must not reach the engine on an upstream-derived pack. */
        val EXPECTED_REFUSALS: Set<String> = buildSet {
            // R.O.W.E.-only: admitted through its split == 3 table.
            for (move in listOf("shell side arm", "seasonal beam")) { add(move); add("Parental Bond $move") }
            // The second strike would see the HP or item the first one changed.
            for (move in listOf("knock off", "brine", "seismic toss", "night shade", "super fang", "dragon rage", "sonic boom")) {
                add("Parental Bond $move")
            }
            // Battle history no request carries; harmless on the target except for the paradox pair.
            for (ability in listOf("Supreme Overlord", "Slow Start", "Stakeout", "Analytic", "Protosynthesis", "Quark Drive")) {
                add("attacker $ability"); add("both $ability")
            }
            add("defender Protosynthesis"); add("defender Quark Drive")
            // Whether Knock Off removes these depends on the holder's species.
            add("defender Griseous Orb"); add("defender Booster Energy")
        }
    }
}
