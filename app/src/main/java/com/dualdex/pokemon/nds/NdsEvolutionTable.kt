package com.dualdex.pokemon.nds

/** What makes a Pokémon evolve. */
enum class NdsEvolutionTrigger {
    LEVEL,
    FRIENDSHIP,
    USE_ITEM,
    TRADE,
    TRADE_HOLDING_ITEM,
    LEVEL_HOLDING_ITEM,
    LEVEL_KNOWING_MOVE,
    LEVEL_AT_LOCATION,
    LEVEL_WITH_PARTY_MEMBER,
    CONTEST_BEAUTY;

    val needsTrade: Boolean get() = this == TRADE || this == TRADE_HOLDING_ITEM
}

/** One evolution, by National Dex number. [detail] names the item, move, place or condition. */
data class NdsEvolution(
    val fromId: Int,
    val toId: Int,
    val trigger: NdsEvolutionTrigger,
    val detail: String,
    val minLevel: Int? = null
)

internal fun byLevel(from: Int, to: Int, level: Int, condition: String? = null) =
    NdsEvolution(from, to, NdsEvolutionTrigger.LEVEL, listOfNotNull("Level $level", condition).joinToString(", "), level)

internal fun byItem(from: Int, to: Int, item: String, condition: String? = null) =
    NdsEvolution(from, to, NdsEvolutionTrigger.USE_ITEM, listOfNotNull(item, condition).joinToString(", "))

internal fun byFriendship(from: Int, to: Int, condition: String = "any time of day") =
    NdsEvolution(from, to, NdsEvolutionTrigger.FRIENDSHIP, "High friendship, $condition")

/**
 * How Pokémon evolve in the retail Gen 4 and Gen 5 games: every method those generations introduced
 * or changed, plus the trade evolutions carried over from earlier games. Lines that only ever
 * level up as they did in Gen 3 are left out.
 *
 * Written for DualDex from public facts; no ROM was read. A hack's own changes are in
 * [NdsHackOverridePack.evolutionChange], never here.
 */
object NdsEvolutionTable {
    private const val CORONET = "Mt. Coronet in Diamond, Pearl and Platinum; not possible in HeartGold and SoulSilver"
    private const val MOSS_ROCK_GEN4 =
        "Moss Rock in Eterna Forest in Diamond, Pearl and Platinum; not possible in HeartGold and SoulSilver"
    private const val ICE_ROCK_GEN4 =
        "Ice Rock on Route 217 in Diamond, Pearl and Platinum; not possible in HeartGold and SoulSilver"

    private fun trade(from: Int, to: Int, item: String? = null) = NdsEvolution(
        from, to,
        if (item == null) NdsEvolutionTrigger.TRADE else NdsEvolutionTrigger.TRADE_HOLDING_ITEM,
        item ?: "Trade"
    )

    private fun swap(from: Int, to: Int, partner: String) =
        NdsEvolution(from, to, NdsEvolutionTrigger.TRADE, "Trade for a $partner")

    private fun holding(from: Int, to: Int, detail: String) =
        NdsEvolution(from, to, NdsEvolutionTrigger.LEVEL_HOLDING_ITEM, detail)

    private fun knowing(from: Int, to: Int, move: String) =
        NdsEvolution(from, to, NdsEvolutionTrigger.LEVEL_KNOWING_MOVE, move)

    private fun at(from: Int, to: Int, place: String) =
        NdsEvolution(from, to, NdsEvolutionTrigger.LEVEL_AT_LOCATION, place)

    val gen4: List<NdsEvolution> = listOf(
        // Trades
        trade(64, 65), // Kadabra -> Alakazam
        trade(67, 68), // Machoke -> Machamp
        trade(75, 76), // Graveler -> Golem
        trade(93, 94), // Haunter -> Gengar
        trade(61, 186, "King's Rock"), // Poliwhirl -> Politoed
        trade(79, 199, "King's Rock"), // Slowpoke -> Slowking
        trade(95, 208, "Metal Coat"), // Onix -> Steelix
        trade(123, 212, "Metal Coat"), // Scyther -> Scizor
        trade(117, 230, "Dragon Scale"), // Seadra -> Kingdra
        trade(137, 233, "Up-Grade"), // Porygon -> Porygon2
        trade(233, 474, "Dubious Disc"), // Porygon2 -> Porygon-Z
        trade(112, 464, "Protector"), // Rhydon -> Rhyperior
        trade(125, 466, "Electirizer"), // Electabuzz -> Electivire
        trade(126, 467, "Magmarizer"), // Magmar -> Magmortar
        trade(356, 477, "Reaper Cloth"), // Dusclops -> Dusknoir
        trade(366, 367, "Deep Sea Tooth"), // Clamperl -> Huntail
        trade(366, 368, "Deep Sea Scale"), // Clamperl -> Gorebyss
        // Items
        byItem(133, 134, "Water Stone"), // Eevee -> Vaporeon
        byItem(133, 135, "Thunder Stone"), // Eevee -> Jolteon
        byItem(133, 136, "Fire Stone"), // Eevee -> Flareon
        byItem(176, 468, "Shiny Stone"), // Togetic -> Togekiss
        byItem(315, 407, "Shiny Stone"), // Roselia -> Roserade
        byItem(198, 430, "Dusk Stone"), // Murkrow -> Honchkrow
        byItem(200, 429, "Dusk Stone"), // Misdreavus -> Mismagius
        byItem(281, 475, "Dawn Stone", "male only"), // Kirlia -> Gallade
        byItem(361, 478, "Dawn Stone", "female only"), // Snorunt -> Froslass
        // Level up while holding an item
        holding(207, 472, "Razor Fang, at night"), // Gligar -> Gliscor
        holding(215, 461, "Razor Claw, at night"), // Sneasel -> Weavile
        holding(440, 113, "Oval Stone, by day"), // Happiny -> Chansey
        // Level up while knowing a move
        knowing(108, 463, "Rollout"), // Lickitung -> Lickilicky
        knowing(114, 465, "Ancient Power"), // Tangela -> Tangrowth
        knowing(193, 469, "Ancient Power"), // Yanma -> Yanmega
        knowing(221, 473, "Ancient Power"), // Piloswine -> Mamoswine
        knowing(190, 424, "Double Hit"), // Aipom -> Ambipom
        knowing(438, 185, "Mimic"), // Bonsly -> Sudowoodo
        knowing(439, 122, "Mimic"), // Mime Jr. -> Mr. Mime
        // Level up in a place
        at(82, 462, CORONET), // Magneton -> Magnezone
        at(299, 476, CORONET), // Nosepass -> Probopass
        at(133, 470, MOSS_ROCK_GEN4), // Eevee -> Leafeon
        at(133, 471, ICE_ROCK_GEN4), // Eevee -> Glaceon
        // Friendship
        byFriendship(133, 196, "by day"), // Eevee -> Espeon
        byFriendship(133, 197, "at night"), // Eevee -> Umbreon
        byFriendship(406, 315, "by day"), // Budew -> Roselia
        byFriendship(433, 358, "at night"), // Chingling -> Chimecho
        byFriendship(447, 448, "by day"), // Riolu -> Lucario
        byFriendship(446, 143), // Munchlax -> Snorlax
        byFriendship(427, 428), // Buneary -> Lopunny
        byFriendship(175, 176), // Togepi -> Togetic
        byFriendship(113, 242), // Chansey -> Blissey
        byFriendship(42, 169), // Golbat -> Crobat
        // Other
        NdsEvolution(458, 226, NdsEvolutionTrigger.LEVEL_WITH_PARTY_MEMBER, "Remoraid in the party"), // Mantyke -> Mantine
        NdsEvolution(349, 350, NdsEvolutionTrigger.CONTEST_BEAUTY, "Beauty of 170 or more"), // Feebas -> Milotic
        // Sinnoh level-ups
        byLevel(387, 388, 18), byLevel(388, 389, 32), // Turtwig line
        byLevel(390, 391, 14), byLevel(391, 392, 36), // Chimchar line
        byLevel(393, 394, 16), byLevel(394, 395, 36), // Piplup line
        byLevel(396, 397, 14), byLevel(397, 398, 34), // Starly line
        byLevel(399, 400, 15), // Bidoof -> Bibarel
        byLevel(401, 402, 10), // Kricketot -> Kricketune
        byLevel(403, 404, 15), byLevel(404, 405, 30), // Shinx line
        byLevel(408, 409, 30), // Cranidos -> Rampardos
        byLevel(410, 411, 30), // Shieldon -> Bastiodon
        byLevel(412, 413, 20, "female only"), // Burmy -> Wormadam
        byLevel(412, 414, 20, "male only"), // Burmy -> Mothim
        byLevel(415, 416, 21, "female only"), // Combee -> Vespiquen
        byLevel(418, 419, 26), // Buizel -> Floatzel
        byLevel(420, 421, 25), // Cherubi -> Cherrim
        byLevel(422, 423, 30), // Shellos -> Gastrodon
        byLevel(425, 426, 28), // Drifloon -> Drifblim
        byLevel(431, 432, 38), // Glameow -> Purugly
        byLevel(434, 435, 34), // Stunky -> Skuntank
        byLevel(436, 437, 33), // Bronzor -> Bronzong
        byLevel(443, 444, 24), byLevel(444, 445, 48), // Gible line
        byLevel(449, 450, 34), // Hippopotas -> Hippowdon
        byLevel(451, 452, 40), // Skorupi -> Drapion
        byLevel(453, 454, 37), // Croagunk -> Toxicroak
        byLevel(456, 457, 31), // Finneon -> Lumineon
        byLevel(459, 460, 40) // Snover -> Abomasnow
    )

    /** Gen 4 methods that a Gen 5 game performs differently. */
    private val movedInGen5 = listOf(
        at(82, 462, "Chargestone Cave"),
        at(299, 476, "Chargestone Cave"),
        at(133, 470, "Moss Rock in Pinwheel Forest"),
        at(133, 471, "Ice Rock in Twist Mountain"),
        // Gen 5 has no way to raise Beauty, but a Feebas that arrives with enough of it still evolves.
        NdsEvolution(
            349, 350, NdsEvolutionTrigger.CONTEST_BEAUTY, "Beauty of 170 or more, raised in Gen 4 before transfer"
        )
    )

    private val newInGen5 = listOf(
        trade(349, 350, "Prism Scale"), // Feebas -> Milotic, besides Beauty
        byLevel(495, 496, 17), byLevel(496, 497, 36), // Snivy line
        byLevel(498, 499, 17), byLevel(499, 500, 36), // Tepig line
        byLevel(501, 502, 17), byLevel(502, 503, 36), // Oshawott line
        byLevel(504, 505, 20), // Patrat -> Watchog
        byLevel(506, 507, 16), byLevel(507, 508, 32), // Lillipup line
        byLevel(509, 510, 20), // Purrloin -> Liepard
        byItem(511, 512, "Leaf Stone"), // Pansage -> Simisage
        byItem(513, 514, "Fire Stone"), // Pansear -> Simisear
        byItem(515, 516, "Water Stone"), // Panpour -> Simipour
        byItem(517, 518, "Moon Stone"), // Munna -> Musharna
        byLevel(519, 520, 21), byLevel(520, 521, 32), // Pidove line
        byLevel(522, 523, 27), // Blitzle -> Zebstrika
        byLevel(524, 525, 25), trade(525, 526), // Roggenrola -> Boldore -> Gigalith
        byFriendship(527, 528), // Woobat -> Swoobat
        byLevel(529, 530, 31), // Drilbur -> Excadrill
        byLevel(532, 533, 25), trade(533, 534), // Timburr -> Gurdurr -> Conkeldurr
        byLevel(535, 536, 25), byLevel(536, 537, 36), // Tympole line
        byLevel(540, 541, 20), byFriendship(541, 542), // Sewaddle -> Swadloon -> Leavanny
        byLevel(543, 544, 22), byLevel(544, 545, 30), // Venipede line
        byItem(546, 547, "Sun Stone"), // Cottonee -> Whimsicott
        byItem(548, 549, "Sun Stone"), // Petilil -> Lilligant
        byLevel(551, 552, 29), byLevel(552, 553, 40), // Sandile line
        byLevel(554, 555, 35), // Darumaka -> Darmanitan
        byLevel(557, 558, 34), // Dwebble -> Crustle
        byLevel(559, 560, 39), // Scraggy -> Scrafty
        byLevel(562, 563, 34), // Yamask -> Cofagrigus
        byLevel(564, 565, 37), // Tirtouga -> Carracosta
        byLevel(566, 567, 37), // Archen -> Archeops
        byLevel(568, 569, 36), // Trubbish -> Garbodor
        byLevel(570, 571, 30), // Zorua -> Zoroark
        byItem(572, 573, "Shiny Stone"), // Minccino -> Cinccino
        byLevel(574, 575, 32), byLevel(575, 576, 41), // Gothita line
        byLevel(577, 578, 32), byLevel(578, 579, 41), // Solosis line
        byLevel(580, 581, 35), // Ducklett -> Swanna
        byLevel(582, 583, 35), byLevel(583, 584, 47), // Vanillite line
        byLevel(585, 586, 34), // Deerling -> Sawsbuck
        swap(588, 589, "Shelmet"), // Karrablast -> Escavalier
        byLevel(590, 591, 39), // Foongus -> Amoonguss
        byLevel(592, 593, 40), // Frillish -> Jellicent
        byLevel(595, 596, 36), // Joltik -> Galvantula
        byLevel(597, 598, 40), // Ferroseed -> Ferrothorn
        byLevel(599, 600, 38), byLevel(600, 601, 49), // Klink line
        byLevel(602, 603, 39), byItem(603, 604, "Thunder Stone"), // Tynamo -> Eelektrik -> Eelektross
        byLevel(605, 606, 42), // Elgyem -> Beheeyem
        byLevel(607, 608, 41), byItem(608, 609, "Dusk Stone"), // Litwick -> Lampent -> Chandelure
        byLevel(610, 611, 38), byLevel(611, 612, 48), // Axew line
        byLevel(613, 614, 37), // Cubchoo -> Beartic
        swap(616, 617, "Karrablast"), // Shelmet -> Accelgor
        byLevel(619, 620, 50), // Mienfoo -> Mienshao
        byLevel(622, 623, 43), // Golett -> Golurk
        byLevel(624, 625, 52), // Pawniard -> Bisharp
        byLevel(627, 628, 54), // Rufflet -> Braviary
        byLevel(629, 630, 54), // Vullaby -> Mandibuzz
        byLevel(633, 634, 50), byLevel(634, 635, 64), // Deino line
        byLevel(636, 637, 59) // Larvesta -> Volcarona
    )

    val gen5: List<NdsEvolution> =
        gen4.map { old -> movedInGen5.find { it.fromId == old.fromId && it.toId == old.toId } ?: old } + newInGen5

    /** Empty for a generation other than 4 or 5. */
    fun forGeneration(generation: Int): List<NdsEvolution> = when (generation) {
        4 -> gen4
        5 -> gen5
        else -> emptyList()
    }

    /** Every listed way [speciesId] evolves in the retail games of [generation]. */
    fun evolutionsFrom(generation: Int, speciesId: Int): List<NdsEvolution> =
        forGeneration(generation).filter { it.fromId == speciesId }
}
