package com.dualdex.pokemon.nds

/** Formes that are separate species to the calculator, by National Dex number and in-game form index. */
object NdsFormes {
    private val FORMES: Map<Int, List<String>> = mapOf(
        386 to listOf("Deoxys-Attack", "Deoxys-Defense", "Deoxys-Speed"),
        413 to listOf("Wormadam-Sandy", "Wormadam-Trash"),
        479 to listOf("Rotom-Heat", "Rotom-Wash", "Rotom-Frost", "Rotom-Fan", "Rotom-Mow"),
        487 to listOf("Giratina-Origin"),
        492 to listOf("Shaymin-Sky"),
        550 to listOf("Basculin-Blue-Striped"),
        555 to listOf("Darmanitan-Zen"),
        641 to listOf("Tornadus-Therian"),
        642 to listOf("Thundurus-Therian"),
        645 to listOf("Landorus-Therian"),
        646 to listOf("Kyurem-White", "Kyurem-Black"),
        647 to listOf("Keldeo-Resolute"),
        648 to listOf("Meloetta-Pirouette")
    )

    /**
     * Species that keep their name in every form. Unown, Burmy, Cherrim, Shellos, Gastrodon, Deerling and
     * Sawsbuck differ in looks only; the types of Castform, Arceus and Genesect's move follow from the
     * weather or the held item.
     */
    private val SAME_NAME = setOf(201, 351, 412, 421, 422, 423, 493, 585, 586, 649)

    fun formes(speciesId: Int): List<String> = FORMES[speciesId].orEmpty()

    /** The calculator's name for [speciesId] in form [form], or null when that form is not known. */
    fun name(pack: NdsDataPack, speciesId: Int, form: Int): String? {
        val species = pack.getSpecies(speciesId) ?: return null
        return if (form == 0 || speciesId in SAME_NAME) species.name else formes(speciesId).getOrNull(form - 1)
    }

    /** National Dex number of a base or forme name in [pack], or null. */
    fun speciesId(pack: NdsDataPack, name: String): Int? {
        val wanted = name.trim()
        pack.getSpeciesByName(wanted)?.let { return it.id }
        return FORMES.entries.firstOrNull { (id, names) ->
            pack.getSpecies(id) != null && names.any { it.equals(wanted, ignoreCase = true) }
        }?.key
    }
}
