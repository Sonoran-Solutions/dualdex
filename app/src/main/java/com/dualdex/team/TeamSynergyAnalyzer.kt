package com.dualdex.team

import com.dualdex.pokemon.DeclaredAbility
import com.dualdex.pokemon.GameDataPack
import com.dualdex.pokemon.MoveCategory
import com.dualdex.pokemon.MoveInfo
import com.dualdex.pokemon.ParsedPokemon
import com.dualdex.pokemon.PokemonType
import com.dualdex.pokemon.SpeciesInfo
import com.dualdex.pokemon.getSupportedMove
import com.dualdex.pokemon.hns.HeartAndSoul205DataPack
import com.dualdex.pokemon.hns.HnsDynamicMoveType
import com.dualdex.pokemon.unbound.UnboundDataPack

/**
 * Type-synergy audit of the player's own party.
 *
 * Every matchup goes through [GameDataPack.getEffectiveness], so the active ruleset decides (Steel
 * resisting Ghost/Dark, Fairy, ROM-specific charts). The input is only the player's party; no
 * opponent data is accepted.
 */
object TeamSynergyAnalyzer {
    private const val MAX_RECOMMENDATIONS = 3
    private const val STACKED_WEAKNESS = 3

    /** Common two-type walls whose combination hides weaknesses the single types have. */
    private val DUAL_WALLS: List<Pair<PokemonType, PokemonType>> = listOf(
        PokemonType.STEEL to PokemonType.FLYING,
        PokemonType.WATER to PokemonType.GROUND,
        PokemonType.GHOST to PokemonType.DARK,
        PokemonType.STEEL to PokemonType.PSYCHIC,
        PokemonType.STEEL to PokemonType.GHOST,
        PokemonType.GRASS to PokemonType.STEEL,
        PokemonType.WATER to PokemonType.FLYING,
        PokemonType.WATER to PokemonType.DRAGON,
        PokemonType.STEEL to PokemonType.FAIRY,
        PokemonType.WATER to PokemonType.FAIRY,
        PokemonType.DRAGON to PokemonType.FAIRY
    )

    /** Damage ignores the type chart (fixed amount, HP fraction, OHKO, or returned damage). */
    private val FIXED_DAMAGE_MOVES = setOf(
        "sonicboom", "dragonrage", "seismictoss", "nightshade", "psywave", "superfang",
        "naturesmadness", "ruination", "guardianofalola", "finalgambit", "endeavor", "counter",
        "mirrorcoat", "metalburst", "comeuppance", "bide", "guillotine", "horndrill", "fissure",
        "sheercold"
    )

    /** Typeless, or typed at runtime from data the party record does not give us. */
    private val UNTYPED_MOVES = setOf("struggle", "hiddenpower")
    private val TYPELESS_BEFORE_GEN5 = setOf("futuresight", "doomdesire", "beatup")

    /** Ordinary typed damage whose power depends on battle state; packs may store power 0. */
    private val VARIABLE_POWER_MOVES = setOf(
        "lowkick", "flail", "reversal", "return", "present", "frustration", "magnitude", "beatup",
        "spitup", "gyroball", "fling", "trumpcard", "wringout", "punishment", "grassknot",
        "crushgrip", "heavyslam", "electroball", "heatcrash", "hardpress"
    )

    /** Moves whose type comes from the held item. */
    private val ITEM_TYPED_MOVES = setOf("judgment", "technoblast", "multiattack", "naturalgift")

    /** Moves with their own runtime type rule, which the "-ate" abilities do not convert. */
    private val ATE_EXEMPT_MOVES = ITEM_TYPED_MOVES + setOf("weatherball", "terrainpulse")

    private val SOUND_MOVES = setOf(
        "uproar", "hypervoice", "bugbuzz", "chatter", "round", "echoedvoice", "relicsong", "snarl",
        "snore", "disarmingvoice", "boomburst", "sparklingaria", "clangingscales", "overdrive",
        "eeriespell", "torchsong", "alluringvoice", "psychicnoise"
    )

    private val ATE_ABILITIES = mapOf(
        "pixilate" to PokemonType.FAIRY,
        "aerilate" to PokemonType.FLYING,
        "refrigerate" to PokemonType.ICE,
        "galvanize" to PokemonType.ELECTRIC
    )

    /**
     * Types a Pokémon can have in [pack]'s chart. Stellar is a Terastal move type that is always
     * neutral in static matchups, so it carries no synergy information and is left out.
     */
    fun chartTypes(pack: GameDataPack): List<PokemonType> = PokemonType.values().filter {
        it != PokemonType.STELLAR && (it != PokemonType.FAIRY || pack.hasFairyType)
    }

    /**
     * @param abilitiesTrusted false when the running game is known to replace declared abilities
     *   (H&S ability randomizer); every ability is then left unresolved.
     * @param legendaryAbilities H&S's observed Legendary Abilities setting, or `null` when it was not
     *   observed; the members it can affect are then left unresolved.
     */
    fun analyze(
        party: List<ParsedPokemon>,
        pack: GameDataPack,
        abilitiesTrusted: Boolean = true,
        legendaryAbilities: Boolean? = null
    ): TeamSynergyReport {
        val types = chartTypes(pack)
        val members = ArrayList<SynergyMember>()
        val attacks = ArrayList<Attack>()
        var unresolved = 0
        party.forEachIndexed { index, mon ->
            if (!mon.isValid || mon.isEmpty || mon.isEgg) return@forEachIndexed
            val species = resolveSpecies(mon, pack)
            if (species == null) {
                unresolved++
            } else {
                val member = resolveMember(index, mon, species, pack, types, abilitiesTrusted, legendaryAbilities)
                members += member
                attacks += resolveAttacks(mon, species, member, pack)
            }
        }
        if (members.isEmpty()) return TeamSynergyReport.empty(unresolved)

        val defense = types.map { aggregate(it, members) }
        val offense = types.map { defender ->
            val hits = attacks.map { it to it.against(listOf(defender), pack) }
            OffensiveCoverage(
                defendType = defender,
                bestStab = hits.filter { it.first.stab }.maxOfOrNull { it.second },
                bestMove = hits.maxOfOrNull { it.second },
                superEffectiveCount = hits.count { it.second > 1.0 }
            )
        }
        val walls = if (attacks.isEmpty()) emptyList() else DUAL_WALLS.filter { (a, b) ->
            a in types && b in types && attacks.none { it.against(listOf(a, b), pack) > 1.0 }
        }
        return TeamSynergyReport(
            members = members,
            unresolvedCount = unresolved,
            defense = defense,
            alerts = buildAlerts(defense, members),
            damagingMoveCount = attacks.size,
            offense = offense,
            unaddressedWalls = walls,
            recommendations = recommend(pack, types, defense, offense)
        )
    }

    /**
     * Effective incoming multiplier. A `null` [ability] means unresolved and applies no modifier.
     */
    fun incomingMultiplier(
        attack: PokemonType,
        type1: PokemonType,
        type2: PokemonType?,
        ability: String?,
        pack: GameDataPack
    ): Double {
        val base = typeMultiplier(attack, type1, type2, pack)
        // Lightning Rod and Storm Drain only redirected moves before Generation V.
        val absorbsRedirected = pack.generation >= 5
        return when (ability?.let(::key)) {
            "levitate", "eartheater" -> if (attack == PokemonType.GROUND) 0.0 else base
            "flashfire", "wellbakedbody" -> if (attack == PokemonType.FIRE) 0.0 else base
            "waterabsorb" -> if (attack == PokemonType.WATER) 0.0 else base
            "stormdrain" -> if (attack == PokemonType.WATER && absorbsRedirected) 0.0 else base
            "dryskin" -> when (attack) {
                PokemonType.WATER -> 0.0
                PokemonType.FIRE -> base * 1.25
                else -> base
            }
            "voltabsorb", "motordrive" -> if (attack == PokemonType.ELECTRIC) 0.0 else base
            "lightningrod" -> if (attack == PokemonType.ELECTRIC && absorbsRedirected) 0.0 else base
            "sapsipper" -> if (attack == PokemonType.GRASS) 0.0 else base
            "wonderguard" -> if (base > 1.0) base else 0.0
            "thickfat" -> if (attack == PokemonType.FIRE || attack == PokemonType.ICE) base * 0.5 else base
            "heatproof", "waterbubble" -> if (attack == PokemonType.FIRE) base * 0.5 else base
            "purifyingsalt" -> if (attack == PokemonType.GHOST) base * 0.5 else base
            "fluffy" -> if (attack == PokemonType.FIRE) base * 2.0 else base
            "filter", "solidrock", "prismarmor" -> if (base > 1.0) base * 0.75 else base
            else -> base
        }
    }

    private fun typeMultiplier(
        attack: PokemonType,
        type1: PokemonType,
        type2: PokemonType?,
        pack: GameDataPack
    ): Double = pack.getEffectiveness(attack, type1) *
        (type2?.takeIf { it != type1 }?.let { pack.getEffectiveness(attack, it) } ?: 1.0)

    private fun resolveSpecies(mon: ParsedPokemon, pack: GameDataPack): SpeciesInfo? {
        if (mon.species <= 0) return null
        // Unbound alternate forms carry a placeholder Normal typing, not a verified one.
        return pack.getSpeciesByRomSpeciesId(mon.species)
            ?.takeUnless { it.name.endsWith(UnboundDataPack.FORM_UNVERIFIED_SUFFIX) }
    }

    private fun resolveMember(
        index: Int,
        mon: ParsedPokemon,
        species: SpeciesInfo,
        pack: GameDataPack,
        types: List<PokemonType>,
        abilitiesTrusted: Boolean,
        legendaryAbilities: Boolean?
    ): SynergyMember {
        val slotUsable = abilitiesTrusted && mon.abilitySlotKnown
        val override = if (slotUsable && mon.abilitySlot == 0) {
            pack.getLegendaryModeAbility(species.id) as? DeclaredAbility.Declared
        } else {
            null
        }
        val ability = when {
            !slotUsable || (override != null && legendaryAbilities == null) -> null
            override != null && legendaryAbilities == true -> override.name
            else -> (pack.getDeclaredAbilityForSlot(species.id, mon.abilitySlot) as? DeclaredAbility.Declared)?.name
        }
        return SynergyMember(
            partyIndex = index,
            name = mon.nickname.ifBlank { species.name },
            type1 = species.type1,
            type2 = species.type2?.takeIf { it != species.type1 },
            ability = ability,
            incoming = types.associateWith {
                incomingMultiplier(it, species.type1, species.type2, ability, pack)
            },
            needsLegendarySetting = override != null && legendaryAbilities == null
        )
    }

    private fun aggregate(attack: PokemonType, members: List<SynergyMember>): DefensiveSynergy {
        val buckets = members.groupingBy { DefenseBucket.of(it.incoming.getValue(attack)) }.eachCount()
        fun count(bucket: DefenseBucket) = buckets[bucket] ?: 0
        return DefensiveSynergy(
            attackType = attack,
            immuneCount = count(DefenseBucket.IMMUNE),
            doubleResistCount = count(DefenseBucket.DOUBLE_RESIST),
            resistCount = count(DefenseBucket.RESIST),
            neutralCount = count(DefenseBucket.NEUTRAL),
            weakCount = count(DefenseBucket.WEAK),
            quadWeakCount = count(DefenseBucket.QUAD_WEAK)
        )
    }

    private fun isSharedWeakness(row: DefensiveSynergy): Boolean =
        row.exposedCount >= STACKED_WEAKNESS || (row.exposedCount >= 2 && row.coveredCount == 0)

    private fun isUnresisted(row: DefensiveSynergy): Boolean =
        row.coveredCount == 0 && row.exposedCount >= 1

    private fun buildAlerts(defense: List<DefensiveSynergy>, members: List<SynergyMember>): List<SynergyAlert> {
        val alerts = ArrayList<Pair<DefensiveSynergy, SynergyAlert>>()
        for (row in defense) {
            val type = row.attackType
            fun inBuckets(vararg buckets: DefenseBucket) =
                members.filter { DefenseBucket.of(it.incoming.getValue(type)) in buckets }
            val exposed = inBuckets(DefenseBucket.WEAK, DefenseBucket.QUAD_WEAK).map { it.name }
            fun add(kind: SynergyAlertKind, names: List<String>, message: String) {
                alerts += row to SynergyAlert(kind, type, names, message)
            }
            if (isSharedWeakness(row)) {
                val cover = if (row.coveredCount == 0) "nobody resists it" else "${row.coveredCount} resist or are immune"
                add(SynergyAlertKind.SHARED_WEAKNESS, exposed, "${row.exposedCount} members are weak to ${type.displayName}; $cover")
            }
            if (row.quadWeakCount > 0 && row.coveredCount == 0) {
                val quad = inBuckets(DefenseBucket.QUAD_WEAK)
                val hits = quad.joinToString(", ") { "${it.name} takes ${formatMultiplier(it.incoming.getValue(type))}" }
                add(SynergyAlertKind.QUAD_WEAKNESS, quad.map { it.name }, "$hits from ${type.displayName} with no resistant teammate")
            }
            if (isUnresisted(row)) {
                add(SynergyAlertKind.UNRESISTED_THREAT, exposed, "Nobody resists ${type.displayName}; it hits ${exposed.joinToString(", ")} hard")
            }
        }
        // Stable sort: equal alerts keep chart order.
        return alerts.sortedWith(
            compareBy({ it.second.kind.ordinal }, { it.first.netBalance })
        ).map { it.second }
    }

    // ---- Offense ---------------------------------------------------------------------------

    /** One damaging move after its user's form, item or ability rewrote the type. */
    private class Attack(
        private val types: List<PokemonType>,
        val stab: Boolean,
        private val hitsGhost: Boolean,
        private val freezeDry: Boolean,
        private val hitsFlying: Boolean
    ) {
        fun against(defenders: List<PokemonType>, pack: GameDataPack): Double =
            // Thousand Arrows is neutral on any airborne Flying type, whatever its other type is.
            if (hitsFlying && PokemonType.FLYING in defenders) 1.0
            else defenders.fold(1.0) { total, defender -> total * against(defender, pack) }

        private fun against(defender: PokemonType, pack: GameDataPack): Double {
            if (freezeDry && defender == PokemonType.WATER) return 2.0
            return types.fold(1.0) { total, type ->
                val ignoresImmunity = hitsGhost && defender == PokemonType.GHOST &&
                    (type == PokemonType.NORMAL || type == PokemonType.FIGHTING)
                total * if (ignoresImmunity) 1.0 else pack.getEffectiveness(type, defender)
            }
        }
    }

    private fun resolveAttacks(
        mon: ParsedPokemon,
        species: SpeciesInfo,
        member: SynergyMember,
        pack: GameDataPack
    ): List<Attack> {
        val ability = member.ability?.let(::key)
        return mon.moves.filter { it > 0 }.distinct().mapNotNull { id ->
            val move = pack.getSupportedMove(id) ?: return@mapNotNull null
            val name = key(move.name)
            if (!isTypedDamage(move, name, pack)) return@mapNotNull null
            val type = if (name in ITEM_TYPED_MOVES) {
                itemMoveType(move, name, mon, ability, pack) ?: return@mapNotNull null
            } else formMoveType(move, name, species, ability, pack) ?: when {
                ability == "normalize" -> PokemonType.NORMAL
                ability == "liquidvoice" && name in SOUND_MOVES -> PokemonType.WATER
                move.type == PokemonType.NORMAL && name !in ATE_EXEMPT_MOVES ->
                    ATE_ABILITIES[ability] ?: move.type
                else -> move.type
            }
            Attack(
                types = if (name == "flyingpress") listOf(type, PokemonType.FLYING) else listOf(type),
                stab = type == member.type1 || type == member.type2,
                hitsGhost = ability == "scrappy" || ability == "mindseye",
                freezeDry = name == "freezedry",
                hitsFlying = name == "thousandarrows"
            )
        }
    }

    /**
     * `null` when the held item, or the type it gives, is not known for this pack, and when Natural
     * Gift has no usable berry and so fails.
     */
    private fun itemMoveType(
        move: MoveInfo,
        name: String,
        mon: ParsedPokemon,
        ability: String?,
        pack: GameDataPack
    ): PokemonType? {
        val withoutItem = move.type.takeUnless { name == "naturalgift" }
        return when {
            !mon.heldItemKnown -> null
            // Klutz suppresses the held item.
            mon.heldItem == 0 || ability == "klutz" -> withoutItem
            isHeartAndSoul(pack) -> HnsDynamicMoveType.fromHeldItem(move.id, mon.heldItem) ?: withoutItem
            else -> null
        }
    }

    /** Type a move takes from its user's species or form, or `null` when it keeps its own. */
    private fun formMoveType(
        move: MoveInfo,
        name: String,
        species: SpeciesInfo,
        ability: String?,
        pack: GameDataPack
    ): PokemonType? {
        val user = key(species.name)
        return when {
            name == "revelationdance" -> species.type1
            // Both follow the form's second type; Combat Breed and Teal Mask have only one.
            name == "ragingbull" && user.startsWith("tauros") -> species.type2 ?: species.type1
            name == "ivycudgel" && user.startsWith("ogerpon") -> species.type2 ?: species.type1
            // Normalize overrides Hangry Morpeko's Aura Wheel.
            isHeartAndSoul(pack) && ability != "normalize" -> HnsDynamicMoveType.fromSpecies(move.id, species.id)
            else -> null
        }
    }

    private fun isHeartAndSoul(pack: GameDataPack): Boolean = pack.id == HeartAndSoul205DataPack.id

    private fun isTypedDamage(move: MoveInfo, name: String, pack: GameDataPack): Boolean =
        move.category != MoveCategory.STATUS &&
            name !in FIXED_DAMAGE_MOVES &&
            name !in UNTYPED_MOVES &&
            !(pack.generation < 5 && name in TYPELESS_BEFORE_GEN5) &&
            (move.power > 0 || name in VARIABLE_POWER_MOVES)

    // ---- Recommendations -------------------------------------------------------------------

    /**
     * Ranks every single and dual typing in the chart. Ability-free by design: it recommends a
     * typing, not a species, and does not claim that a species with that typing exists in the ROM.
     */
    private fun recommend(
        pack: GameDataPack,
        types: List<PokemonType>,
        defense: List<DefensiveSynergy>,
        offense: List<OffensiveCoverage>
    ): List<TypeRecommendation> {
        val problemWeight = defense.associate { row ->
            row.attackType to when {
                isSharedWeakness(row) -> 3
                isUnresisted(row) -> 2
                row.exposedCount > 0 && row.netBalance < 0 -> 1
                else -> 0
            }
        }
        val gaps = offense.filter { it.isUnaddressed }.map { it.defendType }
        val candidates = types.indices.flatMap { i ->
            listOf(types[i] to null) + (i + 1 until types.size).map { j -> types[i] to types[j] }
        }
        return candidates.mapNotNull { (type1, type2) ->
            var score = 0
            val covers = ArrayList<PokemonType>()
            for (row in defense) {
                val weight = problemWeight.getValue(row.attackType)
                when (DefenseBucket.of(typeMultiplier(row.attackType, type1, type2, pack))) {
                    DefenseBucket.IMMUNE, DefenseBucket.DOUBLE_RESIST -> score += weight * 3
                    DefenseBucket.RESIST -> score += weight * 2
                    DefenseBucket.NEUTRAL -> continue
                    DefenseBucket.WEAK, DefenseBucket.QUAD_WEAK -> {
                        if (row.exposedCount >= STACKED_WEAKNESS) return@mapNotNull null
                        val quad = typeMultiplier(row.attackType, type1, type2, pack) >= 4.0
                        score -= (1 + weight) * (if (quad) 2 else 1)
                        continue
                    }
                }
                if (weight > 0) covers += row.attackType
            }
            val stabs = listOfNotNull(type1, type2)
            val covered = gaps.filter { gap -> stabs.any { pack.getEffectiveness(it, gap) > 1.0 } }
            score += covered.size * 2
            if (score <= 0 || (covers.isEmpty() && covered.isEmpty())) return@mapNotNull null
            TypeRecommendation(
                type1 = type1,
                type2 = type2,
                score = score,
                covers = covers,
                addsStab = stabs.filter { stab -> covered.any { pack.getEffectiveness(stab, it) > 1.0 } }
            )
        }.sortedWith(
            compareByDescending<TypeRecommendation> { it.score }
                .thenBy { if (it.type2 == null) 0 else 1 }
                .thenBy { it.type1.ordinal }
                .thenBy { it.type2?.ordinal ?: -1 }
        ).take(MAX_RECOMMENDATIONS)
    }

    /** Packs spell names differently (`LEVITATE`, `Lightning Rod`, `MIND'S EYE`, `SONICBOOM`). */
    private fun key(name: String): String = name.lowercase().filter { it.isLetterOrDigit() }
}
