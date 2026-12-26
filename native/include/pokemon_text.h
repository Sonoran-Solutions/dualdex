#ifndef DUALDEX_POKEMON_TEXT_H
#define DUALDEX_POKEMON_TEXT_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/**
 * One in-game character set: a UTF-8 glyph (at most 4 bytes) per byte value, NULL for the
 * terminator. Generated from gamedata/encodings/<id>.json into native/src/pokemon_text_tables_gen.h.
 */
typedef struct {
    const char* glyph[256];
} PokemonTextEncoding;

extern const PokemonTextEncoding POKEMON_TEXT_GEN3_LATIN;

/** pokemon_decode_string() with an explicit character set. */
size_t pokemon_decode_string_with(const PokemonTextEncoding* encoding, const uint8_t* src, size_t src_len,
                                  char* dst, size_t dst_size);

/**
 * Decode Gen 3 character encoded string to null-terminated UTF-8 (POKEMON_TEXT_GEN3_LATIN).
 *
 * @param src Pointer to raw Gen 3 bytes
 * @param src_len Maximum length of src buffer
 * @param dst Destination buffer for UTF-8 string
 * @param dst_size Size of destination buffer
 * @return Number of characters written (excluding null terminator)
 */
size_t pokemon_decode_string(const uint8_t* src, size_t src_len, char* dst, size_t dst_size);

#ifdef __cplusplus
}
#endif

#endif // DUALDEX_POKEMON_TEXT_H
