package com.dualdex.pokemon.nextwave

import com.dualdex.romhack.RomHackProfile

/** Which shipped calculator engine a hack's documented mechanics are closest to. */
enum class CalcEngineFamily { EXPANSION_TIER_B, CFRU_TIER_B, VANILLA_GEN3 }

/** One Nuzlocke level cap: the highest level allowed until [milestone] is cleared. */
data class BossLevelCap(val milestone: String, val level: Int)

/**
 * Documentation-derived ruleset metadata for one hack.
 *
 * Nothing here is ROM evidence: it never grants memory access, and a profile's hashes, layout and
 * verification flags live only in its JSON.
 */
data class NextWaveHack(
    val profileId: String,
    val calcEngineFamily: CalcEngineFamily,
    /** Generation of the calculator engine, which can lack rules the hack itself has. */
    val defaultGeneration: Int,
    /** Whether the hack itself has the Fairy type, whatever [calcEngineFamily] supports. */
    val hasFairyType: Boolean,
    /** Whether the hack itself sets physical/special per move, whatever [calcEngineFamily] supports. */
    val hasPhysicalSpecialSplit: Boolean,
    /** Highest EV any single stat may hold, or null when the hack documents no such rule. */
    val evCap: Int? = null,
    val bossLevelCaps: List<BossLevelCap> = emptyList(),
    /** True only when [bossLevelCaps] was checked against published documentation of the hack. */
    val levelCapsDocumented: Boolean = false,
    /** Where [bossLevelCaps] came from and what is uncertain, or why a hack's caps are left out. */
    val levelCapNote: String = "",
    val notableMechanics: List<String> = emptyList()
)

/** Rulesets for the next-wave GBA hacks whose ROM and memory layout are not verified yet. */
object NextWaveHackCatalog {

    private fun caps(vararg entries: Pair<String, Int>): List<BossLevelCap> =
        entries.map { (milestone, level) -> BossLevelCap(milestone, level) }

    val hacks: List<NextWaveHack> = listOf(
        NextWaveHack(
            profileId = "run_and_bun",
            calcEngineFamily = CalcEngineFamily.EXPANSION_TIER_B,
            defaultGeneration = 8,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            evCap = 0,
            bossLevelCaps = caps(
                "Aqua Grunt (Route 104)" to 12,
                "Aqua Grunts (Museum)" to 17,
                "Brawly" to 21,
                "Roxanne" to 25,
                "Chelle (Route 117)" to 32,
                "Wattson" to 35,
                "Rival (Cycling Road)" to 38,
                "Norman" to 42,
                "Vito (Fallarbor Town)" to 48,
                "Maxie (Mt. Chimney)" to 54,
                "Flannery" to 57,
                "Shelly (Weather Institute)" to 65,
                "Rival (Route 119)" to 66,
                "Winona" to 69,
                "Rival (Lilycove City)" to 73,
                "Archie (Mt. Pyre)" to 76,
                "Maxie (Magma Hideout)" to 79,
                "Matt (Aqua Hideout)" to 81,
                "Tate & Liza" to 85,
                "Archie (Seafloor Cavern)" to 89,
                "Juan" to 91,
                "Vito (Victory Road)" to 95,
                "Champion Wallace" to 99
            ),
            levelCapsDocumented = true,
            levelCapNote = "v1.07 caps from the developer's Mechanic Changes text, as reproduced by " +
                "nuzlockeatlas.com/run-and-bun/level-caps and runlocke.com/docs/run-bun. From Flannery " +
                "on, a boss's own highest level can be 1-2 above the cap.",
            notableMechanics = listOf(
                "EVs are removed: every stat is calculated with 0 EVs",
                "Generation 8 mechanics unless the hack's documentation says otherwise",
                "Per-move physical/special split and Fairy type",
                "Doubles and custom field effects are not modelled by the calculator"
            )
        ),
        NextWaveHack(
            profileId = "inflamed_red",
            calcEngineFamily = CalcEngineFamily.CFRU_TIER_B,
            defaultGeneration = 8,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            notableMechanics = listOf(
                "CFRU FireRed base with Generation 1-8 Pokemon",
                "Per-move physical/special split and Fairy type",
                "Mega Evolution and Dynamax are not modelled by the calculator"
            )
        ),
        NextWaveHack(
            profileId = "inclement_emerald",
            calcEngineFamily = CalcEngineFamily.EXPANSION_TIER_B,
            defaultGeneration = 8,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            bossLevelCaps = caps(
                "Gym 1" to 16,
                "Gym 2" to 25,
                "Gym 3" to 38,
                "Gym 4" to 50,
                "Gym 5" to 54,
                "Gym 6" to 70,
                "Gym 7" to 85,
                "Gym 8" to 92,
                "Elite Four and Champion" to 95
            ),
            levelCapsDocumented = true,
            levelCapNote = "The game's \"More Caps\" setting, by badges held, from " +
                "romhackguides.com/hacks/inclement-emerald. The player picks the setting at the start: " +
                "\"Default\" stops capping after 4 badges, and \"Strict\" uses " +
                "14/20/30/40/45/55/60/70/80. Trainer levels scale with the party.",
            notableMechanics = listOf(
                "Per-move physical/special split and Fairy type",
                "Mega Evolution is not modelled by the calculator",
                "Your own Pokemon keep their EVs on every difficulty, including Normal: enter their real EVs",
                "Opposing trainers' Pokemon have 0 EVs on Normal and use EVs on Hard and Challenge"
            )
        ),
        NextWaveHack(
            profileId = "firered_rocket_edition",
            calcEngineFamily = CalcEngineFamily.VANILLA_GEN3,
            defaultGeneration = 3,
            hasFairyType = true,
            hasPhysicalSpecialSplit = true,
            notableMechanics = listOf(
                "colonelsalt's FireRed story hack, with the Fairy type and a per-move physical/special split",
                "Estimated with the vanilla Generation 3 engine, which has no Fairy type and sets category " +
                    "by move type",
                "Fairy-type Pokemon and moves, and moves whose category differs between the two rules " +
                    "(such as Dragon Claw), are refused",
                "Whether Steel still resists Ghost and Dark is unconfirmed; the engine assumes it does"
            )
        ),
        NextWaveHack(
            profileId = "firered_omega",
            calcEngineFamily = CalcEngineFamily.VANILLA_GEN3,
            defaultGeneration = 3,
            hasFairyType = false,
            hasPhysicalSpecialSplit = false,
            levelCapNote = "Unconfirmed, so no caps are listed: boss levels vary across FireRed Omega " +
                "releases, and published lists have not been checked against a specific Drayano build.",
            notableMechanics = listOf(
                "Drayano's original release, with vanilla Generation 3 battle mechanics",
                "Category follows the move's type; there is no Fairy type",
                "Fan-made DX and Plus versions may use different rules"
            )
        )
    )

    private val byProfileId: Map<String, NextWaveHack> = hacks.associateBy { it.profileId }

    fun forProfile(profile: RomHackProfile): NextWaveHack? = byProfileId[profile.id]
}
