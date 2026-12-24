package com.dualdex.emulator

enum class ShaderFilter(val displayName: String, val description: String) {
    NEAREST("Pixel Perfect (Nearest)", "Raw 1:1 crisp GBA pixels with zero smoothing"),
    SHARP_BILINEAR("Sharp Bilinear", "Smooth pixel boundaries avoiding uneven scaling artifacts"),
    LCD_GRID("GBA LCD Grid", "Authentic Game Boy Advance TFT LCD subpixel matrix simulation"),
    CRT_SCANLINE("CRT Scanlines", "Classic retro monitor scanlines with subtle phosphors")
}

/**
 * Filters that imitate one console's screen. Separate from [ShaderFilter] because that enum is the
 * persisted, exhaustively matched settings list; see [EmulatorSurfaceView.setConsoleShader].
 */
enum class ConsoleShader(val displayName: String, val description: String) {
    DMG_GREEN("Game Boy Green", "Original Game Boy olive-green LCD with four shades and a faint pixel grid"),
    GBA_COLOR_CORRECT("GBA Color", "Softer, darker colors like an unlit Game Boy Advance screen"),
    GBC_LCD_GRID("GBC LCD Grid", "Game Boy Color blended colors with a red/green/blue subpixel grid")
}
