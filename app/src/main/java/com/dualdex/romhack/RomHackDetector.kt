package com.dualdex.romhack

import com.dualdex.system.SystemDescriptor
import com.dualdex.system.SystemId
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

enum class ProfileMatchMethod {
    EXACT_SHA256,
    FILENAME_KEYWORD,
    HEADER_TITLE,
    BASE_GAME_FALLBACK,
    DEFAULT_FALLBACK
}

object RomHackDetector {

    /** Size of a retail FireRed/LeafGreen/Emerald cartridge image (16 MiB). */
    const val RETAIL_ROM_SIZE: Long = 16L * 1024 * 1024

    /**
     * Structural inspection of a ROM that decides the runtime compatibility status.
     *
     * Only an exact SHA-256 match against a supported profile whose verification flags are set can
     * produce [RomCompatibilityStatus.VERIFIED]. Filename, header title, and base-game heuristics
     * can recognize a ROM ([RomCompatibilityStatus.RECOGNIZED_UNVERIFIED]) but never grant the same
     * trust: memory layouts differ between builds of the same hack, so bytes are the only evidence
     * DualDex accepts. Anything else is [RomCompatibilityStatus.UNSUPPORTED] and is never mapped
     * onto a FireRed profile.
     *
     * Filename, header and base-game heuristics may select a `vanilla_*` profile only for a retail-size
     * ([RETAIL_ROM_SIZE]) image: an expanded BPRE/BPEE ROM is a hack built on that base game, so it
     * is recognized without a profile rather than presented as the vanilla game.
     *
     * Every match, including an exact hash, is restricted to [system] (GB and GBC share candidates).
     * By default the system follows the file extension, and is GBA when that names none.
     */
    fun detectCompatibility(
        romFile: File,
        profiles: List<RomHackProfile>,
        preferredTitle: String? = null,
        system: SystemId = systemForFileName(romFile.name)
    ): RomCompatibility {
        if (!romFile.exists()) {
            return RomCompatibility.unsupported(
                sha256 = "",
                reason = "ROM file does not exist"
            )
        }

        val headerBytes = ByteArray(192)
        var sha256 = ""
        try {
            FileInputStream(romFile).use { fis ->
                var offset = 0
                while (offset < headerBytes.size) {
                    val read = fis.read(headerBytes, offset, headerBytes.size - offset)
                    if (read == -1) break
                    offset += read
                }
            }
            sha256 = calculateSha256(romFile)
        } catch (e: Exception) {
            e.printStackTrace()
        }

        return detectCompatibilityFromBytes(
            headerBytes,
            sha256,
            profiles,
            preferredTitle ?: romFile.name,
            romLength = romFile.length(),
            system = system
        )
    }

    /**
     * [romLength] is the real size of the whole ROM in bytes, as reported by its storage; null
     * means unknown and is treated as not retail-size (no vanilla profile by header or base game).
     *
     * [headerBytes] is the start of the cartridge image: a GBA header, or an NDS header for [system] NDS.
     */
    fun detectCompatibilityFromBytes(
        headerBytes: ByteArray,
        sha256: String = "",
        profiles: List<RomHackProfile>,
        fileName: String = "",
        romLength: Long? = null,
        system: SystemId = systemForFileName(fileName)
    ): RomCompatibility {
        val candidates = profiles.filter { describesSystem(it, system) }
        val retailSize = romLength == RETAIL_ROM_SIZE

        // Extract 12-byte ROM title at offset 0xA0 (160)
        val titleStr = if (headerBytes.size >= 172) {
            val titleBytes = headerBytes.sliceArray(160 until 172)
            String(titleBytes, Charsets.US_ASCII).trim().replace("\u0000", "")
        } else ""

        // Extract 4-byte Game Code at offset 0xAC (172)
        val codeStr = if (headerBytes.size >= 176) {
            val codeBytes = headerBytes.sliceArray(172 until 176)
            String(codeBytes, Charsets.US_ASCII).trim().replace("\u0000", "")
        } else ""

        // 1. Exact SHA-256 is the only path to VERIFIED.
        if (sha256.isNotBlank()) {
            val lowerHash = sha256.lowercase()
            val exact = candidates.firstOrNull { it.sha256Hashes.any { h -> h.equals(lowerHash, ignoreCase = true) } }
            if (exact != null) {
                return if (exact.isVerified && exact.memoryLayoutVerified) {
                    RomCompatibility.verified(exact, sha256)
                } else {
                    RomCompatibility.recognizedUnverified(
                        profile = exact,
                        sha256 = sha256,
                        matchMethod = ProfileMatchMethod.EXACT_SHA256,
                        reason = "Exact SHA-256 matched ${exact.id}, but its verification flags are incomplete"
                    )
                }
            }
        }

        if (system == SystemId.NDS) return detectNds(headerBytes, sha256, candidates, fileName)

        // 2. Filename / preferred title keywords (e.g. "Heart and Soul", "Ghost Grey").
        //    Recognition only: an unknown build of a known hack must not inherit its layout trust.
        //    Steps 2-4 never present a non-retail-size ROM as a vanilla game.
        if (fileName.isNotBlank()) {
            for (p in candidates) {
                if (!retailSize && isVanillaProfile(p)) continue
                val matches = p.headerTitles.any { ht -> keywordMatches(fileName, ht) } ||
                    (p.name.isNotBlank() && keywordMatches(fileName, p.name))
                if (matches) {
                    return RomCompatibility.recognizedUnverified(
                        profile = p,
                        sha256 = sha256,
                        matchMethod = ProfileMatchMethod.FILENAME_KEYWORD,
                        reason = "Filename suggests ${p.id}, but the exact ROM bytes are not verified"
                    )
                }
            }
        }

        // Steps 3-4 interpret the GBA cartridge header; those offsets hold code in a Game Boy ROM.
        if (system != SystemId.GBA) return RomCompatibility.unsupported(sha256 = sha256)

        // 3. Header titles embedded in the ROM header. The 4-byte game code is deliberately not
        //    compared here: every FireRed hack ships as BPRE, so a code says only "FireRed-based"
        //    (step 4), never which hack.
        for (p in candidates) {
            if (!retailSize && isVanillaProfile(p)) continue
            if (p.headerTitles.any { ht -> keywordMatches(titleStr, ht) }) {
                return RomCompatibility.recognizedUnverified(
                    profile = p,
                    sha256 = sha256,
                    matchMethod = ProfileMatchMethod.HEADER_TITLE,
                    reason = "ROM header suggests ${p.id}, but the exact ROM bytes are not verified"
                )
            }
        }

        // 4. Base-game identification. This states which base game the ROM appears to be derived
        //    from; it never selects a hack profile and never unlocks a memory layout.
        val baseGameProfile = when {
            codeStr.startsWith("BPR") || titleStr.contains("FIRE", ignoreCase = true) ->
                candidates.firstOrNull { it.id == "vanilla_firered" }
            codeStr.startsWith("BPG") || titleStr.contains("LEAF", ignoreCase = true) ->
                candidates.firstOrNull { it.id == "vanilla_leafgreen" }
            codeStr.startsWith("BPE") || titleStr.contains("EMER", ignoreCase = true) ->
                candidates.firstOrNull { it.id == "vanilla_emerald" }
            codeStr.startsWith("AXV") || titleStr.contains("RUBY", ignoreCase = true) ->
                candidates.firstOrNull { it.id == "vanilla_ruby" }
            codeStr.startsWith("AXP") || titleStr.contains("SAPP", ignoreCase = true) ->
                candidates.firstOrNull { it.id == "vanilla_sapphire" }
            else -> null
        }
        if (baseGameProfile != null && !retailSize) {
            // An expanded image of a base game is a hack of it: no hack profile, no vanilla layout.
            return RomCompatibility.recognizedUnverified(
                profile = null,
                sha256 = sha256,
                matchMethod = ProfileMatchMethod.BASE_GAME_FALLBACK,
                reason = "ROM header matches the ${baseGameProfile.baseGame} base game, but the ROM is not " +
                    "retail-size (${romLength ?: "unknown"} bytes); treated as a ${baseGameProfile.baseGame}-based hack with no profile",
                baseGameProfileName = baseGameProfile.name
            )
        }
        if (baseGameProfile != null) {
            return RomCompatibility.recognizedUnverified(
                profile = baseGameProfile,
                sha256 = sha256,
                matchMethod = ProfileMatchMethod.BASE_GAME_FALLBACK,
                reason = "ROM header matches the ${baseGameProfile.baseGame} base game, but the exact ROM bytes are not verified"
            )
        }

        // 5. Nothing trustworthy. Never substitute the first loaded profile or a FireRed default.
        return RomCompatibility.unsupported(
            sha256 = sha256,
            matchMethod = ProfileMatchMethod.DEFAULT_FALLBACK
        )
    }

    /**
     * NDS recognition below an exact hash. The game code at header offset 0x0C names the retail game,
     * and hacks keep it, so the code selects the candidates and only the file name can say which hack.
     * A code no profile lists (another region or game) is unsupported whatever the file is called.
     */
    private fun detectNds(
        headerBytes: ByteArray,
        sha256: String,
        candidates: List<RomHackProfile>,
        fileName: String
    ): RomCompatibility {
        val code = if (headerBytes.size >= 0x10) String(headerBytes, 0x0C, 4, Charsets.US_ASCII) else ""
        val sameCode = candidates.filter { code in it.gameCodes }
        val hack = sameCode.firstOrNull { p -> p.headerTitles.any { keywordMatches(fileName, it) } }
        if (hack != null) {
            return RomCompatibility.recognizedUnverified(
                profile = hack,
                sha256 = sha256,
                matchMethod = ProfileMatchMethod.FILENAME_KEYWORD,
                reason = "Game code $code and the filename suggest ${hack.id}, but the exact ROM bytes are not verified"
            )
        }
        // Only retail profiles list no hack keywords.
        val retail = sameCode.firstOrNull { it.headerTitles.isEmpty() }
            ?: return RomCompatibility.unsupported(
                sha256 = sha256,
                matchMethod = ProfileMatchMethod.DEFAULT_FALLBACK
            )
        return RomCompatibility.recognizedUnverified(
            profile = retail,
            sha256 = sha256,
            matchMethod = ProfileMatchMethod.BASE_GAME_FALLBACK,
            reason = "Game code $code is ${retail.baseGame}, but the exact ROM bytes are not verified; " +
                "a hack of it carries the same code"
        )
    }

    private fun systemForFileName(fileName: String): SystemId =
        SystemDescriptor.fromFilename(fileName)?.id ?: SystemId.GBA

    /** GB and GBC are one family because dual-mode cartridges are dumped under either extension. */
    private fun describesSystem(p: RomHackProfile, system: SystemId): Boolean {
        return when (system) {
            SystemId.GB, SystemId.GBC -> p.system == SystemId.GB || p.system == SystemId.GBC
            else -> p.system == system
        }
    }

    internal fun isVanillaProfile(p: RomHackProfile): Boolean = p.id.startsWith("vanilla_")

    private val GAME_CODE = Regex("^[AB][A-Z0-9]{2}[A-Z]$")
    private const val MIN_SUBSTRING_KEYWORD = 6

    /**
     * Recognition keyword match, deliberately stricter than a substring test: game codes never
     * match (they identify the base game only), short keywords must equal a whole word
     * ("HNS" in "Pokemon HnS 2.0.5", not "pHNSx"), and only keywords of
     * [MIN_SUBSTRING_KEYWORD]+ alphanumerics may match inside a run-together name.
     */
    internal fun keywordMatches(text: String, keyword: String): Boolean {
        if (GAME_CODE.matches(keyword.trim())) return false
        val k = keyword.lowercase().replace("&", "and").filter { it.isLetterOrDigit() }
        if (k.isEmpty()) return false
        val lower = text.lowercase()
        if (lower.split(Regex("[^a-z0-9]+")).any { it == k }) return true
        val squashed = lower.replace("&", "and").filter { it.isLetterOrDigit() }
        return k.length >= MIN_SUBSTRING_KEYWORD && squashed.contains(k)
    }

    /**
     * Presentation-only convenience for callers that just need a display identity.
     *
     * Returns [RomHackProfile.UNSUPPORTED] for unknown ROMs. Callers that gate memory access must
     * use [detectCompatibility] and [RomCompatibility.mayReadLiveMemory] instead.
     */
    fun detectProfile(romFile: File, profiles: List<RomHackProfile>, preferredTitle: String? = null): RomHackProfile {
        return detectCompatibility(romFile, profiles, preferredTitle).profile
    }

    @Deprecated("Use detectCompatibility; compatibility status, not a profile, is the trust decision")
    fun detectProfileWithConfidence(
        romFile: File,
        profiles: List<RomHackProfile>,
        preferredTitle: String? = null
    ): RomCompatibility = detectCompatibility(romFile, profiles, preferredTitle)

    @Deprecated("Use detectCompatibilityFromBytes; compatibility status, not a profile, is the trust decision")
    fun detectProfileFromBytes(
        headerBytes: ByteArray,
        sha256: String = "",
        profiles: List<RomHackProfile>,
        fileName: String = "",
        romLength: Long? = null
    ): RomHackProfile {
        return detectCompatibilityFromBytes(headerBytes, sha256, profiles, fileName, romLength).profile
    }

    @Deprecated("Use detectCompatibilityFromBytes; compatibility status, not a profile, is the trust decision")
    fun detectProfileFromBytesWithConfidence(
        headerBytes: ByteArray,
        sha256: String = "",
        profiles: List<RomHackProfile>,
        fileName: String = "",
        romLength: Long? = null
    ): RomCompatibility = detectCompatibilityFromBytes(headerBytes, sha256, profiles, fileName, romLength)

    fun calculateSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { fis ->
            val buffer = ByteArray(8192)
            var bytesRead: Int
            while (fis.read(buffer).also { bytesRead = it } != -1) {
                digest.update(buffer, 0, bytesRead)
            }
        }
        val hashBytes = digest.digest()
        return hashBytes.joinToString("") { "%02x".format(it) }
    }
}
