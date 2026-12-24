package com.dualdex.pokemon

import com.dualdex.pokemon.gen12.Gen1DataPack
import com.dualdex.pokemon.gen12.Gen2DataPack

/** The Game Boy / Game Boy Color pack registered under [packId], or null if it is not a Gen 1/2 id. */
internal fun gen12DataPackOrNull(packId: String?): GameDataPack? = when (packId?.lowercase()) {
    Gen1DataPack.id -> Gen1DataPack
    Gen2DataPack.id -> Gen2DataPack
    else -> null
}
