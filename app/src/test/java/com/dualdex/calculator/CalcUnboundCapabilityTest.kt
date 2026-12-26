package com.dualdex.calculator

import com.dualdex.battle.BattlePresence
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.pokemon.unbound.UnboundSpeciesTable
import com.dualdex.romhack.ProfileLoader
import com.dualdex.romhack.ProfileMatchMethod
import com.dualdex.romhack.RomCompatibility
import com.dualdex.romhack.RomHackProfile
import com.dualdex.romhack.RuntimeRomTrust
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class CalcUnboundCapabilityTest {
    private fun profile(id: String): RomHackProfile {
        val file = generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { File(it, "app/src/main/assets/profiles/$id.json") }
            .first { it.isFile }
        return ProfileLoader.parseProfile(file.readText())
    }

    private val unbound = profile("unbound")

    private fun exact(profile: RomHackProfile = unbound): RuntimeRomTrust {
        val hash = profile.sha256Hashes.first()
        return RuntimeRomTrust.from(RomCompatibility.verified(profile, hash), hash)
    }

    private val request = DamageCalculationRequest(
        attacker = CalcPokemonInput("Charmander"),
        defender = CalcPokemonInput("Bulbasaur"),
        move = CalcMoveInput("Flamethrower")
    )

    private fun ready(
        input: DamageCalculationRequest = request,
        battlePresence: BattlePresence? = null
    ): CalcRequestOutcome.Ready =
        CalcRequestBoundary.build(
            unbound,
            exact(),
            input,
            battlePresence = battlePresence
        ) as CalcRequestOutcome.Ready

    private fun assertRefused(
        input: DamageCalculationRequest,
        reason: CalcLimitation,
        trust: RuntimeRomTrust? = exact(),
        profile: RomHackProfile = unbound,
        activeBattle: Boolean = false,
        battlePresence: BattlePresence? = null
    ) {
        val outcome = CalcRequestBoundary.build(
            profile,
            trust,
            input,
            activeBattle = activeBattle,
            battlePresence = battlePresence
        )
        assertTrue("expected refusal for $reason, got $outcome", outcome is CalcRequestOutcome.Refused)
        val verdict = (outcome as CalcRequestOutcome.Refused).verdict
        assertEquals(CalcSupport.UNSUPPORTED, verdict.support)
        assertTrue(reason in verdict.blockingLimitations)
        assertNull(verdict.request)
        assertFalse(CalcAuthorizedExecution.calculate(verdict) { error("refusal reached the engine") }.success)
    }

    @Test
    fun `exact base form ordinary hit is explicitly estimated through the production boundary`() {
        val result = ready()
        assertFalse(UnboundDataPack.allowGlobalFallback)
        assertEquals(CalcRuleset.UNBOUND_CFRU, result.verdict.ruleset)
        assertEquals("unbound_exact", result.verdict.capability.contentSource)
        assertEquals(CalcSupport.ESTIMATED, result.verdict.capability.ceiling)
        assertEquals(CalcSupport.ESTIMATED, result.verdict.support)
        assertEquals(listOf(CalcLimitation.UNBOUND_CFRU_SOURCE_APPROXIMATE), result.verdict.limitations)
        assertTrue(result.verdict.mayRunEngine)
        val presentation = CalcResultPresentation.forVerdict(result.verdict, result.request)
        assertFalse(presentation.isVerified)
        assertTrue(presentation.headline.contains("source-approximate"))
        assertTrue(presentation.headline.contains("ordinary hits in Singles"))
        assertEquals("unbound_cfru", JSONObject(buildCalcRequestJson(result.request)).getString("typeSystem"))
    }

    @Test
    fun `hash and profile identity must match the pinned candidate`() {
        val reason = CalcLimitation.UNBOUND_ROM_NOT_EXACT_VERIFIED
        assertRefused(request, reason, trust = null)
        assertRefused(request, reason, trust = exact().copy(matchMethod = ProfileMatchMethod.DEFAULT_FALLBACK))
        assertRefused(request, reason, trust = exact().copy(activeRomSha256 = "0".repeat(64)))
        val different = unbound.copy(sha256Hashes = listOf("1".repeat(64)))
        assertRefused(request, reason, trust = exact(different), profile = different)
        assertNull(CalcCapabilityPolicy.capabilityFor(unbound.copy(gameDataPackId = null)))
        assertNull(CalcCapabilityPolicy.capabilityFor(unbound.copy(id = "other")))
    }

    @Test
    fun `unmapped species and non-base forms fail closed on either side`() {
        val alternateId = UnboundSpeciesTable.FORM_CLASS.indices.first {
            UnboundSpeciesTable.FORM_CLASS[it] != UnboundSpeciesTable.FORM_BASE &&
                UnboundDataPack.getSpecies(it) != null
        }
        val raw = CalcUnboundParticipant(alternateId, CalcRawStats(120, 100, 90, 130, 110), 150)
        val reason = CalcLimitation.SPECIES_NOT_IN_PINNED_DATA
        assertRefused(request.copy(attacker = request.attacker.copy(unbound = raw)), reason)
        assertRefused(request.copy(defender = request.defender.copy(unbound = raw)), reason)
        assertRefused(request.copy(attacker = request.attacker.copy(unbound = raw.copy(speciesId = 0))), reason)
        assertRefused(request.copy(defender = request.defender.copy(
            species = "Bulbasaur" + UnboundDataPack.FORM_UNVERIFIED_SUFFIX,
            unbound = raw.copy(speciesId = 1)
        )), reason)
    }

    @Test
    fun `unmapped moves and mapped moves outside the ordinary-hit domain fail closed`() {
        assertRefused(request.copy(move = CalcMoveInput("Move #922")), CalcLimitation.MOVE_NOT_IN_PINNED_DATA)
        for (name in listOf("Swords Dance", "Double Slap", "Seismic Toss", "Psyshock", "Eruption")) {
            assertNotNull("fixture requires a mapped move", UnboundDataPack.getMoveByName(name))
            assertRefused(request.copy(move = CalcMoveInput(name)), CalcLimitation.UNBOUND_MOVE_NOT_MODELLED)
        }
    }

    @Test
    fun `unsupported fields and numeric inputs produce no engine request`() {
        val reason = CalcLimitation.FIELD_CONDITION_NOT_MODELLED
        assertRefused(request.copy(field = CalcFieldInput(gameType = CalcGameTypes.DOUBLES)), reason)
        assertRefused(request.copy(field = CalcFieldInput(weather = "Hail")), reason)
        assertRefused(request.copy(field = CalcFieldInput(terrain = "Grassy")), reason)
        assertRefused(request, CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE, activeBattle = true)
        assertRefused(request.copy(defender = request.defender.copy(level = 101)), CalcLimitation.LEVEL_OUT_OF_RANGE)
        assertRefused(request.copy(attacker = request.attacker.copy(boosts = StatBlock(atk = -7))),
            CalcLimitation.BOOSTS_OUT_OF_RANGE)
        val raw = CalcUnboundParticipant(4, CalcRawStats(120, 100, 90, 1000, 110), 150)
        assertRefused(request.copy(attacker = request.attacker.copy(unbound = raw)), CalcLimitation.STAT_VALUES_OUT_OF_RANGE)
        assertRefused(request.copy(attacker = request.attacker.copy(unbound = raw.copy(
            stats = raw.stats.copy(spAttack = 130),
            types = listOf(PokemonType.STELLAR)
        ))), CalcLimitation.UNREPRESENTABLE_TYPE_NOT_MODELLED)
        assertRefused(request.copy(attacker = request.attacker.copy(abilityId = 255)),
            CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
    }

    @Test
    fun `raw stats stages types weather screens and crit map to CFRU without generic overrides`() {
        val offense = CalcUnboundParticipant(4, CalcRawStats(123, 100, 90, 137, 110), 150,
            types = listOf(PokemonType.FIRE, PokemonType.FAIRY))
        val defense = CalcUnboundParticipant(1, CalcRawStats(100, 101, 90, 100, 119), 175,
            types = listOf(PokemonType.GRASS, PokemonType.POISON))
        val result = ready(request.copy(
            attacker = request.attacker.copy(level = 51, status = "brn", boosts = StatBlock(atk = -2, spa = 3),
                origin = CalcInputOrigin.LIVE_READ, abilityId = 0, itemId = 0, unbound = offense),
            defender = request.defender.copy(boosts = StatBlock(def = 4, spd = -1),
                origin = CalcInputOrigin.LIVE_READ, abilityId = 0, itemId = 0, unbound = defense),
            move = request.move.copy(isCrit = true),
            field = CalcFieldInput(weather = "Sun", defenderSide = SideConditions(true, true)),
            moveOverride = CalcMoveOverride(basePower = 1, type = "Ice"),
            typeSystem = "hns_2_0_5"
        ), battlePresence = BattlePresence.NOT_OBSERVED)
        val json = JSONObject(buildCalcRequestJson(result.request))
        val operands = json.getJSONObject("unbound")
        val expected = mapOf(
            "level" to 51, "power" to 95, "category" to 1, "move_type" to 10,
            "attack" to 123, "sp_attack" to 137, "defense" to 101, "sp_defense" to 119,
            "attacker_type_1" to 10, "attacker_type_2" to 23, "defender_type_1" to 12, "defender_type_2" to 3,
            "attack_stage" to 4, "sp_attack_stage" to 9, "defense_stage" to 10, "sp_defense_stage" to 5,
            "attacker_status" to 16, "weather" to 32, "screens" to 3, "critical" to 1,
            "attacker_ability" to 0, "defender_ability" to 0, "attacker_hold_effect" to 0, "defender_hold_effect" to 0
        )
        assertEquals(expected.keys, operands.keys().asSequence().toSet())
        expected.forEach { (key, value) -> assertEquals(key, value, operands.getInt(key)) }
        assertEquals("Singles", json.getJSONObject("field").getString("gameType"))
        assertEquals(175, json.getJSONObject("display").getInt("defenderMaxHP"))
        assertNull(result.request.moveOverride)
    }

    @Test
    fun `screen party preparation retains exact move identity and refuses missing live ability`() {
        val partyMon = ParsedPokemon(
            isValid = true, isEmpty = false, pid = 0, tid = 1, sid = 1, nickname = "", otName = "",
            species = 4, heldItem = 0, level = 50, nature = 0, natureName = "Hardy", isShiny = false,
            abilitySlot = 0, isEgg = false, friendship = 0, experience = 0,
            hpIv = 0, attackIv = 0, defenseIv = 0, speedIv = 0, spAttackIv = 0, spDefenseIv = 0,
            hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
            moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(10, 0, 0, 0),
            currentHp = 123, maxHp = 123, attack = 89, defense = 90, speed = 91,
            spAttack = 105, spDefense = 92, statusCondition = 0
        )
        val unknownAbilityAttacker = CalcParticipantPresenter.attacker(
            listOf(partyMon),
            0,
            { "Charmander" },
            playerStages = com.dualdex.battle.StatStages()
        )
        val defender = CalcParticipantPresenter.benchmarkDefender("Bulbasaur")
        // Missing live ability must be refused even with positive overworld evidence.
        val missingAbilityOutcome = CalcRequestBoundary.build(
            unbound,
            exact(),
            unknownAbilityAttacker,
            defender,
            CalcMoveInput("Flamethrower"),
            CalcFieldInput(),
            battlePresence = BattlePresence.NOT_OBSERVED
        )
        assertTrue(missingAbilityOutcome is CalcRequestOutcome.Refused)
        val missingAbilityVerdict = (missingAbilityOutcome as CalcRequestOutcome.Refused).verdict
        assertTrue(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in missingAbilityVerdict.blockingLimitations)

        // With an explicitly observed neutral ability and positive overworld evidence, party
        // forecasts succeed as ESTIMATED while retaining exact move-ID checks.
        val knownAbilityAttacker = CalcInputPreparation.fromParsed(
            parsed = partyMon,
            speciesName = "Charmander",
            boosts = com.dualdex.battle.StatStages().toBoostStatBlock(),
            effectiveAbility = EffectiveAbilityResolution.ObservedNone,
            partySlot = 0
        )
        fun build(move: String, presence: BattlePresence = BattlePresence.NOT_OBSERVED) =
            CalcRequestBoundary.build(
                unbound,
                exact(),
                knownAbilityAttacker,
                defender,
                CalcMoveInput(move),
                CalcFieldInput(),
                battlePresence = presence
            )
        val result = build("Flamethrower") as CalcRequestOutcome.Ready
        assertEquals(CalcSupport.ESTIMATED, result.verdict.support)
        assertTrue(CalcLimitation.UNBOUND_PARTY_OPERANDS_ASSUMED in result.verdict.limitations)
        val operands = JSONObject(buildCalcRequestJson(result.request)).getJSONObject("unbound")
        assertEquals(105, operands.getInt("sp_attack"))
        assertTrue(build("Rock Slide") is CalcRequestOutcome.Refused)
    }

    @Test
    fun `unknown battle presence refuses live party forecasts while allowing manual hypotheticals`() {
        val partyMon = ParsedPokemon(
            isValid = true, isEmpty = false, pid = 0, tid = 1, sid = 1, nickname = "", otName = "",
            species = 4, heldItem = 0, level = 50, nature = 0, natureName = "Hardy", isShiny = false,
            abilitySlot = 0, isEgg = false, friendship = 0, experience = 0,
            hpIv = 0, attackIv = 0, defenseIv = 0, speedIv = 0, spAttackIv = 0, spDefenseIv = 0,
            hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
            moves = intArrayOf(53, 0, 0, 0), pp = intArrayOf(10, 0, 0, 0),
            currentHp = 123, maxHp = 123, attack = 89, defense = 90, speed = 91,
            spAttack = 105, spDefense = 92, statusCondition = 0
        )
        val livePartyAttacker = CalcInputPreparation.fromParsed(
            parsed = partyMon,
            speciesName = "Charmander",
            boosts = com.dualdex.battle.StatStages().toBoostStatBlock(),
            effectiveAbility = EffectiveAbilityResolution.ObservedNone,
            partySlot = 0
        )
        val manualDefender = CalcParticipantPresenter.benchmarkDefender("Bulbasaur")

        // BattlePresence.UNKNOWN is not overworld evidence: a live-party forecast MUST be refused
        // so active Doubles/Singles battle state is never bypassed.
        val unknownPresenceOutcome = CalcRequestBoundary.build(
            unbound,
            exact(),
            livePartyAttacker,
            manualDefender,
            CalcMoveInput("Flamethrower"),
            CalcFieldInput(),
            activeBattle = false,
            battlePresence = BattlePresence.UNKNOWN
        )
        assertTrue(unknownPresenceOutcome is CalcRequestOutcome.Refused)
        assertTrue(
            CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE in
                (unknownPresenceOutcome as CalcRequestOutcome.Refused).verdict.blockingLimitations
        )

        // Positive overworld evidence (NOT_OBSERVED) allows the live-party forecast as ESTIMATED.
        val overworldOutcome = CalcRequestBoundary.build(
            unbound,
            exact(),
            livePartyAttacker,
            manualDefender,
            CalcMoveInput("Flamethrower"),
            CalcFieldInput(),
            activeBattle = false,
            battlePresence = BattlePresence.NOT_OBSERVED
        )
        assertTrue(overworldOutcome is CalcRequestOutcome.Ready)
        assertEquals(CalcSupport.ESTIMATED, (overworldOutcome as CalcRequestOutcome.Ready).verdict.support)

        // Explicit MANUAL hypothetical with BattlePresence.UNKNOWN remains allowed as ESTIMATED.
        val manualWithUnknownPresence = ready(request, battlePresence = BattlePresence.UNKNOWN)
        assertEquals(CalcSupport.ESTIMATED, manualWithUnknownPresence.verdict.support)

        // Observed active battle refuses even manual hypotheticals.
        assertRefused(
            request,
            CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE,
            activeBattle = false,
            battlePresence = BattlePresence.OBSERVED
        )
    }

    @Test
    fun `live participant with unknown or null ability is refused and never defaulted to ability 0`() {
        val partyRaw = CalcUnboundParticipant(
            speciesId = 4,
            stats = CalcRawStats(89, 90, 91, 105, 92),
            maxHp = 123,
            partyMoveIds = listOf(53, 0, 0, 0),
            partyHeldItemId = 0,
            partyStatus = 0L
        )
        val withUnknownAbilityField = request.copy(
            attacker = request.attacker.copy(
                origin = CalcInputOrigin.LIVE_READ,
                boosts = StatBlock(),
                ability = null,
                abilityId = null,
                unknownFields = listOf(CalcInputField.ABILITY),
                unbound = partyRaw
            )
        )
        assertRefused(
            withUnknownAbilityField,
            CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN,
            battlePresence = BattlePresence.NOT_OBSERVED
        )

        // Even if a caller omits unknownFields, a LIVE_READ participant with null abilityId
        // must still be refused rather than silently evaluated as ability 0.
        val withNullAbilityIdOnly = withUnknownAbilityField.copy(
            attacker = withUnknownAbilityField.attacker.copy(unknownFields = emptyList())
        )
        assertRefused(
            withNullAbilityIdOnly,
            CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN,
            battlePresence = BattlePresence.NOT_OBSERVED
        )
    }

    @Test
    fun `only a valid estimated CFRU response reaches presentation`() {
        val result = ready()
        val response = """{"success":true,"typeSystem":"unbound_cfru","minDamage":56,"maxDamage":66,
            "range":[56,66],"damage":[56,56,57,58,58,59,60,60,61,62,62,63,64,64,65,66]}"""
        assertEquals(16, parseCalcResponseJson(result.request, response).range.size)
        assertFalse(parseCalcResponseJson(result.request, response.replace("56,56", "56,55")).success)
        assertFalse(parseCalcResponseJson(result.request, response.replace("unbound_cfru", "hns_2_0_5")).success)
        assertTrue(CalcAuthorizedExecution.calculate(result.verdict) {
            parseCalcResponseJson(it, response)
        }.success)
        assertFalse(CalcAuthorizedExecution.calculate(result.verdict.copy(support = CalcSupport.VERIFIED)) {
            error("verified Unbound result reached engine")
        }.success)
    }

    @Test
    fun `broadened ordinary moves cover all 18 types while keeping unmodelled move families refused`() {
        assertTrue("ordinaryMoves must be far broader than original 24", UnboundCalcInputs.ordinaryMoves.size >= 180)
        for (name in listOf(
            "Earthquake", "Close Combat", "Moonblast", "Draco Meteor", "Flare Blitz",
            "U-turn", "Giga Drain", "Boomburst", "Aura Sphere", "Crunch", "Fire Punch", "Rock Slide"
        )) {
            val outcome = ready(request.copy(move = CalcMoveInput(name)))
            assertEquals(CalcSupport.ESTIMATED, outcome.verdict.support)
            assertEquals("unbound_cfru", JSONObject(buildCalcRequestJson(outcome.request)).getString("typeSystem"))
        }
        for (excluded in listOf(
            "Brick Break", "Foul Play", "Body Press", "Knock Off", "Acrobatics",
            "Gyro Ball", "Facade", "Night Shade"
        )) {
            assertNotNull("excluded move must exist in pack", UnboundDataPack.getMoveByName(excluded))
            assertRefused(request.copy(move = CalcMoveInput(excluded)), CalcLimitation.UNBOUND_MOVE_NOT_MODELLED)
        }
    }

    @Test
    fun `expanded abilities items sandstorm and move flags serialize exact CFRU operands`() {
        // Sheer Force + Life Orb on Rock Slide (flag bit 0 = SHEER_FORCE = 1).
        val sfResult = ready(request.copy(
            attacker = request.attacker.copy(ability = "Sheer Force", item = "Life Orb"),
            defender = request.defender.copy(ability = "Filter", item = "Eviolite"),
            move = CalcMoveInput("Rock Slide")
        ))
        val sfOps = JSONObject(buildCalcRequestJson(sfResult.request)).getJSONObject("unbound")
        assertEquals(92, sfOps.getInt("attacker_ability"))
        assertEquals(101, sfOps.getInt("defender_ability"))
        assertEquals(74, sfOps.getInt("attacker_hold_effect"))
        assertEquals(71, sfOps.getInt("defender_hold_effect"))
        assertEquals(1, sfOps.getInt("defender_can_evolve")) // Bulbasaur is NFE
        assertEquals(1, sfOps.getInt("move_flags") and 1)

        // Fully evolved Venusaur holding Eviolite emits defender_can_evolve = 0.
        val fullyEvolved = ready(request.copy(
            defender = CalcPokemonInput("Venusaur", item = "Eviolite")
        ))
        assertEquals(0, JSONObject(buildCalcRequestJson(fullyEvolved.request)).getJSONObject("unbound").getInt("defender_can_evolve"))

        // Choice Band / Choice Specs / Pixie Plate / Never-Melt Ice / Assault Vest / Sand Force + Sandstorm.
        val bandOps = JSONObject(buildCalcRequestJson(ready(request.copy(
            attacker = request.attacker.copy(ability = "Tough Claws", item = "Choice Band"),
            defender = request.defender.copy(ability = "Fluffy"),
            move = CalcMoveInput("Fire Punch")
        )).request)).getJSONObject("unbound")
        assertEquals(128, bandOps.getInt("attacker_ability"))
        assertEquals(161, bandOps.getInt("defender_ability"))
        assertEquals(29, bandOps.getInt("attacker_hold_effect"))
        assertEquals(0, bandOps.getInt("attacker_item_param"))
        assertEquals(1 or 2 or 4, bandOps.getInt("move_flags")) // SHEER_FORCE | CONTACT | PUNCH

        val specsPlateOps = JSONObject(buildCalcRequestJson(ready(request.copy(
            attacker = request.attacker.copy(ability = "Sand Force", item = "Pixie Plate"),
            defender = request.defender.copy(ability = "Multiscale", curHP = 100),
            move = CalcMoveInput("Moonblast"),
            field = CalcFieldInput(weather = "Sand")
        )).request)).getJSONObject("unbound")
        assertEquals(8, specsPlateOps.getInt("weather"))
        assertEquals(95, specsPlateOps.getInt("attacker_ability"))
        assertEquals(81, specsPlateOps.getInt("defender_ability"))
        assertEquals(72, specsPlateOps.getInt("attacker_hold_effect"))
        assertEquals(23, specsPlateOps.getInt("attacker_item_param"))
        assertEquals(0, specsPlateOps.getInt("defender_full_hp")) // curHP 100 < Bulbasaur maxHp

        // Never-Melt Ice hyphenated spelling normalizes cleanly; Assault Vest on attacker is neutral (0).
        val iceOps = JSONObject(buildCalcRequestJson(ready(request.copy(
            attacker = request.attacker.copy(item = "Never-Melt Ice"),
            defender = request.defender.copy(item = "Choice Band"),
            move = CalcMoveInput("Ice Beam")
        )).request)).getJSONObject("unbound")
        assertEquals(129, iceOps.getInt("attacker_hold_effect"))
        assertEquals(15, iceOps.getInt("attacker_item_param"))
        assertEquals(0, iceOps.getInt("defender_hold_effect"))

        // Blaze active pinch vs inactive pinch.
        val pinchActive = JSONObject(buildCalcRequestJson(ready(request.copy(
            attacker = request.attacker.copy(ability = "Blaze", curHP = 10)
        )).request)).getJSONObject("unbound")
        assertEquals(66, pinchActive.getInt("attacker_ability"))
        assertEquals(1, pinchActive.getInt("attacker_pinch_active"))

        // Unmodelled items (Leftovers, Focus Sash) and spoofed item name/id mismatch fail closed.
        assertRefused(request.copy(attacker = request.attacker.copy(item = "Leftovers")),
            CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
        assertRefused(request.copy(defender = request.defender.copy(item = "Focus Sash")),
            CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
        assertRefused(request.copy(attacker = request.attacker.copy(item = "Choice Band", itemId = 55)),
            CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED)
    }

    @Test
    fun `shifted Gen 7 to 9 moves emit exact Unbound move flags without H and S ID aliasing`() {
        // Every shifted Gen 7-9 move in ordinaryMoves must compute flags by its own Unbound ID
        // (bits: 1=SHEER_FORCE, 2=CONTACT, 4=PUNCH, 128=CHANGES_STATS).
        val expectedFlags = mapOf(
            "Ice Hammer" to (2 or 4 or 128),  // CONTACT | PUNCH | CHANGES_STATS
            "Leafage" to 0,                   // neither contact nor secondary
            "Liquidation" to (1 or 2 or 128), // SHEER_FORCE | CONTACT | CHANGES_STATS
            "Shadow Bone" to (1 or 128),      // SHEER_FORCE | CHANGES_STATS (non-contact)
            "Smart Strike" to 2,              // CONTACT only
            "Plasma Fists" to (2 or 4),       // CONTACT | PUNCH
            "Flip Turn" to 2,                 // CONTACT only
            "Fiery Wrath" to 1,               // SHEER_FORCE only (non-contact)
            "Glacial Lance" to 0,             // neither contact nor secondary
            "Headlong Rush" to (2 or 128)     // CONTACT | CHANGES_STATS (not in CFRU gPunchingMoves)
        )
        for ((moveName, expected) in expectedFlags) {
            val outcome = ready(request.copy(
                attacker = request.attacker.copy(ability = "Tough Claws"),
                move = CalcMoveInput(moveName)
            ))
            val actualFlags = JSONObject(buildCalcRequestJson(outcome.request))
                .getJSONObject("unbound")
                .getInt("move_flags")
            assertEquals("exact move_flags for $moveName", expected, actualFlags)
        }
    }

    @Test
    fun `unbound data pack and operands use exact pre-nerf ROM gBattleMoves powers`() {
        val expectedRomPowers = mapOf(
            "Flamethrower" to 95,
            "Hydro Pump" to 120,
            "Surf" to 95,
            "Ice Beam" to 95,
            "Blizzard" to 120,
            "Thunderbolt" to 95,
            "Thunder" to 120,
            "Fire Blast" to 120,
            "Leech Life" to 20,
            "Draco Meteor" to 140,
            "Leaf Storm" to 140,
            "Glacial Lance" to 130
        )
        for ((moveName, romPower) in expectedRomPowers) {
            assertEquals("$moveName ROM power in UnboundDataPack", romPower, UnboundDataPack.getMoveByName(moveName)?.power)
            val outcome = ready(request.copy(move = CalcMoveInput(moveName)))
            val operandPower = JSONObject(buildCalcRequestJson(outcome.request))
                .getJSONObject("unbound")
                .getInt("power")
            assertEquals("$moveName serialized operand power", romPower, operandPower)
        }
    }

    private val liveAtkRaw = CalcUnboundParticipant(4, CalcRawStats(123, 100, 90, 137, 110), 150,
        types = listOf(PokemonType.FIRE))
    private val liveDefRaw = CalcUnboundParticipant(1, CalcRawStats(100, 101, 90, 100, 119), 175,
        types = listOf(PokemonType.GRASS, PokemonType.POISON))
    private val liveSinglesRequest = DamageCalculationRequest(
        attacker = CalcPokemonInput(
            species = "Charmander", level = 50, curHP = 40, status = "brn",
            boosts = StatBlock(spa = 1), origin = CalcInputOrigin.LIVE_READ,
            abilityId = 66, itemId = 177, unbound = liveAtkRaw // Blaze + Choice Specs
        ),
        defender = CalcPokemonInput(
            species = "Bulbasaur", level = 50, curHP = 175,
            boosts = StatBlock(spd = -1), origin = CalcInputOrigin.LIVE_READ,
            abilityId = 81, itemId = 494, unbound = liveDefRaw // Multiscale + Assault Vest
        ),
        move = CalcMoveInput("Flamethrower"),
        field = CalcFieldInput(weather = "Sun", defenderSide = SideConditions(isLightScreen = true))
    )

    private fun singlesObservation(battlersCount: Int = 2, readable: Boolean = true) =
        com.dualdex.pokemon.hns.BattlerRuntimeObservation(
            com.dualdex.pokemon.hns.HnsBattlerRuntimeState(
                status = com.dualdex.pokemon.hns.HnsBattlerRuntimeStatus.OBSERVED,
                battlersCount = battlersCount,
                battlersCountReadable = readable
            )
        )

    private fun liveBattle(
        input: DamageCalculationRequest = liveSinglesRequest,
        profile: RomHackProfile = unbound,
        battlersCount: Int? = 2,
        readable: Boolean = true
    ): CalcRequestOutcome {
        val observation = battlersCount?.let { singlesObservation(it, readable) }
        return CalcRequestBoundary.build(
            profile, exact(profile), input,
            playerBattlerState = observation,
            enemyBattlerState = observation,
            activeBattle = true,
            battlePresence = BattlePresence.OBSERVED
        )
    }

    private fun assertLiveBattleRefused(outcome: CalcRequestOutcome, reason: CalcLimitation) {
        assertTrue("expected refusal for $reason, got $outcome", outcome is CalcRequestOutcome.Refused)
        val verdict = (outcome as CalcRequestOutcome.Refused).verdict
        assertEquals(CalcSupport.UNSUPPORTED, verdict.support)
        assertTrue("$reason in ${verdict.blockingLimitations}", reason in verdict.blockingLimitations)
        assertNull(verdict.request)
    }

    @Test
    fun `verified live Singles battle is estimated through the production boundary`() {
        assertTrue("bundled unbound.json opens battle-state reads", unbound.battleStateReadVerified)
        val outcome = liveBattle()
        assertTrue("expected Ready, got $outcome", outcome is CalcRequestOutcome.Ready)
        val result = outcome as CalcRequestOutcome.Ready
        assertEquals(CalcSupport.ESTIMATED, result.verdict.support)
        assertEquals(listOf(CalcLimitation.UNBOUND_CFRU_SOURCE_APPROXIMATE), result.verdict.limitations)
        val json = JSONObject(buildCalcRequestJson(result.request)).getJSONObject("unbound")
        assertEquals(66, json.getInt("attacker_ability"))
        assertEquals(1, json.getInt("attacker_pinch_active"))
        assertEquals(7, json.getInt("sp_attack_stage"))
        assertEquals(5, json.getInt("sp_defense_stage"))
        assertEquals(32, json.getInt("weather"))
    }

    @Test
    fun `live battle fails closed at the boundary on Doubles terrain gaps and unverified reads`() {
        val unavailable = CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE
        val field = CalcLimitation.FIELD_CONDITION_NOT_MODELLED
        val unknown = CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN
        val modifier = CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED

        // Battle-state reads not verified, or the battler count unread / absent: no forecast.
        assertLiveBattleRefused(liveBattle(profile = unbound.copy(battleStateReadVerified = false)), unavailable)
        assertLiveBattleRefused(liveBattle(battlersCount = null), unavailable)
        assertLiveBattleRefused(liveBattle(readable = false), unavailable)
        val hash = unbound.sha256Hashes.first()
        val closedTrust = RuntimeRomTrust.from(
            RomCompatibility.verified(unbound.copy(battleStateReadVerified = false), hash), hash
        )
        assertLiveBattleRefused(
            CalcRequestBoundary.build(
                unbound, closedTrust, liveSinglesRequest,
                playerBattlerState = singlesObservation(), enemyBattlerState = singlesObservation(),
                activeBattle = true
            ),
            unavailable
        )

        // Observed Doubles topology, even when the request claims Singles; and a Doubles claim.
        assertLiveBattleRefused(liveBattle(battlersCount = 4), field)
        assertLiveBattleRefused(
            liveBattle(liveSinglesRequest.copy(field = CalcFieldInput(gameType = CalcGameTypes.DOUBLES))), field
        )
        // Terrain and unmodelled weather.
        assertLiveBattleRefused(liveBattle(liveSinglesRequest.copy(field = CalcFieldInput(terrain = "Grassy"))), field)
        assertLiveBattleRefused(liveBattle(liveSinglesRequest.copy(field = CalcFieldInput(weather = "Hail"))), field)

        // Unmodelled item / ability / move.
        assertLiveBattleRefused(
            liveBattle(liveSinglesRequest.copy(attacker = liveSinglesRequest.attacker.copy(itemId = 9999))), modifier
        )
        assertLiveBattleRefused(
            liveBattle(liveSinglesRequest.copy(defender = liveSinglesRequest.defender.copy(abilityId = 9999))), modifier
        )
        assertLiveBattleRefused(
            liveBattle(liveSinglesRequest.copy(move = CalcMoveInput("Eruption"))),
            CalcLimitation.UNBOUND_MOVE_NOT_MODELLED
        )

        // Incomplete live state: manual hypotheticals, party-shaped fallbacks, missing types,
        // stages, ability, item, or HP for an HP-conditional ability.
        val attacker = liveSinglesRequest.attacker
        val defender = liveSinglesRequest.defender
        assertLiveBattleRefused(liveBattle(request), unknown)
        for (gap in listOf(
            liveSinglesRequest.copy(attacker = attacker.copy(unbound = liveAtkRaw.copy(
                partyMoveIds = listOf(53, 0, 0, 0), partyHeldItemId = 177, partyStatus = 16L))),
            liveSinglesRequest.copy(attacker = attacker.copy(unbound = liveAtkRaw.copy(types = null))),
            liveSinglesRequest.copy(attacker = attacker.copy(boosts = null)),
            liveSinglesRequest.copy(attacker = attacker.copy(abilityId = null)),
            liveSinglesRequest.copy(defender = defender.copy(itemId = null)),
            liveSinglesRequest.copy(defender = defender.copy(unbound = null)),
            liveSinglesRequest.copy(defender = defender.copy(curHP = null))
        )) {
            assertLiveBattleRefused(liveBattle(gap), unknown)
        }
    }

    @Test
    fun `live battle Singles preparation gates on battleStateReadVerified and fails closed on Doubles or gaps`() {
        // A profile without battleStateReadVerified must refuse.
        val unverifiedLimits = linkedSetOf<CalcLimitation>()
        assertNull(UnboundCalcInputs.prepareLiveBattleSingles(
            unbound.copy(battleStateReadVerified = false), liveSinglesRequest, unverifiedLimits))
        assertTrue(CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE in unverifiedLimits)

        // When battleStateReadVerified == true, complete observed Singles succeeds with exact operands.
        val verifiedBattleProfile = unbound.copy(battleStateReadVerified = true)
        val okLimits = linkedSetOf<CalcLimitation>()
        val operands = UnboundCalcInputs.prepareLiveBattleSingles(verifiedBattleProfile, liveSinglesRequest, okLimits)
        assertNotNull(operands)
        assertTrue(okLimits.isEmpty())
        val json = operands!!.toJson().getJSONObject("unbound")
        assertEquals(66, json.getInt("attacker_ability"))
        assertEquals(1, json.getInt("attacker_pinch_active"))
        assertEquals(29, json.getInt("attacker_hold_effect"))
        assertEquals(1, json.getInt("attacker_item_param"))
        assertEquals(81, json.getInt("defender_ability"))
        assertEquals(1, json.getInt("defender_full_hp"))
        assertEquals(70, json.getInt("defender_hold_effect"))
        assertEquals(32, json.getInt("weather"))
        assertEquals(2, json.getInt("screens"))
        assertEquals(16, json.getInt("attacker_status"))

        // Doubles must fail closed even when battleStateReadVerified == true.
        val doublesLimits = linkedSetOf<CalcLimitation>()
        assertNull(UnboundCalcInputs.prepareLiveBattleSingles(
            verifiedBattleProfile,
            liveSinglesRequest.copy(field = CalcFieldInput(gameType = CalcGameTypes.DOUBLES)),
            doublesLimits
        ))
        assertTrue(CalcLimitation.FIELD_CONDITION_NOT_MODELLED in doublesLimits)

        // Missing live curHP on Multiscale / Blaze must fail closed (never default to full HP).
        val missingHpLimits = linkedSetOf<CalcLimitation>()
        assertNull(UnboundCalcInputs.prepareLiveBattleSingles(
            verifiedBattleProfile,
            liveSinglesRequest.copy(defender = liveSinglesRequest.defender.copy(curHP = null)),
            missingHpLimits
        ))
        assertTrue(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN in missingHpLimits)
    }

    @Test
    fun `H and S and vanilla FireRed and Emerald retain their capability and trust behavior`() {
        val baselineRequest = DamageCalculationRequest(
            attacker = CalcPokemonInput("Machamp"), defender = CalcPokemonInput("Snorlax"), move = CalcMoveInput("Rock Slide")
        )
        val hns = profile("heart_and_soul")
        val hnsRow = CalcCapabilityPolicy.capabilityFor(hns)!!
        assertEquals(CalcRuleset.HNS_2_0_5, hnsRow.ruleset)
        assertEquals(CalcSupport.ESTIMATED, hnsRow.ceiling)
        assertEquals("hns_2_0_5", hnsRow.contentSource)
        assertEquals(3, hnsRow.mechanicsGeneration)
        assertTrue(hnsRow.alwaysLimitations.isEmpty())
        val hnsRefusal = CalcRequestBoundary.build(hns, null, baselineRequest) as CalcRequestOutcome.Refused
        assertTrue(CalcLimitation.CATEGORY_SPLIT_TOGGLE_UNREADABLE in hnsRefusal.verdict.blockingLimitations)

        val unboundRequest = ready().request
        val forgedDispatch = baselineRequest.copy(typeSystem = unboundRequest.typeSystem,
            unboundOperands = unboundRequest.unboundOperands)
        for (id in listOf("vanilla_firered", "vanilla_emerald")) {
            val vanilla = profile(id)
            val result = CalcRequestBoundary.build(vanilla, exact(vanilla), forgedDispatch) as CalcRequestOutcome.Ready
            assertEquals(CalcRuleset.VANILLA_GEN3, result.verdict.ruleset)
            assertEquals(CalcSupport.VERIFIED, result.verdict.support)
            assertTrue(result.verdict.limitations.isEmpty())
            assertEquals(3, result.request.gen)
            assertNull(result.request.unboundOperands)
            assertFalse(JSONObject(buildCalcRequestJson(result.request)).has("typeSystem"))
            val untrusted = CalcRequestBoundary.build(vanilla, null, baselineRequest) as CalcRequestOutcome.Ready
            assertEquals(CalcSupport.ESTIMATED, untrusted.verdict.support)
        }
    }
}
