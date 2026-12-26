package com.dualdex.companion.ui

import com.dualdex.battle.ActiveEnemyResolution
import com.dualdex.battle.ActiveEnemyState
import com.dualdex.battle.DamageConfidence
import com.dualdex.battle.DataConfidence
import com.dualdex.battle.EffectivenessLabel
import com.dualdex.battle.EffectivenessTone
import com.dualdex.battle.FoeSlot
import com.dualdex.battle.FoeTeamTracker
import com.dualdex.battle.MoveEffectiveness
import com.dualdex.battle.MovePresentation
import com.dualdex.battle.StatStages
import com.dualdex.battle.SwitchConfidenceTier
import com.dualdex.battle.SwitchDefenseTone
import com.dualdex.battle.SwitchRecommendation
import com.dualdex.battle.SwitchRecommendationSource
import com.dualdex.calculator.RepeatedStrikeResult
import com.dualdex.calculator.RepeatedStrikeTotal
import com.dualdex.nuzlocke.AreaEncounter
import com.dualdex.nuzlocke.EncounterOutcome
import com.dualdex.nuzlocke.NuzlockeRunState
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.GameDataPackRegistry
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.romhack.RomHackProfile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class BattleGlanceHudModelTest {

    private val profile = RomHackProfile.DEFAULT_FIRERED
    private val pack: GameDataPack =
        GameDataPackRegistry.getForProfile(profile.engine, profile.hasPhysSpecSplit, profile.gameDataPackId)

    private fun mon(
        species: Int = 6, // Charizard
        nickname: String = "",
        level: Int = 50,
        currentHp: Int = 150,
        maxHp: Int = 150,
        speed: Int = 100,
        statusCondition: Long = 0L,
        moves: IntArray = intArrayOf(7, 247, 14, 0), // Fire Punch, Shadow Ball, Swords Dance, none
        pp: IntArray = intArrayOf(15, 15, 30, 0),
        isEgg: Boolean = false,
        isValid: Boolean = true,
        isEmpty: Boolean = false
    ) = ParsedPokemon(
        isValid = isValid,
        isEmpty = isEmpty,
        pid = 123456L,
        tid = 1000,
        sid = 2000,
        nickname = nickname,
        otName = "Red",
        species = species,
        heldItem = 0,
        level = level,
        nature = 0,
        natureName = "Hardy",
        isShiny = false,
        abilitySlot = 0,
        isEgg = isEgg,
        friendship = 255,
        experience = 100000L,
        hpIv = 31, attackIv = 31, defenseIv = 31, speedIv = 31, spAttackIv = 31, spDefenseIv = 31,
        hpEv = 0, attackEv = 0, defenseEv = 0, speedEv = 0, spAttackEv = 0, spDefenseEv = 0,
        moves = moves,
        pp = pp,
        currentHp = currentHp,
        maxHp = maxHp,
        attack = 100,
        defense = 100,
        speed = speed,
        spAttack = 100,
        spDefense = 100,
        statusCondition = statusCondition
    )

    private fun pres(
        moveId: Int,
        name: String,
        typeName: String,
        min: Int,
        max: Int,
        effectiveness: String = EffectivenessLabel.NEUTRAL.displayName,
        category: MoveCategory = MoveCategory.PHYSICAL,
        currentPp: Int? = 10
    ) = MovePresentation(
        moveId = moveId, name = name, typeName = typeName, category = category,
        basePower = 75, accuracy = 100, maxPp = 15, currentPp = currentPp, description = "",
        effectiveness = effectiveness, effectivenessConfidence = DataConfidence.VERIFIED,
        damageConfidence = DamageConfidence.VERIFIED, minDamage = min, maxDamage = max,
        damageRange = emptyList(), koChanceText = ""
    )

    /** Fire Punch hits super effectively for less than the neutral Shadow Ball; slot 3 is empty. */
    private fun presentations(shadowBallPp: Int? = 10): List<MovePresentation?> = listOf(
        pres(7, "Fire Punch", "Fire", 20, 30, EffectivenessLabel.SUPER_EFFECTIVE.displayName),
        pres(247, "Shadow Ball", "Ghost", 58, 69, currentPp = shadowBallPp),
        pres(14, "Swords Dance", "Normal", 0, 0, MoveEffectiveness.UNAVAILABLE, MoveCategory.STATUS),
        null
    )

    private fun snapshot(
        isInBattle: Boolean = false,
        party: List<ParsedPokemon> = listOf(mon()),
        activePlayerIndex: Int = 0,
        enemy: ParsedPokemon? = null,
        playerStages: StatStages? = StatStages(),
        enemyStages: StatStages? = StatStages(),
        movePresentations: List<MovePresentation?> = emptyList(),
        routeName: String? = null,
        areaKey: String? = null,
        nuzlocke: NuzlockeRunState? = null,
        showDamage: Boolean = true,
        showEffectiveness: Boolean = true,
        romTitle: String = "Pokemon FireRed",
        activeBattler: ParsedPokemon? = null,
        pager: GlanceHudPagerState = GlanceHudPagerState.INITIAL,
        switchStatus: SwitchAdviceStatus = SwitchAdviceStatus.UNAVAILABLE,
        switchRecommendations: List<SwitchRecommendation> = emptyList(),
        foeSlots: List<FoeSlot> = emptyList()
    ) = BattleGlanceHudModel.buildSnapshot(
        romTitle = romTitle,
        isInBattle = isInBattle,
        party = party,
        activePlayerIndex = activePlayerIndex,
        enemy = enemy,
        playerStages = playerStages,
        enemyStages = enemyStages,
        profile = profile,
        dataPack = pack,
        movePresentations = movePresentations,
        routeName = routeName,
        areaKey = areaKey,
        nuzlocke = nuzlocke,
        showDamage = showDamage,
        showEffectiveness = showEffectiveness,
        activeBattler = activeBattler,
        pager = pager,
        switchStatus = switchStatus,
        switchRecommendations = switchRecommendations,
        foeSlots = foeSlots
    )

    private val pidgey get() = mon(species = 16, level = 12, currentHp = 62, maxHp = 100)

    // ----------------------------------------------------------------------------------------
    // Overworld
    // ----------------------------------------------------------------------------------------

    @Test
    fun `overworld party fills six slots with lead, fainted, status and empty states`() {
        val nuzlocke = NuzlockeRunState(
            romSha256 = "abc",
            enabled = true,
            encounters = mapOf("3:21" to AreaEncounter("3:21", "Route 3", 16, "Pidgey", 5, EncounterOutcome.CAUGHT, 0L))
        )
        val snap = snapshot(
            party = listOf(
                mon(),
                mon(species = 9, currentHp = 0),
                mon(species = 3, nickname = "Bulby", currentHp = 75, statusCondition = 1L shl 6),
                mon(isEgg = true, currentHp = 0, maxHp = 0)
            ),
            // Out of battle the party lead is slot 0 whatever the stale battler index says.
            activePlayerIndex = 2,
            enemy = pidgey,
            routeName = "Route 3",
            areaKey = "3:21",
            nuzlocke = nuzlocke
        )

        assertFalse(snap.isInBattle)
        assertEquals(6, snap.partySlots.size)
        assertEquals(listOf(0, 1, 2, 3, 4, 5), snap.partySlots.map { it.index })

        val lead = snap.partySlots[0]
        assertEquals("Charizard", lead.label)
        assertTrue(lead.isLead)
        assertFalse(lead.isFainted)
        assertNull(lead.statusTag)
        assertEquals(1f, lead.hpFraction, 0.0001f)

        val fainted = snap.partySlots[1]
        assertEquals("Blastoise", fainted.label)
        assertTrue(fainted.isFainted)
        assertFalse(fainted.isLead)
        assertEquals("FNT", fainted.statusTag)
        assertEquals(0f, fainted.hpFraction, 0.0001f)

        val paralyzed = snap.partySlots[2]
        assertEquals("Bulby", paralyzed.label)
        assertEquals("PAR", paralyzed.statusTag)
        assertFalse(paralyzed.isFainted)
        assertEquals(0.5f, paralyzed.hpFraction, 0.0001f)

        val egg = snap.partySlots[3]
        assertEquals("Egg", egg.label)
        assertFalse(egg.isEmpty)
        assertFalse(egg.isFainted)
        assertTrue(egg.isEgg)
        assertFalse(egg.isLead)
        assertEquals(0f, egg.hpFraction, 0.0001f)
        assertNull(egg.statusTag)

        assertTrue(snap.partySlots[4].isEmpty)
        assertTrue(snap.partySlots[5].isEmpty)
        assertEquals("", snap.partySlots[5].label)

        assertEquals("Route 3", snap.routeLabel)
        assertEquals("Nuzlocke: Caught", snap.nuzlockeStatusLabel)
        // The Egg is neither healthy nor a battler.
        assertEquals(4, snap.partyCount)
        assertEquals(3, snap.battlerCount)
        assertEquals(1, snap.eggCount)
        assertEquals(2, snap.healthyCount)
        assertEquals("Party 2/3 · Route 3", snap.peekLabel)
        assertEquals("Party 2 of 3 able to battle, Route 3, Nuzlocke: Caught", snap.spokenSummary)

        // No opponent, turn order or moves are presented outside a battle.
        assertNull(snap.enemyName)
        assertEquals(GlanceSpeedComparison.UNKNOWN, snap.speedComparison)
        assertTrue(snap.moves.isEmpty())
        assertNull(snap.topMoveSummary)
    }

    @Test
    fun `an egg-only party reports eggs and nothing able to battle`() {
        val egg = mon(isEgg = true, currentHp = 0, maxHp = 0)
        val snap = snapshot(party = listOf(egg, egg), routeName = "Route 3")
        assertEquals(0, snap.battlerCount)
        assertEquals(2, snap.eggCount)
        assertEquals(0, snap.healthyCount)
        assertTrue(snap.partySlots.none { it.isLead })
        assertEquals("Eggs 2 · Route 3", snap.peekLabel)
        assertEquals("No Pokémon able to battle, Route 3", snap.spokenSummary)
    }

    @Test
    fun `an egg in slot 0 passes the overworld lead to the first pokemon`() {
        val snap = snapshot(party = listOf(mon(isEgg = true, currentHp = 0, maxHp = 0), mon(species = 9)))
        assertFalse(snap.partySlots[0].isLead)
        assertTrue(snap.partySlots[0].isEgg)
        assertTrue(snap.partySlots[1].isLead)
        assertEquals("Party 1/1", snap.peekLabel)

        // A stale battler index pointing at an Egg never presents it as the active battler.
        val battle = snapshot(
            isInBattle = true,
            party = listOf(mon(isEgg = true, currentHp = 0, maxHp = 0), mon(species = 9)),
            activePlayerIndex = 0,
            enemy = pidgey
        )
        assertTrue(battle.partySlots.none { it.isLead })
        assertNull(battle.playerName)
        assertTrue(battle.moves.isEmpty())
    }

    @Test
    fun `invalid and empty party entries are empty slots`() {
        val snap = snapshot(party = listOf(mon(isValid = false), mon(isEmpty = true), mon(species = 9)))
        assertTrue(snap.partySlots[0].isEmpty)
        assertTrue(snap.partySlots[1].isEmpty)
        assertEquals("Blastoise", snap.partySlots[2].label)
        assertEquals(1, snap.partyCount)
    }

    @Test
    fun `route and nuzlocke labels follow the party screen wording`() {
        val enabled = NuzlockeRunState(romSha256 = "abc", enabled = true)

        val unnamedArea = snapshot(routeName = " ", areaKey = "3:21", nuzlocke = enabled)
        assertEquals("Area 3:21", unnamedArea.routeLabel)
        assertEquals("Nuzlocke: Open", unnamedArea.nuzlockeStatusLabel)

        val noLocation = snapshot(nuzlocke = enabled)
        assertNull(noLocation.routeLabel)
        assertEquals("Nuzlocke: —", noLocation.nuzlockeStatusLabel)
        assertEquals("Party 1/1", noLocation.peekLabel)

        assertNull(snapshot(areaKey = "3:21", nuzlocke = enabled.copy(enabled = false)).nuzlockeStatusLabel)
        assertNull(snapshot(areaKey = "3:21").nuzlockeStatusLabel)
    }

    // ----------------------------------------------------------------------------------------
    // In battle
    // ----------------------------------------------------------------------------------------

    @Test
    fun `battle snapshot presents the active battler and the resolved foe`() {
        val snap = snapshot(
            isInBattle = true,
            party = listOf(mon(), mon(species = 9, level = 42, currentHp = 75)),
            activePlayerIndex = 1,
            enemy = pidgey
        )

        assertTrue(snap.isInBattle)
        assertEquals("Blastoise", snap.playerName)
        assertEquals(42, snap.playerLevel)
        assertEquals(50, snap.playerHpPct)
        assertEquals(listOf("Water"), snap.playerTypes)
        assertEquals("Pidgey", snap.enemyName)
        assertEquals(12, snap.enemyLevel)
        assertEquals(62, snap.enemyHpPct)
        assertEquals(listOf("Normal", "Flying"), snap.enemyTypes)
        assertEquals(listOf(false, true), snap.partySlots.take(2).map { it.isLead })
        assertEquals("Battle · Foe 62%", snap.peekLabel)
    }

    @Test
    fun `hp percent is clamped and never zero while hp remains`() {
        assertEquals(0, BattleGlanceHudModel.hpPercent(0, 300))
        assertEquals(1, BattleGlanceHudModel.hpPercent(1, 300))
        assertEquals(100, BattleGlanceHudModel.hpPercent(200, 150))
        assertEquals(0, BattleGlanceHudModel.hpPercent(10, 0))
        assertEquals(0, BattleGlanceHudModel.hpPercent(-5, 100))
    }

    @Test
    fun `speed comparison applies stat stages and paralysis`() {
        fun speed(
            playerStages: StatStages? = StatStages(),
            enemyStages: StatStages? = StatStages(),
            playerStatus: Long = 0L,
            enemy: ParsedPokemon? = pidgey
        ) = snapshot(
            isInBattle = true,
            party = listOf(mon(statusCondition = playerStatus)),
            enemy = enemy,
            playerStages = playerStages,
            enemyStages = enemyStages
        ).speedComparison

        // Both fixtures have 100 Speed.
        assertEquals(GlanceSpeedComparison.TIE, speed())
        assertEquals(GlanceSpeedComparison.FASTER, speed(playerStages = StatStages(spe = 1)))
        assertEquals(GlanceSpeedComparison.SLOWER, speed(playerStages = StatStages(spe = -1)))
        assertEquals(GlanceSpeedComparison.SLOWER, speed(enemyStages = StatStages(spe = 2)))
        assertEquals(GlanceSpeedComparison.FASTER, speed(enemyStages = StatStages(spe = -6)))
        assertEquals(GlanceSpeedComparison.SLOWER, speed(playerStatus = 1L shl 6))

        // Unread stages or an unresolved foe are unknown, never a guessed tie.
        assertEquals(GlanceSpeedComparison.UNKNOWN, speed(enemyStages = null))
        assertEquals(GlanceSpeedComparison.UNKNOWN, speed(playerStages = null))
        assertEquals(GlanceSpeedComparison.UNKNOWN, speed(enemy = null))
    }

    @Test
    fun `speed badge is hidden when the order is unknown`() {
        assertEquals("⚡ FAST", BattleGlanceHudModel.speedBadge(GlanceSpeedComparison.FASTER))
        assertEquals("SLOW", BattleGlanceHudModel.speedBadge(GlanceSpeedComparison.SLOWER))
        assertEquals("TIE", BattleGlanceHudModel.speedBadge(GlanceSpeedComparison.TIE))
        assertNull(BattleGlanceHudModel.speedBadge(GlanceSpeedComparison.UNKNOWN))
    }

    @Test
    fun `move chips show damage and effectiveness and mark the strongest hit`() {
        val snap = snapshot(isInBattle = true, enemy = pidgey, movePresentations = presentations())

        assertEquals(listOf("Fire Punch", "Shadow Ball", "Swords Dance"), snap.moves.map { it.moveName })
        assertEquals(listOf("Fire", "Ghost", "Normal"), snap.moves.map { it.typeName })
        assertEquals(listOf("20–30%", "58–69%", "Status"), snap.moves.map { it.damageSummary })
        assertEquals(listOf("Super effective ×2", "Neutral", null), snap.moves.map { it.effectivenessLabel })
        assertEquals(
            listOf(EffectivenessTone.STRONG, EffectivenessTone.NEUTRAL, EffectivenessTone.UNKNOWN),
            snap.moves.map { it.effectivenessTone }
        )
        assertEquals(listOf(false, true, false), snap.moves.map { it.isBest })
        assertEquals("Shadow Ball · 58–69% · Neutral", snap.topMoveSummary)
    }

    @Test
    fun `a move without pp is never the strongest hit`() {
        val snap = snapshot(isInBattle = true, enemy = pidgey, movePresentations = presentations(shadowBallPp = 0))
        assertEquals(listOf(true, false, false), snap.moves.map { it.isBest })
        assertEquals("Fire Punch · 20–30% · Super effective ×2", snap.topMoveSummary)
    }

    @Test
    fun `hidden damage and effectiveness settings are respected independently`() {
        val noDamage = snapshot(
            isInBattle = true, enemy = pidgey, movePresentations = presentations(), showDamage = false
        )
        assertTrue(noDamage.moves.all { it.damageSummary == null })
        assertEquals("Super effective ×2", noDamage.moves[0].effectivenessLabel)
        // Without damage the ranking may only use what is still shown.
        assertEquals(listOf(true, false, false), noDamage.moves.map { it.isBest })
        assertEquals("Fire Punch · Super effective ×2", noDamage.topMoveSummary)

        val noEffectiveness = snapshot(
            isInBattle = true, enemy = pidgey, movePresentations = presentations(), showEffectiveness = false
        )
        assertTrue(noEffectiveness.moves.all { it.effectivenessLabel == null })
        assertTrue(noEffectiveness.moves.all { it.effectivenessTone == EffectivenessTone.UNKNOWN })
        assertEquals("Shadow Ball · 58–69%", noEffectiveness.topMoveSummary)

        val neither = snapshot(
            isInBattle = true, enemy = pidgey, movePresentations = presentations(),
            showDamage = false, showEffectiveness = false
        )
        assertEquals(3, neither.moves.size)
        assertTrue(neither.moves.none { it.isBest })
        assertNull(neither.topMoveSummary)
    }

    @Test
    fun `a times four hit is preferred over a times two hit when damage is hidden`() {
        val moves = listOf(
            pres(7, "Fire Punch", "Fire", 20, 30, EffectivenessLabel.SUPER_EFFECTIVE.displayName),
            pres(247, "Shadow Ball", "Ghost", 58, 69, EffectivenessLabel.EXTREMELY_EFFECTIVE.displayName),
            pres(14, "Swords Dance", "Normal", 0, 0, MoveEffectiveness.UNAVAILABLE, MoveCategory.STATUS),
            null
        )
        val snap = snapshot(isInBattle = true, enemy = pidgey, movePresentations = moves, showDamage = false)
        assertEquals(listOf(false, true, false), snap.moves.map { it.isBest })
    }

    @Test
    fun `pending calculations show move names only`() {
        val snap = snapshot(isInBattle = true, enemy = pidgey)
        assertEquals(listOf("Fire Punch", "Shadow Ball", "Swords Dance"), snap.moves.map { it.moveName })
        assertTrue(snap.moves.all { it.damageSummary == null && it.effectivenessLabel == null && !it.isBest })
        assertNull(snap.topMoveSummary)
    }

    @Test
    fun `unresolved foe keeps the player side and hides the opponent`() {
        val snap = snapshot(isInBattle = true, enemy = null, movePresentations = presentations())
        val playerName = snap.playerName
        assertEquals("Charizard", playerName)
        assertNull(snap.enemyName)
        assertEquals(0, snap.enemyHpPct)
        assertTrue(snap.enemyTypes.isEmpty())
        assertEquals("Battle", snap.peekLabel)
        // Without the defender's max HP the tile helper reports raw HP, as on the Battle tab.
        assertEquals("58–69 HP", snap.moves[1].damageSummary)
    }

    @Test
    fun `active enemy is named only for a resolved slot`() {
        val enemies = listOf<ParsedPokemon?>(mon(species = 16), mon(species = 9))
        val slotOne = ActiveEnemyResolution(state = ActiveEnemyState.SLOT, partySlot = 1)

        assertSame(enemies[1], BattleGlanceHudModel.resolveActiveEnemy(true, enemies, 1, slotOne))
        assertNull(BattleGlanceHudModel.resolveActiveEnemy(false, enemies, 1, slotOne))
        assertNull(BattleGlanceHudModel.resolveActiveEnemy(true, enemies, 0, ActiveEnemyResolution()))
        assertNull(BattleGlanceHudModel.resolveActiveEnemy(true, enemies, 5, slotOne))
        assertSame(
            enemies[0],
            BattleGlanceHudModel.resolveActiveEnemy(true, enemies, 0, ActiveEnemyResolution(), doublesTargetChosen = true)
        )
    }

    @Test
    fun `invalid empty and egg enemy slots are never named`() {
        val enemies = listOf<ParsedPokemon?>(mon(isValid = false), mon(isEmpty = true), mon(isEgg = true), null)
        enemies.indices.forEach { slot ->
            val resolution = ActiveEnemyResolution(state = ActiveEnemyState.SLOT, partySlot = slot)
            assertNull(BattleGlanceHudModel.resolveActiveEnemy(true, enemies, slot, resolution))
        }
    }

    // ----------------------------------------------------------------------------------------
    // Move breakdown
    // ----------------------------------------------------------------------------------------

    private fun breakdownOf(
        pres: MovePresentation?,
        enemy: ParsedPokemon? = pidgey,
        showDamage: Boolean = true
    ) = requireNotNull(
        snapshot(
            isInBattle = true, enemy = enemy, movePresentations = listOf(pres), showDamage = showDamage,
            pager = GlanceHudPagerState(expandedMoveSlot = 0)
        ).expandedMove
    )

    @Test
    fun `an opened move shows hp range, percent, ko chance and effectiveness`() {
        val move = breakdownOf(presentations()[0]!!.copy(koChanceText = "guaranteed 4HKO"), enemy = mon(species = 16, maxHp = 200))
        assertEquals("Fire Punch", move.moveName)
        assertEquals("20–30 HP", move.hpRange)
        assertEquals("10–15%", move.percentRange)
        assertEquals("guaranteed 4HKO", move.koChance)
        assertEquals("Super effective ×2", move.effectivenessLabel)
        assertEquals("20–30 HP · 10–15% · guaranteed 4HKO", move.damageLine)
        assertNull(move.note)
    }

    @Test
    fun `an estimated range is marked as an estimate`() {
        val move = breakdownOf(presentations()[0]!!.copy(damageConfidence = DamageConfidence.ESTIMATE))
        assertEquals("~20–30 HP", move.hpRange)
        assertEquals("~20–30%", move.percentRange)
        assertEquals("Estimate", move.note)
    }

    @Test
    fun `a refused calculation shows its reason and no numbers at all`() {
        val move = breakdownOf(
            presentations()[0]!!.copy(
                // Leftover figures must not leak out of a refusal.
                damageConfidence = DamageConfidence.UNAVAILABLE, koChanceText = "guaranteed OHKO",
                damageUnavailableReason = "Ability not modelled"
            )
        )
        assertNull(move.hpRange)
        assertNull(move.percentRange)
        assertNull(move.koChance)
        assertNull(move.damageLine)
        assertEquals("Damage unavailable · Ability not modelled", move.note)
    }

    private val multiHit = RepeatedStrikeResult(
        nominalCounts = listOf(2), firstStrikeRolls = listOf(20, 24),
        totals = listOf(RepeatedStrikeTotal(nominalCount = 2, minHpLoss = 40, maxHpLoss = 48, minExecutedHits = 2, maxExecutedHits = 2)), assumptions = emptyList()
    )

    @Test
    fun `a refused multi-hit move shows its reason and never a leftover number`() {
        val refused = presentations()[0]!!.copy(
            repeatedStrike = multiHit, damageConfidence = DamageConfidence.UNAVAILABLE,
            damageUnavailableReason = "Ability not modelled"
        )
        val move = breakdownOf(refused)
        assertNull(move.damageLine)
        assertEquals("Damage unavailable · Ability not modelled", move.note)

        // Nor on the chip or the strip, whether or not the refusal kept strike data.
        for (pres in listOf(refused, refused.copy(repeatedStrike = null))) {
            val snap = snapshot(isInBattle = true, enemy = pidgey, movePresentations = listOf(pres, null, null, null))
            assertFalse(snap.moves[0].damageSummary.orEmpty().any(Char::isDigit))
            assertFalse(listOf("20", "24", "30", "40", "48").any { it in snap.topMoveSummary.orEmpty() })
        }
    }

    @Test
    fun `a refused hit is never singled out by its leftover damage`() {
        val moves = listOf(
            presentations()[0]!!, presentations()[1]!!.copy(damageConfidence = DamageConfidence.UNAVAILABLE), null, null
        )
        val snap = snapshot(isInBattle = true, enemy = pidgey, movePresentations = moves)
        assertEquals("Fire Punch", snap.moves.single { it.isBest }.moveName)
    }

    @Test
    fun `a multi-hit estimate says so before the lines the hud clips`() {
        val exact = breakdownOf(presentations()[0]!!.copy(repeatedStrike = multiHit))
        assertEquals(multiHit.presentation, exact.note)
        val estimate = breakdownOf(
            presentations()[0]!!.copy(repeatedStrike = multiHit, damageConfidence = DamageConfidence.ESTIMATE)
        ).note.orEmpty().lines()
        assertEquals("Estimate · First strike: 20–24 HP", estimate.first())
        assertTrue(estimate.size > 2)
    }

    @Test
    fun `status, pending, hidden and unknown-hp moves never invent a number`() {
        assertEquals("Status move · no direct damage", breakdownOf(presentations()[2]).note)
        assertNull(breakdownOf(presentations()[2]).damageLine)

        assertEquals("Calculating…", breakdownOf(null).note)
        assertNull(breakdownOf(null).damageLine)

        val hidden = breakdownOf(presentations()[0], showDamage = false)
        assertNull(hidden.damageLine)
        assertEquals("Damage is hidden in Settings", hidden.note)

        val noFoeHp = breakdownOf(presentations()[0], enemy = null)
        assertEquals("20–30 HP", noFoeHp.hpRange)
        assertNull(noFoeHp.percentRange)
    }

    @Test
    fun `chips keep their source slot so a gap in the move list opens the right move`() {
        val party = listOf(mon(moves = intArrayOf(7, 0, 14, 0)))
        val moves = listOf(presentations()[0], null, presentations()[2], null)
        val snap = snapshot(
            isInBattle = true, party = party, enemy = pidgey, movePresentations = moves,
            pager = GlanceHudPagerState(expandedMoveSlot = 2)
        )
        assertEquals(listOf(0, 2), snap.moves.map { it.slot })
        assertEquals("Swords Dance", snap.expandedMove?.moveName)
        // A slot that no longer holds a move opens nothing.
        assertNull(snapshot(isInBattle = true, party = party, enemy = pidgey, movePresentations = moves,
            pager = GlanceHudPagerState(expandedMoveSlot = 1)).expandedMove)
    }

    @Test
    fun `breakdown uses the live battler's moves and hp when its party record differs`() {
        val snap = snapshot(
            isInBattle = true,
            party = listOf(mon()),
            activeBattler = mon(currentHp = 75, moves = intArrayOf(0, 0, 14, 0)),
            enemy = pidgey,
            movePresentations = listOf(null, null, presentations()[2]),
            pager = GlanceHudPagerState(expandedMoveSlot = 2)
        )
        assertEquals(50, snap.playerHpPct)
        assertEquals(listOf(2), snap.moves.map { it.slot })
        assertEquals("Swords Dance", snap.expandedMove?.moveName)
    }

    // ----------------------------------------------------------------------------------------
    // Pager
    // ----------------------------------------------------------------------------------------

    @Test
    fun `swipes stop at the ends while the button wraps`() {
        val start = GlanceHudPagerState.INITIAL
        assertSame(start, start.swiped(100f, 0f, 48f))
        val second = start.swiped(-100f, 10f, 48f)
        assertEquals(GlanceHudPane.SWITCH_ADVISOR, second.pane)
        val third = second.swiped(-100f, 0f, 48f)
        assertEquals(GlanceHudPane.FOE_TEAM, third.pane)
        assertSame(third, third.swiped(-100f, 0f, 48f))
        assertEquals(GlanceHudPane.MOVES, third.cycled().pane)
        // Too short, or mostly vertical.
        assertSame(start, start.swiped(-40f, 0f, 48f))
        assertSame(start, start.swiped(-60f, 90f, 48f))
    }

    @Test
    fun `tapping a move toggles it and paging closes it`() {
        val open = GlanceHudPagerState.INITIAL.toggleMove(1)
        assertEquals(1, open.expandedMoveSlot)
        assertEquals(2, open.toggleMove(2).expandedMoveSlot)
        assertNull(open.toggleMove(1).expandedMoveSlot)
        assertNull(open.cycled().expandedMoveSlot)
    }

    @Test
    fun `the strip steps through every move from the strongest and then closes`() {
        val moves = snapshot(isInBattle = true, enemy = pidgey, movePresentations = presentations()).moves
        val visited = generateSequence(GlanceHudPagerState.INITIAL.cycleMove(moves)) { it.cycleMove(moves) }
            .map { it.expandedMoveSlot }.take(4).toList()
        assertEquals(listOf(1, 0, 2, null), visited)
        assertNull(GlanceHudPagerState.INITIAL.cycleMove(emptyList()).expandedMoveSlot)
    }

    @Test
    fun `a new active pokemon closes the breakdown and leaving battle resets the page`() {
        val open = GlanceHudPagerState.INITIAL.forBattle(true, 0).toggleMove(1)
        assertSame(open, open.forBattle(true, 0))
        assertNull(open.forBattle(true, 2).expandedMoveSlot)
        val foePage = open.cycled().cycled()
        assertEquals(GlanceHudPane.FOE_TEAM, foePage.forBattle(true, 2).pane)
        assertEquals(GlanceHudPagerState.INITIAL, foePage.forBattle(false, 2))
        assertSame(GlanceHudPagerState.INITIAL, GlanceHudPagerState.INITIAL.forBattle(false, 0))
    }

    // ----------------------------------------------------------------------------------------
    // Switch advisor page
    // ----------------------------------------------------------------------------------------

    private val switchPage = GlanceHudPagerState(pane = GlanceHudPane.SWITCH_ADVISOR)

    private fun rec(slot: Int, tone: SwitchDefenseTone = SwitchDefenseTone.STRONG, unknown: Boolean = false) =
        SwitchRecommendation(
            slot = slot, speciesName = "Mon$slot", displayName = "Mon$slot",
            bestMoveId = 57, bestMoveName = "Surf", bestMoveType = null,
            offenseMinPercent = 60.0, offenseMaxPercent = 71.0, offenseEffectiveness = 2.0,
            offenseTier = SwitchConfidenceTier.ESTIMATED, worstThreatMoveName = null,
            threatMinPercent = null, threatMaxPercent = null, worstDefensiveMultiplier = null,
            defenseTier = SwitchConfidenceTier.ESTIMATED, defenseTone = tone,
            source = SwitchRecommendationSource.CALCULATOR, confidenceTier = SwitchConfidenceTier.ESTIMATED,
            reasonTag = "2HKO", offenseSummary = "Surf · ~60–71%",
            defenseBadge = if (unknown) "Threat unknown" else "Takes ~12–18%",
            score = 10.0 - slot, hasUnmodelledEnemyThreats = unknown
        )

    private fun switchSnapshot(status: SwitchAdviceStatus, recs: List<SwitchRecommendation> = emptyList()) = snapshot(
        isInBattle = true, enemy = pidgey, pager = switchPage, switchStatus = status, switchRecommendations = recs
    )

    @Test
    fun `switch page lists the top three without a known knockout risk`() {
        val snap = switchSnapshot(
            SwitchAdviceStatus.READY,
            listOf(rec(1, SwitchDefenseTone.DANGER), rec(2), rec(3, SwitchDefenseTone.NEUTRAL, unknown = true), rec(4), rec(5))
        )
        assertEquals(GlanceHudPane.SWITCH_ADVISOR, snap.pane)
        assertEquals(listOf(2, 3, 4), snap.switchRows.map { it.slot })
        assertEquals("Surf · ~60–71%", snap.switchRows[0].offense)
        assertEquals("Est.", snap.switchRows[0].confidence)
        // An unmodelled foe move is stated, not presented as safe.
        assertEquals("Threat unknown", snap.switchRows[1].defense)
        assertNull(snap.switchNote)
    }

    @Test
    fun `an empty switch page says why`() {
        assertEquals("Calculating switch-ins…", switchSnapshot(SwitchAdviceStatus.PENDING, listOf(rec(1))).switchNote)
        assertTrue(switchSnapshot(SwitchAdviceStatus.PENDING, listOf(rec(1))).switchRows.isEmpty())
        assertEquals("Needs a single known foe and a healthy bench", switchSnapshot(SwitchAdviceStatus.UNAVAILABLE).switchNote)
        assertEquals("No switch estimate for this matchup", switchSnapshot(SwitchAdviceStatus.READY).switchNote)
        assertEquals(
            "No safe switch-in found",
            switchSnapshot(SwitchAdviceStatus.READY, listOf(rec(1, SwitchDefenseTone.DANGER))).switchNote
        )
        assertNull(snapshot(isInBattle = true, enemy = pidgey).switchNote)
    }

    // ----------------------------------------------------------------------------------------
    // Foe team page
    // ----------------------------------------------------------------------------------------

    @Test
    fun `foe team names only revealed foes and counts the fainted`() {
        val enemies = listOf<ParsedPokemon?>(mon(species = 16, currentHp = 0), mon(species = 9), mon(species = 3), null)
        val slots = FoeTeamTracker().build(enemies, activeSlot = 1, nextSlot = null, battleSession = 1L)
        val snap = snapshot(isInBattle = true, enemy = enemies[1], foeSlots = slots)

        assertEquals(listOf("Pidgey", "Blastoise", null), snap.foeTeam.map { it.name })
        assertEquals(listOf(false, true, false), snap.foeTeam.map { it.isActive })
        assertEquals(2, snap.foeRevealedCount)
        assertEquals(1, snap.foeFaintedCount)
        assertEquals("Seen 2/3 · Fainted 1", snap.foeTeamSummary)

        assertEquals("No trainer team to show", snapshot(isInBattle = true, enemy = pidgey).foeTeamSummary)
        assertTrue(snapshot(foeSlots = slots).foeTeam.isEmpty())
    }

    // ----------------------------------------------------------------------------------------
    // 10 Hz polling
    // ----------------------------------------------------------------------------------------

    @Test
    fun `an unchanged poll builds an equal snapshot on every page and any visible change breaks it`() {
        val slots = listOf(FoeSlot(0, 16, active = true, next = false, fainted = false), FoeSlot(1, null, false, false, false))
        fun poll(pager: GlanceHudPagerState, foeHp: Int = 62, recs: List<SwitchRecommendation> = listOf(rec(2))) = snapshot(
            isInBattle = true, enemy = mon(species = 16, currentHp = foeHp, maxHp = 100),
            movePresentations = presentations(), pager = pager,
            switchStatus = SwitchAdviceStatus.READY, switchRecommendations = recs, foeSlots = slots
        )
        val pages = GlanceHudPane.entries.map { GlanceHudPagerState(it) } + GlanceHudPagerState(expandedMoveSlot = 0)
        pages.forEach { assertEquals(poll(it), poll(it)) }
        assertEquals(pages.size, pages.map { poll(it) }.toSet().size)
        assertFalse(poll(switchPage) == poll(switchPage, foeHp = 61))
        assertFalse(poll(switchPage) == poll(switchPage, recs = listOf(rec(3))))
        // Advice that is not on screen must not cause a re-bind.
        assertEquals(poll(pages[0]), poll(pages[0], recs = listOf(rec(3))))
    }

    // ----------------------------------------------------------------------------------------
    // Empty / no ROM
    // ----------------------------------------------------------------------------------------

    @Test
    fun `no rom and no party fall back to the empty snapshot`() {
        val snap = snapshot(party = emptyList(), romTitle = "")
        assertEquals(BattleGlanceHudModel.EMPTY, snap)
        assertEquals(6, snap.partySlots.size)
        assertTrue(snap.partySlots.all { it.isEmpty && !it.isLead })
        assertNull(snap.playerName)
        assertEquals("No game", snap.peekLabel)
        assertEquals("No game loaded", snap.spokenSummary)

        assertEquals("Companion", snapshot(party = emptyList()).peekLabel)
    }

    @Test
    fun `battle flag without readable battlers degrades without guessing`() {
        val snap = snapshot(isInBattle = true, party = emptyList(), activePlayerIndex = -1, enemy = null)
        assertTrue(snap.isInBattle)
        assertNull(snap.playerName)
        assertNull(snap.enemyName)
        assertEquals(GlanceSpeedComparison.UNKNOWN, snap.speedComparison)
        assertTrue(snap.moves.isEmpty())
        assertEquals("Battle", snap.peekLabel)
        assertEquals("In battle", snap.spokenSummary)

        // An out-of-range battler index never marks slot 0 as the active lead.
        val unresolved = snapshot(isInBattle = true, activePlayerIndex = 4, enemy = pidgey)
        assertNull(unresolved.playerName)
        assertTrue(unresolved.partySlots.none { it.isLead })
    }

    // ----------------------------------------------------------------------------------------
    // SingleScreenBattlePeekPolicy
    // ----------------------------------------------------------------------------------------

    @Test
    fun `entering battle with the sheet closed pulses without requesting a reopen`() {
        val policy = SingleScreenBattlePeekPolicy()
        assertFalse(policy.shouldShowBattlePulse)

        policy.onBattleStateChanged(nowInBattle = true, isSheetOpen = false)

        assertTrue(policy.inBattle)
        assertEquals(1, policy.battleGeneration)
        assertTrue(policy.pulseActive)
        assertTrue(policy.shouldShowBattlePulse)
        assertFalse(policy.isAutoReopenSuppressedForCurrentBattle)
        assertNull(policy.dismissedInBattleGeneration)
    }

    @Test
    fun `entering battle with the sheet already open does not pulse`() {
        val policy = SingleScreenBattlePeekPolicy()
        policy.onBattleStateChanged(nowInBattle = true, isSheetOpen = true)
        assertTrue(policy.inBattle)
        assertFalse(policy.shouldShowBattlePulse)
    }

    @Test
    fun `opening the sheet clears the pulse`() {
        val policy = SingleScreenBattlePeekPolicy()
        policy.onBattleStateChanged(nowInBattle = true, isSheetOpen = false)
        policy.onSheetOpened()
        assertFalse(policy.pulseActive)
        assertFalse(policy.shouldShowBattlePulse)
        assertFalse(policy.isAutoReopenSuppressedForCurrentBattle)
    }

    @Test
    fun `manual dismiss mid-battle suppresses pulse and reopen for that battle only`() {
        val policy = SingleScreenBattlePeekPolicy()
        policy.onBattleStateChanged(nowInBattle = true, isSheetOpen = false)
        policy.onSheetOpened()
        policy.onSheetDismissedByUser()

        val dismissedGeneration = policy.dismissedInBattleGeneration
        assertEquals(1, dismissedGeneration)
        assertTrue(policy.isAutoReopenSuppressedForCurrentBattle)
        assertFalse(policy.shouldShowBattlePulse)

        // The same battle re-emitting (resize, fold, re-attach) must not undo the dismissal.
        policy.onBattleStateChanged(nowInBattle = true, isSheetOpen = false)
        assertEquals(1, policy.battleGeneration)
        assertTrue(policy.isAutoReopenSuppressedForCurrentBattle)
        assertFalse(policy.shouldShowBattlePulse)

        // The next distinct battle starts clean.
        policy.onBattleStateChanged(nowInBattle = false, isSheetOpen = false)
        assertFalse(policy.isAutoReopenSuppressedForCurrentBattle)
        assertNull(policy.dismissedInBattleGeneration)
        policy.onBattleStateChanged(nowInBattle = true, isSheetOpen = false)
        assertEquals(2, policy.battleGeneration)
        assertFalse(policy.isAutoReopenSuppressedForCurrentBattle)
        assertTrue(policy.shouldShowBattlePulse)
    }

    @Test
    fun `layout re-emission never replays the battle start`() {
        val policy = SingleScreenBattlePeekPolicy()
        policy.onBattleStateChanged(nowInBattle = true, isSheetOpen = false)
        policy.onSheetOpened()

        repeat(3) { policy.onBattleStateChanged(nowInBattle = true, isSheetOpen = false) }

        assertEquals(1, policy.battleGeneration)
        assertFalse(policy.pulseActive)

        // Repeated overworld emissions are equally inert.
        val idle = SingleScreenBattlePeekPolicy()
        repeat(3) { idle.onBattleStateChanged(nowInBattle = false, isSheetOpen = false) }
        assertEquals(0, idle.battleGeneration)
        assertFalse(idle.shouldShowBattlePulse)
    }

    @Test
    fun `exiting battle clears the pulse`() {
        val policy = SingleScreenBattlePeekPolicy()
        policy.onBattleStateChanged(nowInBattle = true, isSheetOpen = false)
        policy.onBattleStateChanged(nowInBattle = false, isSheetOpen = false)

        assertFalse(policy.inBattle)
        assertFalse(policy.pulseActive)
        assertFalse(policy.shouldShowBattlePulse)
        assertEquals(1, policy.battleGeneration)
    }

    @Test
    fun `dismissing the sheet outside a battle records nothing`() {
        val policy = SingleScreenBattlePeekPolicy()
        policy.onSheetDismissedByUser()
        assertNull(policy.dismissedInBattleGeneration)

        policy.onBattleStateChanged(nowInBattle = true, isSheetOpen = false)
        assertTrue(policy.shouldShowBattlePulse)
        assertFalse(policy.isAutoReopenSuppressedForCurrentBattle)
    }
}
