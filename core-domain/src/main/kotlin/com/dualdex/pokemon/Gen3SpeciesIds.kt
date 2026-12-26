package com.dualdex.pokemon

object Gen3SpeciesIds {
    /**
     * Canonical vanilla Gen 3 (`pokeemerald` / `pokefirered` `gSpeciesToNationalPokedexNum`)
     * Hoenn internal species row (`277..411`) -> National Dex (`252..386`) ordering.
     * Rows `1..251` are identity-mapped; rows `252..276` are empty `?` slots and intentionally unmapped.
     */
    private val GEN3_HOENN_INTERNAL_TO_NATIONAL_DEX: IntArray = intArrayOf(
        /* 277 */ 252, 253, 254, 255, 256, 257, 258, 259, 260, 261, 262,
        /* 288 */ 263, 264, 265, 266, 267, 268, 269, 270, 271, 272, 273, 274, 275, 290, 291, 292,
        /* 304 */ 276, 277, 285, 286, 327, 278, 279, 283, 284, 320, 321, 300, 301, 352, 343, 344,
        /* 320 */ 299, 324, 302, 339, 340, 370, 341, 342, 349, 350, 318, 319, 328, 329, 330, 296,
        /* 336 */ 297, 309, 310, 322, 323, 363, 364, 365, 331, 332, 361, 362, 337, 338, 298, 325,
        /* 352 */ 326, 311, 312, 303, 307, 308, 333, 334, 360, 355, 356, 315, 287, 288, 289, 316,
        /* 368 */ 317, 357, 293, 294, 295, 366, 367, 368, 359, 353, 354, 336, 335, 369, 304, 305,
        /* 384 */ 306, 351, 313, 314, 345, 346, 347, 348, 280, 281, 282, 371, 372, 373, 374, 375,
        /* 400 */ 376, 377, 378, 379, 382, 383, 384, 380, 381, 385, 386, 358
    )

    /** Canonical vanilla Gen 3 internal species row ID (`1..251`, `277..411`) -> National Dex (`1..386`). */
    val internalToNationalDex: Map<Int, Int> = buildMap(386) {
        for (id in 1..251) put(id, id)
        for (i in GEN3_HOENN_INTERNAL_TO_NATIONAL_DEX.indices) {
            put(277 + i, GEN3_HOENN_INTERNAL_TO_NATIONAL_DEX[i])
        }
    }
}
