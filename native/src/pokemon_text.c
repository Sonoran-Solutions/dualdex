#include "pokemon_text.h"
#include <string.h>

#include "pokemon_text_tables_gen.h"

size_t pokemon_decode_string_with(const PokemonTextEncoding* encoding, const uint8_t* src, size_t src_len,
                                  char* dst, size_t dst_size) {
    if (!encoding || !src || !dst || dst_size == 0) return 0;

    size_t out_idx = 0;
    for (size_t i = 0; i < src_len; i++) {
        const char* glyph = encoding->glyph[src[i]];
        if (!glyph) break; // terminator

        // Room for the longest glyph (4 bytes, enforced by the generator) plus the NUL.
        if (out_idx + 4 >= dst_size) break;
        const size_t length = strlen(glyph);
        memcpy(dst + out_idx, glyph, length);
        out_idx += length;
    }

    dst[out_idx] = '\0';
    return out_idx;
}

size_t pokemon_decode_string(const uint8_t* src, size_t src_len, char* dst, size_t dst_size) {
    return pokemon_decode_string_with(&POKEMON_TEXT_GEN3_LATIN, src, src_len, dst, dst_size);
}
