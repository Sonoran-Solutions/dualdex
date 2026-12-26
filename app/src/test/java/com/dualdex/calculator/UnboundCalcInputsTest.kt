package com.dualdex.calculator

import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.unbound.UnboundDataPack
import com.dualdex.pokemon.unbound.UnboundNameTables
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.TimeUnit

/** Operand wiring and fail-closed refusals of the Unbound adapter for unbound-cfru.js. */
class UnboundCalcInputsTest {
    private val attackerRaw = CalcUnboundParticipant(
        speciesId = 4, stats = CalcRawStats(120, 100, 90, 130, 110), maxHp = 150,
        types = listOf(PokemonType.FIRE)
    )
    private val defenderRaw = CalcUnboundParticipant(
        speciesId = 1, stats = CalcRawStats(95, 105, 80, 115, 125), maxHp = 200,
        types = listOf(PokemonType.WATER)
    )
    private val base = DamageCalculationRequest(
        attacker = CalcPokemonInput("Charmander", unbound = attackerRaw, curHP = 150),
        defender = CalcPokemonInput("Bulbasaur", unbound = defenderRaw, curHP = 200),
        move = CalcMoveInput("Flamethrower")
    )
    private val doublesField = CalcFieldInput(gameType = CalcGameTypes.DOUBLES)
    private val noPartners = UnboundDoublesState(
        helpingHand = false, attackerPartnerAbilityId = null, defenderPartnerAbilityId = null
    )
    private val grounded = UnboundBattleContext(attackerGrounded = true, defenderGrounded = true)

    private fun DamageCalculationRequest.move(name: String) = copy(move = CalcMoveInput(name))
    private fun DamageCalculationRequest.attacker(change: CalcPokemonInput.() -> CalcPokemonInput) =
        copy(attacker = attacker.change())
    private fun DamageCalculationRequest.defender(change: CalcPokemonInput.() -> CalcPokemonInput) =
        copy(defender = defender.change())

    private fun prepared(
        request: DamageCalculationRequest,
        context: UnboundBattleContext? = null
    ): JSONObject {
        val limitations = linkedSetOf<CalcLimitation>()
        val operands = UnboundCalcInputs.prepare(request, limitations, context)
        assertNotNull("unexpected refusal: $limitations", operands)
        assertTrue("a prepared request must carry no blocker", limitations.none { it.blocksCalculation })
        return operands!!.toJson()
    }

    private fun operands(request: DamageCalculationRequest, context: UnboundBattleContext? = null): JSONObject =
        prepared(request, context).getJSONObject("unbound")

    private fun assertRefused(
        reason: CalcLimitation,
        request: DamageCalculationRequest,
        context: UnboundBattleContext? = null
    ) {
        val limitations = linkedSetOf<CalcLimitation>()
        assertNull("expected $reason", UnboundCalcInputs.prepare(request, limitations, context))
        assertEquals(setOf(reason), limitations.toSet())
    }

    private fun JSONObject.assertValues(vararg expected: Pair<String, Int>) =
        expected.forEach { (key, value) ->
            assertTrue("missing $key", has(key))
            assertEquals(key, value, getInt(key))
        }

    private fun moveName(id: Int): String = requireNotNull(UnboundDataPack.getMove(id)) { "move $id" }.name

    // --- State-free additions on the production (context-free) path ---------------------------

    @Test
    fun `a plain hit still sends exactly the original 24 fields`() {
        assertEquals(24, operands(base).length())
    }

    @Test
    fun `high power and recharge moves use the ROM power`() {
        for ((name, power) in listOf(
            "Self-Destruct" to 200, "Explosion" to 250, "V-create" to 180, "Eternabeam" to 160,
            "Blast Burn" to 150, "Roar of Time" to 150
        )) operands(base.move(name)).assertValues("power" to power)
    }

    @Test
    fun `every single status condition maps to its status1 bit`() {
        for ((name, bit) in listOf("psn" to 8, "brn" to 16, "frz" to 32, "par" to 64, "tox" to 128)) {
            operands(base.attacker { copy(status = name) }).assertValues("attacker_status" to bit)
        }
        assertRefused(CalcLimitation.STATUS_NOT_MODELLED, base.attacker { copy(status = "slp") })
        assertRefused(CalcLimitation.STATUS_NOT_MODELLED, base.attacker { copy(status = "???") })
        val marvelScale = base.defender { copy(abilityId = 63) }
        operands(marvelScale).assertValues("defender_status" to 0)
        operands(marvelScale.defender { copy(status = "slp") }).assertValues("defender_status" to 1)
    }

    @Test
    fun `party status words drop the Toxic counter and refuse impossible combinations`() {
        fun party(word: Long?) = base.attacker {
            copy(
                origin = CalcInputOrigin.LIVE_READ, boosts = StatBlock(), abilityId = 0,
                unbound = attackerRaw.copy(
                    partyMoveIds = listOf(53, 0, 0, 0), partyHeldItemId = 0, partyStatus = word
                )
            )
        }
        operands(party(0x20)).assertValues("attacker_status" to 32)
        operands(party(0x380)).assertValues("attacker_status" to 128)
        for (word in listOf(null, 3L, 0x18L, 0x90L, 0x300L, 0x28L, 0x1000L, 0x1008L, 0x1_0000_0008L)) {
            assertRefused(CalcLimitation.STATUS_NOT_MODELLED, party(word))
        }
    }

    @Test
    fun `type changing abilities send the ROM's enabled boost switch`() {
        for (id in listOf(135, 136, 137, 138, 237)) {
            operands(base.attacker { copy(abilityId = id) })
                .assertValues("attacker_ability" to id, "old_ate_boost" to 1)
        }
        assertFalse(operands(base.attacker { copy(abilityId = 152) }).has("old_ate_boost"))
    }

    @Test
    fun `Fur Coat Punk Rock and Shadow Shield families keep their conditional operands`() {
        // Ability 208 cuts non-contact damage, so the move flags always travel with it.
        operands(base.defender { copy(abilityId = 208) }).assertValues("move_flags" to 1)
        operands(base.attacker { copy(abilityId = 144, curHP = 60) })
            .assertValues("attacker_hp" to 60, "attacker_max_hp" to 150)
        val liveUnknownHp = base.attacker {
            copy(origin = CalcInputOrigin.LIVE_READ, boosts = StatBlock(), abilityId = 144, itemId = 0, curHP = null)
        }
        assertRefused(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN, liveUnknownHp)
    }

    @Test
    fun `Parental Bond is active only for the moves CFRU lets strike twice`() {
        val bond = base.attacker { copy(abilityId = 151) }
        operands(bond).assertValues("parental_bond_active" to 1)
        operands(bond.move("Explosion")).assertValues("parental_bond_active" to 0)
        operands(bond.move("Solar Beam"), UnboundBattleContext()).assertValues("parental_bond_active" to 0)
        operands(bond.move("Double Kick"), UnboundBattleContext()).assertValues("parental_bond_active" to 0)
        for (name in listOf("Seismic Toss", "Sonic Boom", "Super Fang", "Knock Off", "Brine", "Twineedle")) {
            assertRefused(CalcLimitation.UNBOUND_MOVE_NOT_MODELLED, bond.move(name), UnboundBattleContext())
        }
        // The first strike would change a stat that the second strike reads.
        for (name in listOf(
            "Overheat", "Draco Meteor", "Leaf Storm", "Psycho Boost", "Superpower", "Close Combat", "Hammer Arm",
            "V-create", "Acid Spray", "Ancient Power", "Meteor Mash", "Crunch", "Shadow Ball"
        )) assertRefused(CalcLimitation.UNBOUND_MOVE_NOT_MODELLED, bond.move(name), UnboundBattleContext())
        // The exact-ROM move table does not identify these, so no user can calculate them.
        for (name in listOf("Power-Up Punch", "Clanging Scales", "Mystical Fire")) {
            assertRefused(CalcLimitation.MOVE_NOT_IN_PINNED_DATA, bond.move(name), UnboundBattleContext())
        }
        operands(base.move("Overheat")) // Without Parental Bond there is no second strike.
        operands(bond.move("Snarl").copy(field = doublesField),
            UnboundBattleContext(doubles = noPartners.copy(defenderPartnerAbilityId = 0)))
            .assertValues("parental_bond_active" to 0)
        val spread = bond.move("Heat Wave").copy(field = doublesField)
        operands(spread, UnboundBattleContext(doubles = noPartners)).assertValues("parental_bond_active" to 1)
        operands(spread, UnboundBattleContext(doubles = noPartners.copy(defenderPartnerAbilityId = 0)))
            .assertValues("parental_bond_active" to 0)
    }

    @Test
    fun `several strikes refuse a status that would switch on Marvel Scale between them`() {
        val refusal = CalcLimitation.UNBOUND_MOVE_NOT_MODELLED
        val context = UnboundBattleContext()
        val bond = base.attacker { copy(abilityId = 151) }
        val healthy = bond.defender { copy(abilityId = 63) }

        assertRefused(refusal, healthy.move("Body Slam"))
        operands(healthy.move("Body Slam").defender { copy(status = "par") })
            .assertValues("parental_bond_active" to 1, "defender_status" to 64)
        operands(bond.move("Body Slam")).assertValues("parental_bond_active" to 1)
        operands(base.move("Body Slam").defender { copy(abilityId = 63) }).assertValues("defender_status" to 0)
        // A spread move that hits two targets is a single strike.
        operands(healthy.move("Heat Wave").copy(field = doublesField),
            UnboundBattleContext(doubles = noPartners.copy(defenderPartnerAbilityId = 0)))
            .assertValues("parental_bond_active" to 0)

        operands(healthy.move("Earthquake"))
            .assertValues("parental_bond_active" to 1, "defender_status" to 0, "move_inflicts_status" to 0)

        // Every admitted move that CFRU lets burn, freeze, paralyse, or poison; nothing else changes.
        val inflicting = setOf(
            "Fire Punch", "Ember", "Flamethrower", "Fire Blast", "Flame Wheel", "Sacred Fire", "Heat Wave",
            "Blaze Kick", "Lava Plume", "Flare Blitz", "Scald", "Blue Flare", "Searing Shot",
            "Ice Punch", "Ice Beam", "Blizzard", "Powder Snow", "Freeze-Dry",
            "Thunder Punch", "Body Slam", "Thunder Shock", "Thunderbolt", "Thunder", "Lick", "Spark",
            "Dragon Breath", "Volt Tackle", "Discharge", "Force Palm", "Bolt Strike",
            "Poison Sting", "Sludge", "Sludge Bomb", "Poison Fang", "Poison Tail", "Cross Poison",
            "Gunk Shot", "Poison Jab", "Sludge Wave", "Tri Attack", "Fire Fang", "Ice Fang", "Thunder Fang"
        )
        fun prepares(request: DamageCalculationRequest) =
            UnboundCalcInputs.prepare(request, linkedSetOf(), context) != null
        val moves = UnboundCalcInputs.run {
            ordinaryMoves + specialMoveKinds.keys + twoStrikeMoves + twoToFiveStrikeMoves
        }.map(::moveName)
        assertEquals(inflicting, moves.filter {
            prepares(bond.move(it)) && !prepares(healthy.move(it))
        }.toSet())
        for (name in inflicting) assertRefused(refusal, healthy.move(name), context)

        // Twineedle strikes twice on its own.
        val twineedle = base.move("Twineedle").defender { copy(abilityId = 63) }
        assertRefused(refusal, twineedle, context)
        operands(twineedle.defender { copy(status = "psn") }, context).assertValues("hits_max" to 2)
        operands(base.move("Twineedle"), context).assertValues("hits_max" to 2)
    }

    @Test
    fun `a frostbitten user says whether its move thaws it`() {
        val thaws = 1 shl 8
        fun flags(name: String, status: String? = "frz") =
            operands(base.move(name).attacker { copy(status = status, abilityId = 62) })
        for (name in listOf("Scald", "Flame Wheel", "Sacred Fire", "Flare Blitz")) {
            flags(name).assertValues("attacker_status" to 32)
            assertEquals(name, thaws, flags(name).getInt("move_flags") and thaws)
            assertFalse(flags(name, status = "brn").has("move_flags"))
        }
        assertEquals(0, flags("Flamethrower").getInt("move_flags") and thaws)
    }

    @Test
    fun `Gems and resist Berries carry the exact CFRU type`() {
        val gemTypes = listOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 10, 11, 12, 13, 14, 15, 16, 17, 23)
        gemTypes.forEachIndexed { index, type ->
            if (590 + index == 604) return@forEachIndexed
            operands(base.attacker { copy(itemId = 590 + index) }).assertValues(
                "attacker_hold_effect" to 94, "attacker_item_param" to type, "old_gem_boost" to 1
            )
        }
        // Public CFRU puts Ice Gem at 604, but the exact-ROM name table does not identify that row.
        assertEquals(0, UnboundNameTables.ITEM[604])
        assertFalse(UnboundCalcInputs.isSupportedItemId(604))
        assertRefused(
            CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED,
            base.move("Ice Beam").attacker { copy(itemId = 604) }
        )
        for (id in 1..728) {
            if (UnboundCalcInputs.isSupportedItemId(id)) assertTrue("item $id", UnboundNameTables.ITEM[id] > 0)
        }
        val berries = mapOf(
            "Occa Berry" to 10, "Passho Berry" to 11, "Wacan Berry" to 13, "Rindo Berry" to 12,
            "Yache Berry" to 15, "Chople Berry" to 1, "Kebia Berry" to 3, "Shuca Berry" to 4,
            "Coba Berry" to 2, "Payapa Berry" to 14, "Tanga Berry" to 6, "Charti Berry" to 5,
            "Kasib Berry" to 7, "Haban Berry" to 16, "Colbur Berry" to 17, "Babiri Berry" to 8,
            "Chilan Berry" to 0, "Roseli Berry" to 23
        )
        for ((name, type) in berries) {
            operands(base.defender { copy(item = name) })
                .assertValues("defender_hold_effect" to 95, "defender_item_param" to type)
            // Held by the attacker the same Berry does nothing.
            operands(base.attacker { copy(item = name) }).assertValues("attacker_hold_effect" to 0)
        }
    }

    @Test
    fun `species locked items follow the holder's National Dex`() {
        fun held(species: String, item: String) = operands(base.copy(
            attacker = CalcPokemonInput(species, item = item), defender = CalcPokemonInput("Bulbasaur")
        ))
        for ((species, item, effect) in listOf(
            Triple("Pikachu", "Light Ball", 45), Triple("Marowak", "Thick Club", 65),
            Triple("Clamperl", "Deep Sea Tooth", 35), Triple("Latios", "Soul Dew", 34)
        )) {
            held(species, item).assertValues("attacker_hold_effect" to effect, "attacker_species_item_active" to 1)
            held("Charmander", item).assertValues("attacker_species_item_active" to 0)
        }
        for ((species, active) in listOf("Clamperl" to 1, "Bulbasaur" to 0)) {
            operands(base.copy(defender = CalcPokemonInput(species, item = "Deep Sea Scale")))
                .assertValues("defender_hold_effect" to 36, "defender_species_item_active" to active)
        }
    }

    // --- Context gating -----------------------------------------------------------------------

    @Test
    fun `special moves need a battle context and reach the engine with their exact kind`() {
        val context = UnboundBattleContext(
            attackerTailwind = false, defenderTailwind = true, attackerWeight = 905, defenderWeight = 69,
            attackerAccuracyStage = 0, attackerEvasionStage = 0
        )
        for ((id, kind) in UnboundCalcInputs.specialMoveKinds) {
            val request = base.move(moveName(id))
            assertFalse("$id must not also be ordinary", id in UnboundCalcInputs.ordinaryMoves)
            assertRefused(CalcLimitation.UNBOUND_MOVE_NOT_MODELLED, request)
            operands(request, context).assertValues("move_kind" to kind)
        }
        for (id in UnboundCalcInputs.twoStrikeMoves + UnboundCalcInputs.twoToFiveStrikeMoves) {
            assertFalse("$id must not also be ordinary", id in UnboundCalcInputs.ordinaryMoves)
            assertRefused(CalcLimitation.UNBOUND_MOVE_NOT_MODELLED, base.move(moveName(id)))
        }
        // A context never widens the domain beyond the reviewed lists.
        for (name in listOf("Swords Dance", "Magnitude", "Triple Kick", "Dragon Darts", "Fissure", "Counter")) {
            assertRefused(CalcLimitation.UNBOUND_MOVE_NOT_MODELLED, base.move(name), context)
        }
    }

    @Test
    fun `special moves send the observed operands they depend on`() {
        val request = base
            .attacker { copy(curHP = 40, boosts = StatBlock(atk = 1, def = 2, spa = -3, spe = -1)) }
            .defender { copy(curHP = 77, status = "par", boosts = StatBlock(atk = -2, spe = 3)) }
        fun of(name: String, context: UnboundBattleContext = UnboundBattleContext()) =
            operands(request.move(name), context)

        of("Sonic Boom").assertValues("fixed_damage" to 20)
        of("Dragon Rage").assertValues("fixed_damage" to 40)
        of("Super Fang").assertValues("defender_hp" to 77)
        of("Brine").assertValues("defender_hp" to 77, "defender_max_hp" to 200)
        of("Eruption").assertValues("attacker_hp" to 40, "attacker_max_hp" to 150)
        of("Reversal").assertValues("attacker_hp" to 40, "attacker_max_hp" to 150)
        of("Body Press").assertValues("attacker_defense" to 100, "attacker_defense_stage" to 8)
        of("Foul Play").assertValues("defender_attack" to 95, "defender_attack_stage" to 4)
        of("Hex").assertValues("defender_status" to 64)
        of("Venoshock").assertValues("defender_status" to 64)
        of("Heavy Slam", UnboundBattleContext(attackerWeight = 905, defenderWeight = 69))
            .assertValues("attacker_weight" to 905, "defender_weight" to 69)
        of("Gyro Ball", UnboundBattleContext(attackerTailwind = false, defenderTailwind = true)).assertValues(
            "attacker_speed" to 90, "attacker_speed_stage" to 5, "attacker_tailwind" to 0,
            "defender_speed" to 80, "defender_speed_stage" to 9, "defender_tailwind" to 1, "defender_status" to 64
        )
        // Only raised stages count: +1 Attack, +2 Defense, +1 accuracy.
        of("Stored Power", UnboundBattleContext(attackerAccuracyStage = 1, attackerEvasionStage = -2))
            .assertValues("attacker_positive_stages" to 4)
    }

    @Test
    fun `special moves refuse unobserved or impossible state`() {
        val move = CalcLimitation.UNBOUND_MOVE_NOT_MODELLED
        val empty = UnboundBattleContext()
        val hpUnknown = base.attacker { copy(curHP = null) }.defender { copy(curHP = null) }
        for (name in listOf("Super Fang", "Brine", "Eruption", "Flail")) {
            assertRefused(CalcLimitation.LIVE_PARTICIPANT_STATE_UNKNOWN, hpUnknown.move(name), empty)
        }
        for (name in listOf("Low Kick", "Grass Knot", "Heavy Slam", "Gyro Ball", "Electro Ball", "Power Trip")) {
            assertRefused(move, base.move(name), empty)
        }
        assertRefused(move, base.move("Heat Crash"), UnboundBattleContext(defenderWeight = 69))
        assertRefused(move, base.move("Low Kick"), UnboundBattleContext(defenderWeight = 0))
        assertRefused(move, base.move("Gyro Ball"), UnboundBattleContext(attackerTailwind = false))
        assertRefused(move, base.move("Stored Power"), UnboundBattleContext(attackerAccuracyStage = 0))
        assertRefused(
            CalcLimitation.BOOSTS_OUT_OF_RANGE, base.move("Stored Power"),
            UnboundBattleContext(attackerAccuracyStage = 7, attackerEvasionStage = 0)
        )
        assertRefused(
            CalcLimitation.STAT_VALUES_OUT_OF_RANGE,
            base.move("Gyro Ball").defender {
                copy(unbound = defenderRaw.copy(stats = defenderRaw.stats.copy(speed = 0)))
            },
            UnboundBattleContext(attackerTailwind = false, defenderTailwind = false)
        )
    }

    @Test
    fun `Electro Ball refuses a target whose effective Speed truncates to zero`() {
        // 5 Speed at -6 is 1, and paralysis halves that to 0.
        val slow = base.defender {
            copy(
                status = "par", boosts = StatBlock(spe = -6),
                unbound = defenderRaw.copy(stats = defenderRaw.stats.copy(speed = 5))
            )
        }
        val still = UnboundBattleContext(attackerTailwind = false, defenderTailwind = false)
        assertRefused(CalcLimitation.STAT_VALUES_OUT_OF_RANGE, slow.move("Electro Ball"), still)
        operands(slow.move("Gyro Ball"), still).assertValues("defender_speed" to 5)
        operands(slow.move("Electro Ball"), still.copy(defenderTailwind = true))
        operands(slow.move("Electro Ball").defender { copy(status = null) }, still)
        val chlorophyll = slow.move("Electro Ball").defender { copy(abilityId = 34) }
        assertRefused(CalcLimitation.STAT_VALUES_OUT_OF_RANGE, chlorophyll, still)
        operands(chlorophyll.copy(field = CalcFieldInput(weather = "Sun")), still)
    }

    @Test
    fun `Knock Off and Acrobatics follow the held items`() {
        val knockOff = base.move("Knock Off")
        operands(knockOff, UnboundBattleContext()).assertValues("defender_item_removable" to 0)
        val holding = knockOff.defender { copy(item = "Eviolite") }
        assertRefused(CalcLimitation.UNBOUND_MOVE_NOT_MODELLED, holding, UnboundBattleContext())
        for (removable in listOf(true, false)) {
            operands(holding, UnboundBattleContext(defenderItemRemovable = removable))
                .assertValues("defender_item_removable" to if (removable) 1 else 0)
        }
        fun acrobatics(item: Int, ability: Int = 0) = operands(
            base.move("Acrobatics").attacker { copy(itemId = item, abilityId = ability) }, UnboundBattleContext()
        ).getInt("attacker_itemless")
        assertEquals(1, acrobatics(0))
        assertEquals(1, acrobatics(592))                // Flying Gem is spent first
        assertEquals(0, acrobatics(590))                // Normal Gem is not
        assertEquals(0, acrobatics(592, ability = 138)) // Normalize: the move is Normal
        assertEquals(1, acrobatics(590, ability = 138))
        assertEquals(0, acrobatics(55))
    }

    @Test
    fun `multi strike moves send their strike range`() {
        val context = UnboundBattleContext()
        operands(base.move("Dual Chop"), context).assertValues("hits_min" to 2, "hits_max" to 2)
        operands(base.move("Rock Blast"), context).assertValues("hits_min" to 2, "hits_max" to 5)
        val skillLink = base.attacker { copy(abilityId = 79) }
        operands(skillLink.move("Rock Blast"), context).assertValues("hits_min" to 5, "hits_max" to 5)
        operands(skillLink.move("Dual Chop"), context).assertValues("hits_min" to 2, "hits_max" to 2)
    }

    @Test
    fun `state dependent abilities and the Metronome item need their observation`() {
        val modifier = CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED
        val cases = listOf<Triple<Int, String, (Boolean) -> UnboundBattleContext>>(
            Triple(18, "flash_fire_active") { UnboundBattleContext(flashFireActive = it) },
            Triple(125, "defender_already_moved") { UnboundBattleContext(defenderAlreadyMoved = it) },
            Triple(145, "slow_start_active") { UnboundBattleContext(slowStartActive = it) },
            Triple(230, "stakeout_active") { UnboundBattleContext(stakeoutActive = it) }
        )
        for ((ability, field, context) in cases) {
            val request = base.attacker { copy(abilityId = ability) }
            assertRefused(modifier, request)
            assertRefused(modifier, request, UnboundBattleContext())
            operands(request, context(true)).assertValues(field to 1)
            operands(request, context(false)).assertValues(field to 0)
        }
        val metronome = base.attacker { copy(item = "Metronome") }
        assertRefused(modifier, metronome)
        for (percent in listOf(-20, 30, 120)) {
            assertRefused(modifier, metronome, UnboundBattleContext(metronomePercent = percent))
        }
        operands(metronome, UnboundBattleContext(metronomePercent = 40))
            .assertValues("attacker_hold_effect" to 111, "attacker_metronome_percent" to 40)
    }

    @Test
    fun `terrain and Hail need a context and Snow never reaches a CFRU ROM`() {
        val field = CalcLimitation.FIELD_CONDITION_NOT_MODELLED
        for ((name, id) in listOf("Electric" to 1, "Grassy" to 2, "Misty" to 3, "Psychic" to 4)) {
            val request = base.copy(field = CalcFieldInput(terrain = name))
            assertRefused(field, request)
            assertRefused(field, request, UnboundBattleContext(attackerGrounded = true))
            assertRefused(field, request, UnboundBattleContext(defenderGrounded = true))
            operands(request, UnboundBattleContext(attackerGrounded = true, defenderGrounded = false))
                .assertValues("terrain" to id, "attacker_grounded" to 1, "defender_grounded" to 0)
        }
        assertRefused(field, base.copy(field = CalcFieldInput(terrain = "Lava")), grounded)

        val hail = base.copy(field = CalcFieldInput(weather = "Hail"))
        assertRefused(field, hail)
        operands(hail, UnboundBattleContext()).assertValues("weather" to 128)
        assertRefused(field, base.copy(field = CalcFieldInput(weather = "Snow")), UnboundBattleContext())
    }

    @Test
    fun `Grassy Terrain names the halved Ground moves explicitly`() {
        val grassy = base.copy(field = CalcFieldInput(terrain = "Grassy"))
        operands(grassy.move("Earthquake"), grounded).assertValues("move_kind" to 27)
        operands(grassy.move("Bulldoze"), grounded).assertValues("move_kind" to 27)
        operands(grassy.move("Earth Power"), grounded).assertValues("move_kind" to 0)
        assertFalse(operands(base.move("Earthquake"), grounded).has("move_kind"))
    }

    @Test
    fun `Doubles needs its observed state and Singles rejects it`() {
        val field = CalcLimitation.FIELD_CONDITION_NOT_MODELLED
        val request = base.copy(field = doublesField)
        assertRefused(field, request)
        assertRefused(field, request, UnboundBattleContext())
        assertRefused(field, base, UnboundBattleContext(doubles = noPartners))
        assertRefused(field, base.copy(field = CalcFieldInput(gameType = "doubles")), UnboundBattleContext())

        val json = prepared(request, UnboundBattleContext(doubles = noPartners))
        assertEquals(CalcGameTypes.DOUBLES, json.getJSONObject("field").getString("gameType"))
        json.getJSONObject("unbound").assertValues(
            "is_spread" to 0, "target_count" to 1, "defender_side_count" to 1, "helping_hand" to 0,
            "battery" to 0, "power_spot" to 0, "steely_spirit" to 0, "friend_guard" to 0
        )
        assertEquals(CalcGameTypes.SINGLES, prepared(base).getJSONObject("field").getString("gameType"))
    }

    @Test
    fun `Doubles counts living targets and maps each partner ability`() {
        fun of(name: String, attackerPartner: Int?, defenderPartner: Int?) = operands(
            base.move(name).copy(field = doublesField),
            UnboundBattleContext(doubles = UnboundDoublesState(true, attackerPartner, defenderPartner))
        )
        of("Rock Slide", 0, null).assertValues("is_spread" to 1, "target_count" to 1, "helping_hand" to 1)
        of("Rock Slide", 0, 0).assertValues("is_spread" to 1, "target_count" to 2, "defender_side_count" to 2)
        of("Earthquake", null, 0).assertValues("is_spread" to 1, "target_count" to 2)
        of("Earthquake", 0, 0).assertValues("is_spread" to 1, "target_count" to 3)
        of("Flamethrower", 0, 0).assertValues("is_spread" to 0, "target_count" to 1)
        of("Flamethrower", 233, 0).assertValues("battery" to 1, "power_spot" to 0, "steely_spirit" to 0)
        of("Flamethrower", 251, 0).assertValues("battery" to 0, "power_spot" to 1, "steely_spirit" to 0)
        of("Flamethrower", 162, 224).assertValues("steely_spirit" to 1, "friend_guard" to 1)
        // The boosting abilities belong to the attacker's side and Friend Guard to the target's.
        of("Flamethrower", 224, 233).assertValues("battery" to 0, "friend_guard" to 0)
    }

    @Test
    fun `Doubles refuses partners whose field wide effect is not modelled`() {
        val modifier = CalcLimitation.UNBOUND_MODIFIER_NOT_MODELLED
        val request = base.copy(field = doublesField)
        fun context(attacker: Int?, defender: Int?) =
            UnboundBattleContext(doubles = UnboundDoublesState(false, attacker, defender))
        // Field effects, redirection, a mid-move item, and IDs without an exact-ROM identity (74, 292).
        for (id in listOf(13, 31, 74, 131, 132, 133, 134, 153, 154, 205, 229, 256, 292, -1, 9999)) {
            assertRefused(modifier, request, context(id, 0))
            assertRefused(modifier, request, context(0, id))
        }
        // Air Lock would cancel the Sun that the operands claim.
        val sun = request.copy(field = doublesField.copy(weather = "Sun"))
        assertRefused(modifier, sun, context(256, 0))
        assertRefused(modifier, sun, context(0, 256))
        operands(sun, context(0, 0)).assertValues("weather" to 32)
        for (id in UnboundCalcInputs.reviewedPartnerAbilities - 0) {
            assertTrue("partner ability $id", UnboundNameTables.ABILITY[id] > 0)
        }
        assertRefused(modifier, request.defender { copy(item = "Occa Berry") }, context(192, 0))
        operands(request, context(192, 0))
        assertRefused(modifier, request.move("Explosion"), context(0, 6))
    }

    @Test
    fun `live Singles entrypoint accepts a context but never Doubles or manual terrain`() {
        val profile = com.dualdex.romhack.ProfileLoader.parseProfile(
            repoFile("app/src/main/assets/profiles/unbound.json").readText()
        ).copy(battleStateReadVerified = true)
        fun live(input: CalcPokemonInput) = input.copy(
            origin = CalcInputOrigin.LIVE_READ, boosts = StatBlock(), abilityId = 0, itemId = 0
        )
        val request = base.copy(
            attacker = live(base.attacker), defender = live(base.defender)
        )
        fun prepare(input: DamageCalculationRequest, context: UnboundBattleContext?, verified: Boolean = true) =
            linkedSetOf<CalcLimitation>().let { limits ->
                UnboundCalcInputs.prepareLiveBattleSingles(
                    profile.copy(battleStateReadVerified = verified), input, limits, context
                ) to limits.toSet()
            }
        assertNotNull(prepare(request, grounded).first)
        for (name in listOf("Electric", "Grassy", "Misty", "Psychic")) {
            val manual = request.copy(field = CalcFieldInput(terrain = name))
            for (context in listOf(grounded, null)) {
                val (operands, limits) = prepare(manual, context)
                assertNull("live $name Terrain is not observed", operands)
                assertEquals(setOf(CalcLimitation.FIELD_CONDITION_NOT_MODELLED), limits)
                assertRefused(CalcLimitation.FIELD_CONDITION_NOT_MODELLED, manual, context)
            }
        }
        assertEquals(
            setOf(CalcLimitation.UNBOUND_LIVE_BATTLE_STATE_UNAVAILABLE), prepare(request, grounded, false).second
        )
        // Both entry points refuse live Doubles, and one live participant is enough.
        val doublesContext = UnboundBattleContext(doubles = noPartners)
        val liveDoubles = request.copy(field = doublesField)
        for (input in listOf(
            liveDoubles, liveDoubles.copy(attacker = base.attacker), liveDoubles.copy(defender = base.defender)
        )) {
            val (operands, limits) = prepare(input, doublesContext)
            assertNull(operands)
            assertEquals(setOf(CalcLimitation.FIELD_CONDITION_NOT_MODELLED), limits)
            assertRefused(CalcLimitation.FIELD_CONDITION_NOT_MODELLED, input, doublesContext)
        }
        operands(base.copy(field = doublesField), doublesContext).assertValues("target_count" to 1)
    }

    // --- Contract with the shipped engine -----------------------------------------------------

    /** Every operand set the adapter can emit must be one that the shipped bundle accepts. */
    @Test
    fun `the shipped engine accepts every operand combination the adapter emits`() {
        val full = UnboundBattleContext(
            attackerGrounded = true, defenderGrounded = true, attackerTailwind = true, defenderTailwind = false,
            attackerWeight = 905, defenderWeight = 69, attackerAccuracyStage = 1, attackerEvasionStage = 0,
            defenderItemRemovable = true, defenderAlreadyMoved = true, stakeoutActive = true,
            flashFireActive = true, slowStartActive = true, metronomePercent = 60
        )
        val pair = full.copy(doubles = UnboundDoublesState(true, 233, 224))
        val doubles = CalcFieldInput(gameType = CalcGameTypes.DOUBLES, defenderSide = SideConditions(true, true))
        val requests = JSONArray()
        var refused = 0
        fun emit(request: DamageCalculationRequest, context: UnboundBattleContext?) {
            val operands = UnboundCalcInputs.prepare(request, linkedSetOf(), context)
            if (operands == null) refused++ else requests.put(operands.toJson())
        }

        val moves = UnboundCalcInputs.run {
            ordinaryMoves + specialMoveKinds.keys + twoStrikeMoves + twoToFiveStrikeMoves
        }
        for (id in moves) {
            assertTrue("move $id", UnboundDataPack.getMove(id)!!.category != MoveCategory.STATUS)
            val request = base.move(moveName(id))
            emit(request, full)
            emit(request.copy(field = CalcFieldInput(weather = "Hail", terrain = "Grassy")), full)
            emit(request.copy(field = doubles), pair)
            emit(request.attacker { copy(abilityId = 151) }.copy(field = doubles), pair)
            for (status in listOf(null, "par")) emit(
                request.attacker { copy(abilityId = 151) }.defender { copy(abilityId = 63, status = status) }, full
            )
        }
        for (ability in 0..263) for (name in listOf("Flamethrower", "Rock Blast", "Gyro Ball")) {
            emit(base.move(name).attacker { copy(abilityId = ability) }, full)
            emit(base.move(name).defender { copy(abilityId = ability) }, full)
        }
        for (item in 0..728) {
            emit(base.attacker { copy(itemId = item) }, full)
            emit(base.defender { copy(itemId = item) }, full)
            emit(base.move("Acrobatics").attacker { copy(itemId = item) }, full)
        }
        for (status in listOf("psn", "brn", "frz", "par", "tox")) for (id in moves) {
            emit(base.move(moveName(id)).attacker { copy(status = status) }, full)
        }
        // Down to the Speeds that truncate to zero, which only Electro Ball must refuse.
        for (name in listOf("Electro Ball", "Gyro Ball")) for (speed in 1..9) for (stage in -6..0) {
            for (status in listOf(null, "par")) emit(base.move(name).defender {
                copy(
                    status = status, boosts = StatBlock(spe = stage),
                    unbound = defenderRaw.copy(stats = defenderRaw.stats.copy(speed = speed))
                )
            }, full)
        }
        assertEquals(0, moves.size - moves.count { UnboundDataPack.getMoveByName(moveName(it))?.id == it })
        assertTrue("too few emitted requests: ${requests.length()} ($refused refused)", requests.length() > 1200)

        val script = """
            const fs = require('fs'), vm = require('vm');
            const box = vm.createContext({ DualDexCalc: { calculateDamage() { throw new Error('base engine'); } } });
            vm.runInContext(fs.readFileSync(process.argv[1], 'utf8'), box);
            const failures = [];
            for (const request of JSON.parse(fs.readFileSync(0, 'utf8'))) {
              const text = JSON.stringify(request);
              const out = JSON.parse(box.DualDexCalc.calculateDamage(text));
              if (!out.success || out.damage.length !== 16 || out.damage.some(v => !Number.isInteger(v))) {
                failures.push(out.error + ' ' + text);
              }
            }
            console.log(failures.length + ' failures\n' + failures.slice(0, 5).join('\n'));
        """.trimIndent()
        val process = ProcessBuilder(
            "node", "-e", script, repoFile("app/src/main/assets/unbound_calc_bundle.js").path
        ).redirectErrorStream(true).start()
        process.outputStream.bufferedWriter().use { it.write(requests.toString()) }
        val output = process.inputStream.bufferedReader().readText()
        assertTrue("node did not finish", process.waitFor(60, TimeUnit.SECONDS))
        assertEquals("0 failures", output.trim())
    }

    private fun repoFile(path: String): File =
        generateSequence(File(System.getProperty("user.dir"))) { it.parentFile }
            .map { File(it, path) }.first { it.isFile }
}
