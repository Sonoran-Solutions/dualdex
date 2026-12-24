package com.dualdex.system

/** Emulated systems DualDex can describe. [id] is a stable lowercase key safe to persist. */
enum class SystemId(val id: String) {
    GBA("gba"),
    GB("gb"),
    GBC("gbc"),
    NDS("nds")
}
