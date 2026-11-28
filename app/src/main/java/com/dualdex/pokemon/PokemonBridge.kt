package com.dualdex.pokemon

import com.dualdex.emulator.LibretroHost

object PokemonBridge {
    init {
        try {
            System.loadLibrary("dualdex_native")
        } catch (_: UnsatisfiedLinkError) {
            // Expected in host JVM unit tests where dualdex_native is built for Android targets.
        }
    }

    /**
     * Detect game from a 16-character ROM header title.
     */
    external fun detectGame(romTitle: String): Int

    /**
     * Parse a single raw 100-byte Pokemon memory block into ParsedPokemon.
     */
    external fun parsePokemon(rawBytes: ByteArray, isPartyMon: Boolean): ParsedPokemon?

    /**
     * Read the entire player party (up to 6 Pokemon) from a 256KB EWRAM buffer.
     *
     * Returns `null` on read, validation, or JNI conversion failure (fail-closed) and an empty
     * array (`size == 0`) for a valid 0-member party.
     */
    external fun readPlayerParty(ewramBytes: ByteArray, gameId: Int): Array<ParsedPokemon>?

    /**
     * Read the active enemy/opponent party from EWRAM during battle.
     *
     * Returns `null` on read, unsupported-layout, validation, or JNI conversion failure
     * (fail-closed) and an empty array (`size == 0`) for a valid 0-member party.
     */
    external fun readEnemyParty(ewramBytes: ByteArray, gameId: Int): Array<ParsedPokemon>?

    internal fun readPcBoxFromCore(gameId: Int, boxIndex: Int): PcBoxSnapshot {
        val metadata = IntArray(PcBoxSnapshot.NATIVE_METADATA_WORDS).apply { this[0] = 1 }
        val mons = LibretroHost.nativeReadPcBoxFromCore(gameId, boxIndex, metadata)
        return PcBoxSnapshot.fromNative(metadata, mons)
    }

    /**
     * Read the verified live Pokédex seen/caught bitfields from the running Libretro core.
     * Callers must hold the core lock and verify runtime ROM trust. Returns null when unavailable.
     */
    external fun nativeReadPokedex(gameId: Int): ByteArray?

    internal fun readPokedexFromCore(gameId: Int): PokedexSnapshot? =
        PokedexSnapshot.fromNativeBytes(nativeReadPokedex(gameId))

    /** Read the verified live Trainer Card from the running Libretro core (caller holds core lock). */
    external fun nativeReadTrainerCard(gameId: Int): ByteArray?

    internal fun readTrainerCardFromCore(gameId: Int): TrainerCardSnapshot? =
        TrainerCardSnapshot.fromNativeBytes(nativeReadTrainerCard(gameId))

    /** Read the verified live 5-pocket Bag from the running Libretro core (caller holds core lock). */
    external fun nativeReadBag(gameId: Int): ByteArray?

    internal fun readBagFromCore(gameId: Int): BagSnapshot? =
        BagSnapshot.fromNativeBytes(nativeReadBag(gameId))

    /**
     * Read the player's live map coordinates and location from EWRAM.
     */
    external fun readPlayerLocation(ewramBytes: ByteArray, gameId: Int): PlayerLocation?
}
