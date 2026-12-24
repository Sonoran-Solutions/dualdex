package com.dualdex.champions

import com.dualdex.calculator.StatBlock
import com.dualdex.champions.ui.*
import com.dualdex.companion.modern.CleanRoomPkBinaryParser
import com.dualdex.companion.modern.PkFormat
import com.dualdex.pokemon.PokemonType
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ChampionsCompanionStateTest {
    // ---- A stand-in for champions_calc_bundle.js that answers in its response format ------------

    private class Mon(val types: List<String>, val ability: String, val stats: List<Int>, val item: String? = null)

    private val mons = mapOf(
        "Garchomp" to Mon(listOf("Dragon", "Ground"), "Rough Skin", listOf(108, 130, 95, 80, 85, 102)),
        "Garchomp-Mega" to Mon(listOf("Dragon", "Ground"), "Sand Force", listOf(108, 170, 115, 120, 95, 92), "Garchompite"),
        "Garchomp-Mega-Z" to Mon(listOf("Dragon"), "Levitate", listOf(108, 130, 85, 141, 85, 151), "Garchompite Z"),
        "Incineroar" to Mon(listOf("Fire", "Dark"), "Intimidate", listOf(95, 115, 90, 80, 90, 60)),
        "Flutter Mane" to Mon(listOf("Ghost", "Fairy"), "Protosynthesis", listOf(55, 55, 55, 135, 135, 135)),
        "Venusaur" to Mon(listOf("Grass", "Poison"), "Chlorophyll", listOf(80, 82, 83, 100, 100, 80)),
        "Lopunny" to Mon(listOf("Normal"), "Cute Charm", listOf(65, 76, 84, 54, 96, 105)),
        "Vaporeon" to Mon(listOf("Water"), "Hydration", listOf(130, 65, 60, 110, 95, 65)),
        "Weavile" to Mon(listOf("Dark", "Ice"), "Pressure", listOf(70, 120, 65, 45, 85, 125)),
        "Kangaskhan" to Mon(listOf("Normal"), "Scrappy", listOf(105, 95, 80, 40, 80, 90)),
        "Kangaskhan-Mega" to Mon(listOf("Normal"), "Parental Bond", listOf(105, 125, 100, 60, 100, 100), "Kangaskhanite"),
        "Raichu" to Mon(listOf("Electric"), "Lightning Rod", listOf(60, 90, 55, 90, 80, 110)),
        "Luxray" to Mon(listOf("Electric"), "Rivalry", listOf(80, 120, 79, 95, 79, 70)),
        "Haxorus" to Mon(listOf("Dragon"), "Rivalry", listOf(76, 147, 90, 60, 70, 97)),
        "Pyroar" to Mon(listOf("Fire", "Normal"), "Rivalry", listOf(86, 68, 72, 109, 66, 106)),
        "Snorlax" to Mon(listOf("Normal"), "Immunity", listOf(160, 110, 65, 65, 110, 30))
    )
    private val moves = mapOf(
        "Earthquake" to listOf("Ground", "Physical", 100, true), "Moonblast" to listOf("Fairy", "Special", 95, false),
        "Low Kick" to listOf("Fighting", "Physical", 0, false), "Tailwind" to listOf("Flying", "Status", 0, false), "Splash" to listOf("Normal", "Status", 0, false),
        "Triple Axel" to listOf("Ice", "Physical", 20, false), "Triple Kick" to listOf("Fighting", "Physical", 10, false),
        "Population Bomb" to listOf("Normal", "Physical", 20, false), "Double Hit" to listOf("Normal", "Physical", 35, false),
        "Body Slam" to listOf("Normal", "Physical", 85, false), "Freeze-Dry" to listOf("Ice", "Special", 70, false),
        "Dragon Darts" to listOf("Dragon", "Physical", 50, false)
    )
    /** Highest roll per strike, taken from the shipped bundle. */
    private val strikes = mapOf(
        "Triple Axel" to listOf(12, 24, 36), "Triple Kick" to listOf(16, 30, 45), "Population Bomb" to List(10) { 25 }, "Double Hit" to listOf(43, 43)
    )
    private var calls = 0

    private val engine: (String) -> String? = { request ->
        calls++
        val json = JSONObject(request)
        val attacker = json.getJSONObject("attacker")
        val name = attacker.optString("megaForm").ifEmpty { attacker.getString("species") }
        val mon = mons[name]
        val move = moves[json.getJSONObject("move").getString("name")]
        when {
            mon == null -> error("Unknown attacker.species: \"$name\"")
            attacker.optString("item") == "Lief Orb" -> error("Unknown attacker.item: \"Lief Orb\"")
            move == null -> error("Unknown move.name")
            attacker.optString("ability").ifEmpty { mon.ability } == "Rivalry" && !(attacker.has("gender") && json.getJSONObject("defender").has("gender")) ->
                error("Rivalry needs attacker.gender and defender.gender")
            else -> JSONObject().put("success", true).put("moveName", json.getJSONObject("move").getString("name")).put("moveType", move[0])
                .put("moveCategory", move[1]).put("movePower", move[2]).put("isSpread", move[3])
                .put("damageByHit", JSONArray((strikes[json.getJSONObject("move").getString("name")] ?: if (mon.ability == "Parental Bond") listOf(103, 25) else listOf(103)).map { JSONArray(listOf(it)) }))
                .put("attacker", JSONObject().put("species", name).put("types", JSONArray(mon.types)).put("ability", attacker.optString("ability").ifEmpty { mon.ability })
                    .put("item", mon.item ?: attacker.opt("item") ?: JSONObject.NULL)
                    .put("baseStats", BattleStat.values().foldIndexed(JSONObject()) { i, stats, stat -> stats.put(stat.key, mon.stats[i]) }))
                .toString()
        }
    }

    private fun error(message: String) = JSONObject().put("success", false).put("error", message).toString()
    private val dex = ChampionsDex { engine(it) }

    private fun imported(paste: String) = (ChampionsTeamTransfer.import(paste) as TeamImportResult.Imported).team
    private fun board(mine: String, theirs: String? = null) = ChampionsBoard.resolve(
        ChampionsCompanionState(mine = imported(mine), theirs = theirs?.let(::imported) ?: ChampionsTeam()), dex
    )

    private val garchompPaste = "Garchomp @ Life Orb\nAbility: Rough Skin\nSPs: 2 HP / 32 Atk / 32 Spe\nJolly Nature\n- Earthquake\n- Low Kick"

    // ---- Team builder ---------------------------------------------------------------------------

    @Test
    fun `slot editor enforces the Stat Point budget`() {
        fun form(vararg points: Pair<BattleStat, String>) =
            ChampionsSlotForm("Garchomp", "", "Rough Skin", "Jolly", listOf("Earthquake", "", "", ""), points.toMap())
        val legal = form(BattleStat.HP to "2", BattleStat.ATK to "32", BattleStat.SPE to "32")
        assertEquals(66, legal.usedPoints)
        assertEquals(emptyList<String>(), legal.problems())
        assertEquals(ChampionsSpSpread(hp = 2, atk = 32, spe = 32), legal.applyTo(null)!!.spread)

        for ((bad, message) in listOf(
            form(BattleStat.ATK to "33") to "Atk SP 33 exceeds 32",
            form(BattleStat.HP to "3", BattleStat.ATK to "32", BattleStat.SPE to "32") to "SP total 67 exceeds 66",
            form(BattleStat.ATK to "-1") to "Atk SP cannot be negative (-1)",
            form(BattleStat.ATK to "x") to "Atk SP must be a whole number",
            legal.copy(species = " ") to "Species is required",
            legal.copy(nature = "Speedy") to "Unknown nature: Speedy",
            legal.copy(moves = listOf("Protect", " protect")) to "The same move is listed twice"
        )) {
            assertEquals(listOf(message), bad.problems())
            assertNull(bad.applyTo(null))
        }
        assertEquals(67, form(BattleStat.HP to "3", BattleStat.ATK to "32", BattleStat.SPE to "32").usedPoints)
    }

    @Test
    fun `saving an unchanged editor changes nothing`() {
        for (paste in listOf(
            garchompPaste, "Chompy (Garchomp) (F)\nTera Type: Steel\nEVs: 252 Atk\nAdamant Nature", "Garchomp-Mega-Z @ Garchompite Z\nSerious Nature"
        )) {
            val slot = imported(paste).members.single()
            assertEquals(paste, slot, ChampionsSlotForm.of(slot).applyTo(slot))
        }
        // Another species keeps neither the nickname nor the Mega form.
        val old = imported("Chompy (Garchomp-Mega) @ Garchompite").members.single()
        val replaced = ChampionsSlotForm.of(old).copy(species = "Incineroar").applyTo(old)!!
        assertNull(replaced.set.nickname)
        assertNull(replaced.megaForm)
        // Another item than the stone ends the Mega Evolution.
        assertNull(ChampionsSlotForm.of(old).copy(item = "Life Orb").applyTo(old)!!.megaForm)
    }

    @Test
    fun `paste round trip and rejected import`() {
        val team = imported("$garchompPaste\n\nIncineroar\nSPs: 32 HP")
        assertEquals(team, imported(ChampionsTeamTransfer.export(team)!!))
        assertEquals(2, team.members.size)
        assertNull(ChampionsTeamTransfer.export(ChampionsTeam()))
        val rejected = ChampionsTeamTransfer.import("$garchompPaste\n\nIncineroar\nSPs: 33 HP") as TeamImportResult.Rejected
        assertTrue(rejected.problems.single(), "exceeds 32" in rejected.problems.single())
        val evs = ChampionsTeamTransfer.import("Garchomp\nEVs: 252 Atk") as TeamImportResult.Imported
        assertTrue(evs.notices.single(), "EVs" in evs.notices.single())
        assertEquals(0, evs.team.members.single().spread.total)
        assertThrows(IllegalArgumentException::class.java) { ChampionsTeam(emptyList()) }
    }

    @Test
    fun `a paste keeps the selected Mega form`() {
        for ((form, species, item) in listOf(
            Triple("Garchomp-Mega", "Garchomp", "Garchompite"), Triple("Garchomp-Mega-Z", "Garchomp", "Garchompite Z"),
            Triple("Charizard-Mega-X", "Charizard", "Charizardite X"), Triple("Charizard-Mega-Y", "Charizard", "Charizardite Y"),
            Triple("Floette-Mega", "Floette-Eternal", "Floettite"), Triple("Meowstic-M-Mega", "Meowstic", "Meowsticite"),
            Triple("Meowstic-F-Mega", "Meowstic-F", "Meowsticite"), Triple("Tatsugiri-Curly-Mega", "Tatsugiri", "Tatsugirinite"),
            Triple("Garchomp", "Garchomp", "Garchompite")
        )) {
            val team = imported("Chompy ($form) (F) @ $item\nSPs: 32 Atk\nSerious Nature\n- Earthquake")
            val slot = team.members.single()
            assertEquals(form, species, slot.set.species)
            assertEquals(form.takeIf { it != species }, slot.megaForm)
            val exported = ChampionsTeamTransfer.export(team)!!
            assertTrue(exported, exported.startsWith("Chompy ($form) (F) @ $item\n"))
            assertEquals(team, imported(exported))
        }
        // Also when the form was chosen here and not imported.
        val member = board(garchompPaste).mine.single()
        val chosen = ChampionsTeam().with(0, member.slot.withMega(member.megaForms[1]))
        assertEquals(chosen, imported(ChampionsTeamTransfer.export(chosen)!!))
    }

    @Test
    fun `mega form names`() {
        assertEquals("Charizard" to "Charizard-Mega-Y", ChampionsMegaNames.split("Charizard-Mega-Y"))
        assertEquals("Floette-Eternal" to "Floette-Mega", ChampionsMegaNames.split("Floette-Mega"))
        assertEquals("Meowstic-F" to "Meowstic-F-Mega", ChampionsMegaNames.split("Meowstic-F-Mega"))
        assertEquals("Yanmega" to null, ChampionsMegaNames.split("Yanmega"))
        assertEquals(listOf("Meowstic-M-Mega"), ChampionsMegaNames.candidates("meowstic"))
    }

    @Test
    fun `mega toggle uses the form's stone, types and ability`() {
        val member = board(garchompPaste).mine.single()
        assertEquals(listOf("Garchomp-Mega", "Garchomp-Mega-Z"), member.megaForms.map { it.name })
        val mega = member.slot.withMega(member.megaForms[1])
        assertEquals("Garchompite Z", mega.set.item)
        val resolved = ChampionsBoard.resolve(ChampionsCompanionState(mine = ChampionsTeam().with(3, mega)), dex).mine.single()
        assertEquals(3, resolved.index)
        assertEquals(listOf(PokemonType.DRAGON), resolved.species!!.types)
        assertEquals("Levitate", resolved.synergy()!!.ability)
        // (151 + 32 + 20) * 1.1 = 223.3
        assertEquals(223, resolved.stats()!!.spe)
        assertNull(mega.withMega(null).megaForm)
    }

    // ---- Dex ------------------------------------------------------------------------------------

    @Test
    fun `unknown names are reported and do not hide the rest`() {
        val member = board("Garchomp @ Lief Orb\n- Earthquake\n- Nonsense Beam").mine.single()
        assertEquals("Garchomp", member.species!!.name)
        assertEquals(listOf("Earthquake"), member.moves.map { it.name })
        assertEquals(listOf("Item: \"Lief Orb\"", "Unknown move: Nonsense Beam"), member.problems)
        val unknown = board("Missingno").mine.single()
        assertNull(unknown.species)
        assertNull(unknown.synergy())
        assertTrue(ChampionsSpeedBoard.ladder(board("Missingno"), SpeedConditions()).isEmpty())
    }

    @Test
    fun `answers are cached but an unavailable engine is asked again`() {
        dex.species("Garchomp")
        val before = calls
        dex.species("Garchomp")
        assertEquals(before, calls)

        var isReady = false
        val late = ChampionsDex { if (isReady) engine(it) else null }
        assertEquals(ChampionsDex.UNAVAILABLE, late.species("Garchomp"))
        assertNull(late.megaForms("Garchomp"))
        isReady = true
        assertTrue(late.species("Garchomp") is DexResult.Found)
        assertTrue(ChampionsDex { "not json" }.species("Garchomp") is DexResult.Missing)
        assertTrue(ChampionsDex { """{"success":true}""" }.species("Garchomp") is DexResult.Missing)
    }

    @Test
    fun `power of multi-strike moves is the total of all strikes`() {
        fun power(name: String, user: JSONObject? = null) = (dex.move(name, user) as DexResult.Found).value.power
        assertEquals(20 + 40 + 60, power("Triple Axel"))
        assertEquals(10 + 20 + 30, power("Triple Kick"))
        assertEquals(200, power("Population Bomb"))
        assertEquals(70, power("Double Hit"))
        assertEquals(85, power("Body Slam"))
        // Parental Bond: a second strike at a quarter, but nothing extra for a move that already strikes twice.
        val kangaskhan = ChampionsDex.combatant("Kangaskhan", "Kangaskhan-Mega", null, "Kangaskhanite")
        assertEquals(106, power("Body Slam", kangaskhan))
        assertEquals(70, power("Double Hit", kangaskhan))
    }

    // ---- Speed ----------------------------------------------------------------------------------

    @Test
    fun `speed conditions`() {
        val flutter = dex.found("Flutter Mane")
        val fast = StatBlock(100, 55, 55, 150, 155, 200)
        val slow = fast.copy(spa = 200)
        fun modifiers(mon: DexSpecies, stats: StatBlock, side: SideSpeedConditions = SideSpeedConditions(), field: SpeedConditions = SpeedConditions(), mega: Boolean = false) =
            ChampionsSpeedBoard.modifiers(mon, stats, mega, side, field)

        assertFalse(modifiers(flutter, fast).paradoxSpeedBoost)
        assertTrue(modifiers(flutter, fast, SideSpeedConditions(boosterEnergy = true)).paradoxSpeedBoost)
        assertTrue(modifiers(flutter, fast, field = SpeedConditions(weather = "Sun")).paradoxSpeedBoost)
        assertFalse("a tie goes to the other stat", modifiers(flutter, slow, SideSpeedConditions(boosterEnergy = true)).paradoxSpeedBoost)
        // Booster Energy and a Choice Scarf are both held items.
        assertFalse(modifiers(flutter, fast, SideSpeedConditions(boosterEnergy = true, choiceScarf = true)).choiceScarf)
        val garchomp = dex.found("Garchomp")
        assertTrue(modifiers(garchomp, fast, SideSpeedConditions(choiceScarf = true)).choiceScarf)
        assertFalse(modifiers(garchomp, fast, SideSpeedConditions(choiceScarf = true), mega = true).choiceScarf)
        assertFalse(modifiers(garchomp, fast, SideSpeedConditions(boosterEnergy = true)).paradoxSpeedBoost)
        assertTrue(modifiers(dex.found("Venusaur"), fast, field = SpeedConditions(weather = "Sun")).fieldAbilityBoost)
        assertFalse(modifiers(dex.found("Venusaur"), fast, field = SpeedConditions(weather = "Rain")).fieldAbilityBoost)
        assertFalse(modifiers(dex.found("Raichu"), fast, SideSpeedConditions(paralyzed = true)).paralyzed)
        assertTrue(modifiers(garchomp, fast, SideSpeedConditions(paralyzed = true)).paralyzed)
        // Chlorophyll doubles before Tailwind doubles again.
        assertEquals(400, ChampionsSpeedLadder.effectiveSpeed(100, SpeedModifiers(tailwind = true, fieldAbilityBoost = true)))
    }

    private fun ChampionsDex.found(name: String) = (species(name) as DexResult.Found).value

    @Test
    fun `ladder shows the range of an unknown opponent and Trick Room has no overflow`() {
        val board = board(garchompPaste, "Snorlax")
        val normal = ChampionsSpeedBoard.ladder(board, SpeedConditions())
        // Garchomp (102+32+20)*1.1 = 169; Snorlax (30+20)*0.9 = 45 to (30+32+20)*1.1 = 90
        assertEquals(listOf(169, 90, 45), normal.map { it.entries.single().effectiveSpeed })
        assertTrue(normal[1].entries.single().name, normal[1].entries.single().name.startsWith("Foe: Snorlax, fastest"))
        val room = ChampionsSpeedBoard.ladder(board, SpeedConditions(trickRoom = true, mine = SideSpeedConditions(tailwind = true)))
        assertEquals(listOf(45, 90, 338), room.map { it.entries.single().effectiveSpeed })
    }

    @Test
    fun `Klutz switches off the Choice Scarf`() {
        fun entry(ability: String, item: String, conditions: SpeedConditions = SpeedConditions()) =
            ChampionsSpeedBoard.ladder(board("Lopunny @ $item\nAbility: $ability\nSerious Nature"), conditions).single().entries.single()
        // Speeds of the shipped bundle.
        assertEquals(187, entry("Limber", "Choice Scarf").effectiveSpeed)
        for (ability in listOf("Klutz", "klutz")) assertEquals(125, entry(ability, "Choice Scarf").effectiveSpeed)
        assertTrue(entry("Klutz", "Choice Scarf").name, "Klutz disables Choice Scarf unless Neutralizing Gas" in entry("Klutz", "Choice Scarf").name)
        assertEquals("the what-if Scarf, too", 125, entry("Klutz", "Leftovers", SpeedConditions(mine = SideSpeedConditions(choiceScarf = true))).effectiveSpeed)
        // Iron Ball does nothing for Klutz, but Macho Brace still slows; the ladder counts neither and says so where it matters.
        assertTrue("Iron Ball not included" in entry("Limber", "Iron Ball").name)
        assertFalse("not included" in entry("Klutz", "Iron Ball").name)
        assertTrue("Macho Brace not included" in entry("Klutz", "Macho Brace").name)
    }

    @Test
    fun `Speed and Preview disclose every item Klutz switches off`() {
        val scarf = SpeedConditions(mine = SideSpeedConditions(choiceScarf = true))
        fun remarks(ability: String, item: String, conditions: SpeedConditions): List<Boolean> {
            val board = board("Lopunny @ $item\nAbility: $ability\nSerious Nature\n\nVenusaur\n\nIncineroar\n\nSnorlax", "Garchomp\n\nWeavile\n\nRaichu\n\nVaporeon")
            val ladder = ChampionsSpeedBoard.ladder(board, conditions).flatMap { it.entries }.map { it.name }.single { it.startsWith("You: Lopunny") }
            val notes = ChampionsPreviewBoard.build(board, conditions).notes.joinToString("\n")
            val expected = when {
                item == "Leftovers" || item == "Choice Scarf" -> "Choice Scarf"
                conditions == scarf -> "Iron Ball and Choice Scarf"
                else -> "Iron Ball"
            }
            return listOf(ladder, notes).map { "Klutz disables $expected unless Neutralizing Gas is active" in it }
        }
        val both = listOf(true, true)
        val neither = listOf(false, false)
        assertEquals(both, remarks("Klutz", "Choice Scarf", SpeedConditions()))
        assertEquals(both, remarks("Klutz", "Iron Ball", SpeedConditions()))
        assertEquals("the what-if Scarf", both, remarks("Klutz", "Leftovers", scarf))
        assertEquals(both, remarks("Klutz", "Choice Scarf", scarf))
        assertEquals(both, remarks("Klutz", "Iron Ball", scarf))
        assertEquals("nothing to switch off", neither, remarks("Klutz", "Leftovers", SpeedConditions()))
        assertEquals("the other side's what-if", neither, remarks("Klutz", "Leftovers", SpeedConditions(theirs = scarf.mine)))
        for (item in listOf("Choice Scarf", "Iron Ball")) assertEquals(neither, remarks("Limber", item, scarf))
    }

    @Test
    fun `Rivalry does not hide a species from Speed and Preview`() {
        val names = listOf("Luxray", "Haxorus", "Pyroar")
        for (name in names) assertEquals("Rivalry", dex.found(name).ability)
        for (ability in listOf("", "\nAbility: Rivalry")) {
            val board = board((names + "Snorlax").joinToString("\n\n") { it + ability.takeIf { _ -> it in names }.orEmpty() + "\n- Body Slam" }, "Garchomp\n\nWeavile\n\nRaichu\n\nVaporeon")
            assertEquals(emptyList<String>(), board.mine.flatMap { it.problems })
            assertEquals(names + "Snorlax", board.mine.map { it.species?.name })
            assertEquals(4, ChampionsSpeedBoard.ladder(board, SpeedConditions()).flatMap { it.entries }.count { it.name.startsWith("You: ") })
            assertNotNull(ChampionsPreviewBoard.build(board, SpeedConditions()).matrix)
            // A real calculation still leaves an unstated gender to the engine, which asks for it.
            val calc = ChampionsQuickCalc.build(CalcSelection(), board, SpeedConditions()) as QuickCalcRequest.Ready
            assertNull(calc.request.attacker.gender)
            assertNull(calc.request.defender.gender)
        }
    }

    @Test
    fun `Dragon Darts reaches the preview as a move that splits its strikes`() {
        val board = board("Haxorus\n- Dragon Darts\n\nVenusaur\n\nIncineroar\n\nSnorlax", "Garchomp\n\nWeavile\n\nRaichu\n\nVaporeon")
        val darts = ChampionsPreviewBoard.build(board, SpeedConditions()).matrix!!.mine.first().moves.single()
        assertEquals(PreviewMove("Dragon Darts", PokemonType.DRAGON, PreviewMoveCategory.PHYSICAL, 50), darts)
        assertTrue(darts.splitsTargets)
        assertFalse(darts.isSpread)
    }

    @Test
    fun `Speed abilities an opponent can switch off are marked`() {
        fun name(paste: String, conditions: SpeedConditions) = ChampionsSpeedBoard.ladder(board("$paste\nSPs: 32 Spe"), conditions).single().entries.single().name
        val sun = SpeedConditions(weather = "Sun")
        assertEquals("You: Venusaur (Chlorophyll boost assumes no Neutralizing Gas, Cloud Nine or Air Lock)", name("Venusaur", sun))
        assertEquals("You: Venusaur", name("Venusaur", SpeedConditions()))
        assertEquals("You: Raichu (Surge Surfer boost assumes no Neutralizing Gas)", name("Raichu\nAbility: Surge Surfer", SpeedConditions(terrain = "Electric")))
        assertTrue(name("Flutter Mane\nTimid Nature", sun).endsWith("(Protosynthesis boost assumes no Neutralizing Gas, Cloud Nine or Air Lock)"))
        assertTrue(name("Flutter Mane @ Booster Energy\nTimid Nature", sun).endsWith("(Protosynthesis boost assumes no Neutralizing Gas)"))
    }

    // ---- Preview --------------------------------------------------------------------------------

    @Test
    fun `preview needs four known members and lists what it assumed`() {
        val four = "$garchompPaste\n\nIncineroar\nSPs: 32 HP\n- Tailwind\n\nFlutter Mane\nSPs: 32 SpA\n- Moonblast\n\nVenusaur\nSPs: 32 HP"
        val short = ChampionsPreviewBoard.build(board(four, "Snorlax"), SpeedConditions())
        assertNull(short.matrix)
        assertEquals("Opponent: add at least 4 known Pokémon", short.problem)

        val preview = ChampionsPreviewBoard.build(board(four, "Snorlax\n\nRaichu\n\nIncineroar\n\nGarchomp"), SpeedConditions())
        val matrix = preview.matrix!!
        assertEquals(6, matrix.leads.size)
        assertTrue(matrix.theirs.all { it.moves.isNotEmpty() })
        assertEquals(setOf(PokemonType.ELECTRIC), matrix.theirs[1].immunities)
        assertTrue(preview.notes.any { "Low Kick is rated" in it })
        assertTrue(preview.notes.any { it.startsWith("Opponent: Snorlax has no Stat Points") })
        assertTrue(preview.notes.any { it.startsWith("Opponent: Snorlax has no moves") })
        assertFalse(preview.notes.any { "Your team: Garchomp has no" in it })
        assertNotNull(ChampionsPreviewBoard.build(board(four, "Snorlax\n\nSnorlax\n\nRaichu\n\nGarchomp"), SpeedConditions()).problem)
    }

    @Test
    fun `preview uses total power and the exceptions to the type chart`() {
        val mine = "Weavile\nSPs: 32 Atk\n- Triple Axel\n- Freeze-Dry\n\nIncineroar\n\nSnorlax\n\nGarchomp"
        val board = board(mine, "Vaporeon\n\nRaichu\n\nVenusaur\n\nFlutter Mane")
        val matrix = ChampionsPreviewBoard.build(board, SpeedConditions(weather = "Sun")).also { preview ->
            assertTrue(preview.notes.any { it.startsWith("Opponent: Venusaur: Chlorophyll boost assumes") })
        }.matrix!!
        val (axel, freezeDry) = matrix.mine[0].moves
        assertEquals(120, axel.power)
        assertEquals(2.0, ChampionsTeamPreviewMatrix.effectiveness(freezeDry, matrix.theirs[0]), 0.0)
        assertEquals(0.5, ChampionsTeamPreviewMatrix.effectiveness(axel, matrix.theirs[0]), 0.0)
        assertFalse("Vaporeon is covered", matrix.bringFours.first { 0 in it.members }.uncoveredOpponents.contains(0))
        val water = ChampionsTypeCoverageAnalyzer.offense(board.mine.mapNotNull { it.synergy() }).first { it.defendingType == PokemonType.WATER }
        assertEquals(2f, water.bestMultiplier, 0f)
        assertEquals(2f, matrix.offensiveCoverage.getValue(PokemonType.WATER), 0f)
    }

    // ---- Calculator -----------------------------------------------------------------------------

    private fun ready(selection: CalcSelection, board: ChampionsBoard, conditions: SpeedConditions = SpeedConditions()) =
        ChampionsQuickCalc.build(selection, board, conditions) as QuickCalcRequest.Ready

    @Test
    fun `champions request`() {
        val request = ready(CalcSelection(move = "Low Kick", isCrit = true), board(garchompPaste, "Incineroar"), SpeedConditions(weather = "Sun", theirs = SideSpeedConditions(tailwind = true, paralyzed = true)))
        val json = JSONObject(request.request.toJson())
        assertNull(request.generation)
        assertEquals("champions_sp", json.getString("mode"))
        assertEquals("Low Kick", json.getJSONObject("move").getString("name"))
        assertEquals("Intimidate", json.getJSONObject("defender").getString("ability"))
        assertEquals("par", json.getJSONObject("defender").getString("status"))
        assertTrue(json.getJSONObject("field").getJSONObject("defenderSide").getBoolean("isTailwind"))
        assertEquals("Sun", json.getJSONObject("field").getString("weather"))
        assertEquals(3, request.notes.size)
        assertTrue(request.notes.all { it.startsWith("Incineroar") })
    }

    @Test
    fun `main series requests`() {
        val evBoard = board("Garchomp\nAbility: Rough Skin\nLevel: 75\nEVs: 252 Atk\nJolly Nature\n- Earthquake", "Incineroar\nEVs: 252 HP")
        for (rules in CalcRules.values().filter { it.generation != null }) {
            val generation = rules.generation!!
            val json = JSONObject(ready(CalcSelection(rules = rules), evBoard, SpeedConditions(weather = "Snow")).request.toGen69Json(generation))
            assertEquals(generation, json.getInt("gen"))
            assertFalse(json.has("mode"))
            assertEquals(75, json.getJSONObject("attacker").getInt("level"))
            assertEquals(50, json.getJSONObject("defender").getInt("level"))
            assertEquals(if (generation == 9) "Snow" else "Hail", json.getJSONObject("field").getString("weather"))
            assertEquals(generation == 9, json.getJSONObject("attacker").has("alliesFainted"))
            assertEquals(generation == 9, json.getJSONObject("move").has("isStellarFirstUse"))
            assertEquals(generation == 9, json.getJSONObject("field").has("isSwordOfRuin"))
            assertEquals(generation >= 7, json.getJSONObject("field").getJSONObject("defenderSide").has("isAuroraVeil"))
        }
        val request = ready(CalcSelection(rules = CalcRules.GEN9), evBoard).request
        // Switched-on mechanics reach the bundle, which refuses them by name.
        assertTrue(JSONObject(request.copy(field = ChampionsField(swordOfRuin = true)).toGen69Json(8)).getJSONObject("field").getBoolean("isSwordOfRuin"))
        assertThrows(IllegalArgumentException::class.java) { request.toGen69Json(5) }
        assertThrows(IllegalArgumentException::class.java) { ready(CalcSelection(), evBoard).request.toGen69Json(9) }
    }

    @Test
    fun `stat points convert to EVs only within the EV cap`() {
        val fits = ready(CalcSelection(rules = CalcRules.GEN9), board("Garchomp\nSPs: 32 Atk / 32 Spe\n- Earthquake", "Incineroar"))
        assertEquals(StatBlock(atk = 252, spe = 252), (fits.request.attacker.spread as ChampionsStatSpread.EvIv).evs)
        assertTrue(fits.notes.any { "converted" in it })
        val blocked = ChampionsQuickCalc.build(CalcSelection(rules = CalcRules.GEN9), board(garchompPaste, "Incineroar"), SpeedConditions()) as QuickCalcRequest.Blocked
        assertTrue(blocked.reason, "516 EVs" in blocked.reason)
        for ((mine, theirs, reason) in listOf(
            Triple("Garchomp", "Incineroar", "no moves"), Triple(garchompPaste, null, "Choose a defender")
        )) {
            val result = ChampionsQuickCalc.build(CalcSelection(), board(mine, theirs), SpeedConditions()) as QuickCalcRequest.Blocked
            assertTrue(result.reason, reason in result.reason)
        }
    }

    @Test
    fun `a response for another ruleset is a failure`() {
        val champions = """{"success":true,"ruleset":"champions_sp","damageByHit":[[1,1,1,1,1,1,1,1,1,1,1,1,1,1,1,2]],"minDamage":1,"maxDamage":2,
            "attacker":{"stats":{"hp":1,"atk":1,"def":1,"spa":1,"spd":1,"spe":1}},"defender":{"stats":{"hp":1,"atk":1,"def":1,"spa":1,"spd":1,"spe":1},"maxHP":1},
            "speed":{"attacker":1,"defender":1},"koChance":"","desc":"","assumptions":[]}"""
        assertTrue(ChampionsBundleResponse.parse(champions, "champions_sp") is ChampionsBundleResponse.Success)
        assertTrue(ChampionsBundleResponse.parse(champions, "gen9_sv") is ChampionsBundleResponse.Failure)
        val gen8 = champions.replace("champions_sp", "gen8_swsh_bdsp")
        assertTrue(ChampionsBundleResponse.parse(gen8, "gen8_swsh_bdsp") is ChampionsBundleResponse.Success)
        assertTrue(ChampionsBundleResponse.parse(gen8) is ChampionsBundleResponse.Failure)
    }

    // ---- PK inspector ---------------------------------------------------------------------------

    @Test
    fun `pk inspector always shows the unconfirmed offset disclaimer`() {
        val bytes = ByteArray(PkFormat.PK9.storedSize)
        fun word(offset: Int, value: Int) { bytes[offset] = value.toByte(); bytes[offset + 1] = (value shr 8).toByte() }
        word(0x08, 445)
        word(0x14, 24)
        word(0x72, 89)
        word(0x06, CleanRoomPkBinaryParser.checksum(bytes, PkFormat.PK9))
        val good = PkInspection.read("chomp.PK9", bytes.inputStream())
        assertFalse(good.lines.toString(), good.isError)
        assertTrue("National Dex #445" in good.lines && "Moves #89" in good.lines)
        val oversized = PkInspection.read("big.pk6", ByteArray(1_000_000).inputStream())
        val others = listOf(oversized, PkInspection.read("team.txt", bytes), PkInspection.read("damaged.pk9", ByteArray(328) { 1 }), PkInspection.unreadable("gone.pk7"))
        assertTrue(others.all { it.isError })
        for (inspection in others + good) assertTrue(inspection.fileName, "await confirmation" in inspection.disclaimer)
        assertTrue(".pk6 import" in oversized.disclaimer)
    }

    @Test
    fun `the latest inspected file wins over a slower earlier one`() = runBlocking {
        val scope = CoroutineScope(SupervisorJob())
        val session = ChampionsCompanionSession(scope)
        try {
            val isReading = CountDownLatch(1)
            val release = CountDownLatch(1)
            val slow = session.inspectPk({ "slow.pk9" }, {
                isReading.countDown()
                release.await()
                ByteArray(1).inputStream()
            })
            assertTrue(isReading.await(10, TimeUnit.SECONDS))
            withTimeout(10_000) { session.inspectPk({ "fast.pk8" }, { ByteArray(1).inputStream() }).join() }
            assertEquals("fast.pk8", session.state.value.pkInspection!!.fileName)
            release.countDown()
            withTimeout(10_000) { slow.join() }
            assertEquals("fast.pk8", session.state.value.pkInspection!!.fileName)

            // Neither a failing name nor a failing stream escapes, and the next file is still read.
            for ((name, open) in listOf<Pair<() -> String?, () -> InputStream?>>(
                { throw SecurityException("no grant") } to { null }, { "gone.pk7" } to { throw IOException("gone") }, { "none.pk7" } to { null }
            )) {
                session.state.value = ChampionsCompanionState()
                withTimeout(10_000) { session.inspectPk(name, open).join() }
                assertEquals(listOf("The file could not be read"), session.state.value.pkInspection!!.lines)
            }
        } finally {
            scope.cancel()
        }
    }
}
