package com.dualdex.community

import com.dualdex.romhack.RomHackDetector
import java.text.Normalizer

/**
 * Which characters manifest text may contain, and when two names look the same.
 *
 * The tables are written out instead of asking [Character.getType] because the Unicode version
 * differs between Android releases, the JDK and Python. `validate_community_manifest.py` holds
 * identical copies of all six, and its tests compare them.
 */
internal object CommunityTextPolicy {

    /**
     * Accepted code point ranges: Latin, Greek, Cyrillic, Hebrew, Arabic, Devanagari, Thai, kana,
     * Hangul, CJK, common punctuation and emoji. Controls, formatting, fillers, joiners, variation
     * selectors, private use and everything unlisted are refused.
     */
    internal const val ALLOWED_TEXT = """
        0020-007E 00A1-00AC 00AE-017F 01A0-01A1 01AF-01B0 01CD-01DC 01E6-01E7 01EA-01EB 0200-021B 0300-0331
        0386 0388-038A 038C 038E-03A1 03A3-03CE 0400-045F 0490-0493 049A-049B 04A2-04A3 04AE-04B1 04BA-04BB
        04D0-04E9 05B0-05BD 05BF 05C1-05C2 05D0-05EA 05F3-05F4 060C 061B 061F-063A 0640-0652 0660-066A
        0670-06D3 06D5 06F0-06F9 0900-097F 0E01-0E3A 0E3F-0E5B 1E00-1E99 1E9E 1EA0-1EF9 2010-2015 2018-2022
        2026 2030 2032-2033 2039-203C 2047-2049 20A0-20BF 2116 2122 2139 2160-216B 2170-217B 2190-21FF 2212
        221E 2248 2260 2264-2265 231A-231B 23E9-23F3 23F8-23FA 2460-24EA 25A0-27BF 2B05-2B07 2B1B-2B1C 2B50
        2B55 3001-3020 3030 3041-3096 3099-30FF 3105-312F 3131-3163 3165-318E 31F0-31FF 3400-4DB5 4E00-9FEF
        AC00-D7A3 F900-FA6D FF01-FF9F FFE0-FFE6 1F1E6-1F1FF 1F300-1F64F 1F680-1F6D4 1F90D-1F945 1F947-1F970
        20000-2A6D6
    """

    /** The accepted marks that draw nothing without a base character. */
    internal const val COMBINING_MARKS = """
        0300-0331 05B0-05BD 05BF 05C1-05C2 064B-0652 0670 0900-0903 093A-093C 093E-094F 0951-0957 0962-0963
        0E31 0E34-0E3A 0E47-0E4E 3099-309A
    """

    /** `letter:code points` that are easily read as that ASCII letter, after compatibility folding. */
    internal const val CONFUSABLES = """
        a:0410,0430,04D8,04D9,0391,03B1,039B,0040 b:0412,0432,042A,044A,042C,044C,0392,03B2,00DF,1E9E
        c:0421,0441,03C2,00A2 d:0110,0111,00D0,00F0 e:0415,0435,0404,0454,042D,044D,0395,03B5,03A3,20AC
        f:0492,0493 h:041D,043D,04A2,04A3,04BA,04BB,040B,045B,0402,0452,0126,0127,0397
        i:0406,0456,0399,03B9,0131 j:0408,0458 k:041A,043A,049A,049B,039A,03BA,0138
        l:0141,0142,007C,05D5,05DF,0627,0661,1175,00A3 m:041C,043C,039C
        n:041F,043F,0418,0438,039D,03B7,014A,014B,03C0
        o:041E,043E,04E8,04E9,039F,03BF,03C3,03B8,0398,00F8,00D8,25CB,25CF,25CE,25EF,2B55,3007,0E50,05E1,0647,0665,0966,110B
        p:0420,0440,03A1,03C1,00FE,00DE r:0413,0433,042F,044F,0490,0491 s:0405,0455,0024
        t:0422,0442,03A4,03C4,0166,0167 u:03C5,03BC,040F,045F v:03BD w:0428,0448,0429,0449,03C9
        x:0425,0445,03A7,03C7 y:0423,0443,04AE,04AF,04B0,04B1,03A5,03B3,00A5 z:0396,03B6
    """

    /** Trademark, service, registered and copyright marks, which NFKD may spell out (`™` as `TM`). */
    internal const val DECORATIVE_MARKS = "2122 2120 00AE 00A9"

    /** Circled R and C, which can pass for `®` and `©` or for the letters themselves. */
    internal const val CIRCLED_MARKS = "24C7 24E1 24B8 24D2"

    /** Words of official titles, regions, languages, revisions, dump tags, formats and retail game codes. */
    internal const val GENERIC_WORDS = """
        pokemon version edition game boy advance color colour nintendo ds dsi switch online wii and red blue
        green yellow gold silver crystal ruby sapphire emerald fire leaf diamond pearl platinum heart soul
        black white usa us eur eu europe european jpn jp japan japanese nihongo world america american latin
        canada canadian mexico brazil brasil brazilian portugal portuguese portugues france french francais
        germany german deutsch deutschland austria switzerland spain spanish espana espanol castellano italy
        italian italia italiano uk england english british ireland netherlands dutch nederlands belgium
        sweden swedish svenska norway norwegian norsk denmark danish dansk finland finnish suomi scandinavia
        poland polish polski russia russian czech hungary hungarian greece greek turkey turkish israel
        hebrew arabic india indonesia thailand vietnam asia china chinese simplified traditional taiwan
        taiwanese hong kong hongkong korea korean australia australian new zealand north south east west
        central united states kingdom great britain mexican asian international global worldwide multilang
        region standard classic deluxe complete update updated remake remaster en fr de es it ja ko zh pt nl
        sv no da fi u j multi language languages translation translated retail official original rev reva
        revb revc revd revision ver v0 v1 v2 v3 v4 v5 v6 v7 v8 v9 0 1 2 3 4 5 6 7 8 9 alpha beta final demo
        proto prototype sample promo debug kiosk unl unlicensed bootleg pirate aftermarket homebrew virtual
        console rom roms romhack hack mod modded patch patched fix fixed clean trimmed untrimmed verified
        unverified dump good bad overdump intro nointro redump tosec goodtools goodgba goodgbx goodgbc
        goodgb goodnds gba agb gb sgb gbc cgb dmg gbx nds ndsi ntr bin zip rar 7z bpee bpej bped bpef bpei
        bpes bpre bprj bprd bprf bpri bprs bpge bpgj bpgd bpgf bpgi bpgs axve axvj axvd axvf axvi axvs axpe
        axpj axpd axpf axpi axps
        of the for in la el republic federation commonwealth democratic peoples people state union island
        islands africa african oceania americas indian scotland wales singapore malaysia philippines ukraine
        argentina chile colombia peru mandarin cantonese hindi thai pal ntsc ntscu ntscj
    """

    private val allowed = ranges(ALLOWED_TEXT)
    private val marks = ranges(COMBINING_MARKS)
    private val decorativeMarks = characters(DECORATIVE_MARKS)
    private val circledMarks = characters(CIRCLED_MARKS)
    private val genericWords = tokens(GENERIC_WORDS)
    private val confusables: Map<Char, Char> = tokens(CONFUSABLES).flatMap { group ->
        group.substring(2).split(',').map { it.toInt(16).toChar() to group[0] }
    }.toMap()

    private fun tokens(table: String): List<String> = table.trim().split(Regex("\\s+"))

    private fun characters(table: String): Set<Char> = tokens(table).map { it.toInt(16).toChar() }.toSet()

    private fun ranges(table: String): List<IntRange> = tokens(table).map { token ->
        token.substringBefore('-').toInt(16)..token.substringAfter('-').toInt(16)
    }

    fun isAllowed(codePoint: Int): Boolean = allowed.any { codePoint in it }

    /** True when [text], already limited to allowed characters, shows more than spaces and marks. */
    fun hasVisibleCharacter(text: String): Boolean =
        text.codePoints().anyMatch { cp -> cp != ' '.code && marks.none { cp in it } }

    /** Accent-folded lowercase ASCII alphanumerics, so "Pokémon Emerald" cannot pass as a new name. */
    fun squash(text: String): String = asciiAlphanumerics(fold(text))

    /**
     * [squash] after dropping decorative marks and replacing look-alikes, for names a player only sees.
     * Every character is replaced on its own, so the skeleton of a name is that of its parts joined.
     */
    fun skeleton(text: String): String {
        val replaced = fold(text.filterNot { it in decorativeMarks }).map { confusables[it] ?: it }.joinToString("")
        return asciiAlphanumerics(replaced)
            .replace('0', 'o').replace('1', 'l').replace('i', 'l')
            .replace("m", "rn").replace("w", "vv")
    }

    /**
     * True when a player could take [name] for [builtIn]. "Heart & Soul" imitates "Pokemon Heart & Soul"
     * as much as the full name does. Each circled mark may be a letter or decoration.
     */
    fun looksLike(builtIn: String, name: String): Boolean {
        val pokemon = skeleton("pokemon")
        val target = skeleton(builtIn).removePrefix(pokemon)
        return canSpell(name, target) || canSpell(name, pokemon + target)
    }

    /** True when some reading of the circled marks in [name] gives the skeleton [target]. */
    private fun canSpell(name: String, target: String): Boolean {
        var ends = setOf(0) // Lengths of target that the characters so far can spell.
        for (codePoint in name.codePoints().toArray()) {
            val character = String(Character.toChars(codePoint))
            val letters = skeleton(character)
            val next = ends.filter { target.startsWith(letters, it) }.map { it + letters.length }.toSet()
            ends = if (character[0] in circledMarks) ends + next else next
            if (ends.isEmpty()) return false
        }
        return target.length in ends
    }

    private fun fold(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKD).replace("&", "and")

    private fun asciiAlphanumerics(text: String): String =
        text.filter { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }.lowercase()

    /**
     * True when a [squash]ed keyword could match a file that is only named after an official game and
     * the usual tags, such as `Pokemon Emerald (USA, Europe) (Rev 1)`. Keywords long enough to match
     * inside a run-together name may also begin or end partway through a word.
     */
    fun isGenericKeyword(plain: String): Boolean {
        if (genericWords.any { plain in it }) return true
        val partial = plain.length >= RomHackDetector.MIN_SUBSTRING_KEYWORD
        val reachable = BooleanArray(plain.length + 1)
        reachable[0] = true
        for (i in plain.indices) {
            if (i > 0 && partial && genericWords.any { it.endsWith(plain.substring(0, i)) }) reachable[i] = true
            if (!reachable[i]) continue
            val rest = plain.substring(i)
            for (word in genericWords) {
                if (partial && word.startsWith(rest)) return true
                if (rest.startsWith(word)) reachable[i + word.length] = true
            }
        }
        return reachable[plain.length]
    }
}
