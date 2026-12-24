/* Clean-room Nintendo DS record cipher, text, and RAM access. See nds_crypto.h. */
#include "nds_crypto.h"

#include <string.h>

/* ---- main RAM access ----------------------------------------------------- */

bool nds_range_valid(uint32_t address, size_t length)
{
    return length != 0 && address >= NDS_MAIN_RAM_BASE && address < NDS_MAIN_RAM_END &&
           length <= (size_t)(NDS_MAIN_RAM_END - address);
}

bool nds_pointer_valid(uint32_t address)
{
    return (address & 3u) == 0 && nds_range_valid(address, 4);
}

uint16_t nds_le16(const uint8_t* p)
{
    return (uint16_t)(p[0] | ((uint16_t)p[1] << 8));
}

uint32_t nds_le32(const uint8_t* p)
{
    return (uint32_t)nds_le16(p) | ((uint32_t)nds_le16(p + 2) << 16);
}

bool nds_read_consistent(NdsMemoryReadFn read, void* user, uint32_t address, void* out,
                         size_t length)
{
    if (!out) {
        return false;
    }
    /* `length` describes the caller's buffer, so clearing it is safe even when
     * the address range itself is rejected. */
    memset(out, 0, length);
    if (!read || !nds_range_valid(address, length) || !read(user, address, out, length)) {
        memset(out, 0, length);
        return false;
    }
    uint8_t again[256];
    for (size_t done = 0; done < length;) {
        size_t chunk = length - done < sizeof(again) ? length - done : sizeof(again);
        if (!read(user, address + (uint32_t)done, again, chunk) ||
            memcmp((const uint8_t*)out + done, again, chunk) != 0) {
            memset(out, 0, length);
            return false;
        }
        done += chunk;
    }
    return true;
}

bool nds_read_u32(NdsMemoryReadFn read, void* user, uint32_t address, uint32_t* out)
{
    uint8_t raw[4];
    if (!out) {
        return false;
    }
    *out = 0;
    if (!nds_pointer_valid(address) ||
        !nds_read_consistent(read, user, address, raw, sizeof(raw))) {
        return false;
    }
    *out = nds_le32(raw);
    return true;
}

bool nds_read_pointer(NdsMemoryReadFn read, void* user, uint32_t address, uint32_t* out)
{
    if (!nds_read_u32(read, user, address, out)) {
        return false;
    }
    if (!nds_pointer_valid(*out)) {
        *out = 0;
        return false;
    }
    return true;
}

/* ---- Pokemon record cipher ----------------------------------------------- */

/* Stored block order for ((pid >> 13) & 31) % 24. */
static const char k_block_order[24][5] = {
    "ABCD", "ABDC", "ACBD", "ACDB", "ADBC", "ADCB", "BACD", "BADC",
    "BCAD", "BCDA", "BDAC", "BDCA", "CABD", "CADB", "CBAD", "CBDA",
    "CDAB", "CDBA", "DABC", "DACB", "DBAC", "DBCA", "DCAB", "DCBA",
};

bool nds_crypt_words(uint8_t* data, size_t length, uint32_t seed)
{
    if (!data || (length & 1u) != 0) {
        return false;
    }
    for (size_t i = 0; i < length; i += 2) {
        seed = seed * 0x41C64E6Du + 0x6073u;
        data[i] ^= (uint8_t)(seed >> 16);
        data[i + 1] ^= (uint8_t)(seed >> 24);
    }
    return true;
}

uint16_t nds_core_checksum(const uint8_t core[NDS_CORE_BYTES])
{
    uint32_t sum = 0;
    for (size_t i = 0; i < NDS_CORE_BYTES; i += 2) {
        sum += nds_le16(core + i);
    }
    return (uint16_t)sum;
}

bool nds_decrypt_core(const uint8_t* record, size_t length, uint8_t out[NDS_CORE_BYTES])
{
    if (!out) {
        return false;
    }
    memset(out, 0, NDS_CORE_BYTES);
    if (!record || length < NDS_BOX_RECORD_BYTES) {
        return false;
    }
    uint8_t stored[NDS_CORE_BYTES];
    uint16_t checksum = nds_le16(record + 0x06);
    memcpy(stored, record + NDS_CORE_OFFSET, sizeof(stored));
    nds_crypt_words(stored, sizeof(stored), checksum);
    if (nds_core_checksum(stored) != checksum) {
        return false;
    }
    const char* order = k_block_order[((nds_le32(record) >> 13) & 31u) % 24u];
    for (size_t i = 0; i < 4; i++) {
        memcpy(out + (size_t)(order[i] - 'A') * NDS_BLOCK_BYTES, stored + i * NDS_BLOCK_BYTES,
               NDS_BLOCK_BYTES);
    }
    return true;
}

/* ---- text ---------------------------------------------------------------- */

/* Gen 4 character code -> Unicode, 0x000..0x1EA (0 = unmapped). Codes above
 * this range are Hangul or text-engine commands and decode as '?'. */
static const uint16_t k_gen4_glyphs[] = {
    0x0000, 0x3000, 0x3041, 0x3042, 0x3043, 0x3044, 0x3045, 0x3046, 0x3047, 0x3048,
    0x3049, 0x304A, 0x304B, 0x304C, 0x304D, 0x304E, 0x304F, 0x3050, 0x3051, 0x3052,
    0x3053, 0x3054, 0x3055, 0x3056, 0x3057, 0x3058, 0x3059, 0x305A, 0x305B, 0x305C,
    0x305D, 0x305E, 0x305F, 0x3060, 0x3061, 0x3062, 0x3063, 0x3064, 0x3065, 0x3066,
    0x3067, 0x3068, 0x3069, 0x306A, 0x306B, 0x306C, 0x306D, 0x306E, 0x306F, 0x3070,
    0x3071, 0x3072, 0x3073, 0x3074, 0x3075, 0x3076, 0x3077, 0x3078, 0x3079, 0x307A,
    0x307B, 0x307C, 0x307D, 0x307E, 0x307F, 0x3080, 0x3081, 0x3082, 0x3083, 0x3084,
    0x3085, 0x3086, 0x3087, 0x3088, 0x3089, 0x308A, 0x308B, 0x308C, 0x308D, 0x308F,
    0x3092, 0x3093, 0x30A1, 0x30A2, 0x30A3, 0x30A4, 0x30A5, 0x30A6, 0x30A7, 0x30A8,
    0x30A9, 0x30AA, 0x30AB, 0x30AC, 0x30AD, 0x30AE, 0x30AF, 0x30B0, 0x30B1, 0x30B2,
    0x30B3, 0x30B4, 0x30B5, 0x30B6, 0x30B7, 0x30B8, 0x30B9, 0x30BA, 0x30BB, 0x30BC,
    0x30BD, 0x30BE, 0x30BF, 0x30C0, 0x30C1, 0x30C2, 0x30C3, 0x30C4, 0x30C5, 0x30C6,
    0x30C7, 0x30C8, 0x30C9, 0x30CA, 0x30CB, 0x30CC, 0x30CD, 0x30CE, 0x30CF, 0x30D0,
    0x30D1, 0x30D2, 0x30D3, 0x30D4, 0x30D5, 0x30D6, 0x30D7, 0x30D8, 0x30D9, 0x30DA,
    0x30DB, 0x30DC, 0x30DD, 0x30DE, 0x30DF, 0x30E0, 0x30E1, 0x30E2, 0x30E3, 0x30E4,
    0x30E5, 0x30E6, 0x30E7, 0x30E8, 0x30E9, 0x30EA, 0x30EB, 0x30EC, 0x30ED, 0x30EF,
    0x30F2, 0x30F3, 0xFF10, 0xFF11, 0xFF12, 0xFF13, 0xFF14, 0xFF15, 0xFF16, 0xFF17,
    0xFF18, 0xFF19, 0xFF21, 0xFF22, 0xFF23, 0xFF24, 0xFF25, 0xFF26, 0xFF27, 0xFF28,
    0xFF29, 0xFF2A, 0xFF2B, 0xFF2C, 0xFF2D, 0xFF2E, 0xFF2F, 0xFF30, 0xFF31, 0xFF32,
    0xFF33, 0xFF34, 0xFF35, 0xFF36, 0xFF37, 0xFF38, 0xFF39, 0xFF3A, 0xFF41, 0xFF42,
    0xFF43, 0xFF44, 0xFF45, 0xFF46, 0xFF47, 0xFF48, 0xFF49, 0xFF4A, 0xFF4B, 0xFF4C,
    0xFF4D, 0xFF4E, 0xFF4F, 0xFF50, 0xFF51, 0xFF52, 0xFF53, 0xFF54, 0xFF55, 0xFF56,
    0xFF57, 0xFF58, 0xFF59, 0xFF5A, 0x0000, 0xFF01, 0xFF1F, 0x3001, 0x3002, 0x22EF,
    0x30FB, 0xFF0F, 0x300C, 0x300D, 0x300E, 0x300F, 0xFF08, 0xFF09, 0x329A, 0x329B,
    0xFF0B, 0xFF0D, 0x2297, 0x2298, 0xFF1D, 0xFF5A, 0xFF1A, 0xFF1B, 0xFF0E, 0xFF0C,
    0x2664, 0x2667, 0x2661, 0x2662, 0x2606, 0x25CE, 0x25CB, 0x25A1, 0x25B3, 0x25C7,
    0xFF20, 0x266B, 0xFF05, 0x263C, 0x2614, 0x2630, 0x2744, 0x260B, 0x2654, 0x2655,
    0x260A, 0x21D7, 0x21D8, 0x263E, 0x00A5, 0x2648, 0x2649, 0x264A, 0x264B, 0x264C,
    0x264D, 0x264E, 0x264F, 0x2190, 0x2191, 0x2193, 0x2192, 0x2023, 0xFF06, 0x0030,
    0x0031, 0x0032, 0x0033, 0x0034, 0x0035, 0x0036, 0x0037, 0x0038, 0x0039, 0x0041,
    0x0042, 0x0043, 0x0044, 0x0045, 0x0046, 0x0047, 0x0048, 0x0049, 0x004A, 0x004B,
    0x004C, 0x004D, 0x004E, 0x004F, 0x0050, 0x0051, 0x0052, 0x0053, 0x0054, 0x0055,
    0x0056, 0x0057, 0x0058, 0x0059, 0x005A, 0x0061, 0x0062, 0x0063, 0x0064, 0x0065,
    0x0066, 0x0067, 0x0068, 0x0069, 0x006A, 0x006B, 0x006C, 0x006D, 0x006E, 0x006F,
    0x0070, 0x0071, 0x0072, 0x0073, 0x0074, 0x0075, 0x0076, 0x0077, 0x0078, 0x0079,
    0x007A, 0x00C0, 0x00C1, 0x00C2, 0x00C3, 0x00C4, 0x00C5, 0x00C6, 0x00C7, 0x00C8,
    0x00C9, 0x00CA, 0x00CB, 0x00CC, 0x00CD, 0x00CE, 0x00CF, 0x00D0, 0x00D1, 0x00D2,
    0x00D3, 0x00D4, 0x00D5, 0x00D6, 0x00D7, 0x00D8, 0x00D9, 0x00DA, 0x00DB, 0x00DC,
    0x00DD, 0x00DE, 0x00DF, 0x00E0, 0x00E1, 0x00E2, 0x00E3, 0x00E4, 0x00E5, 0x00E6,
    0x00E7, 0x00E8, 0x00E9, 0x00EA, 0x00EB, 0x00EC, 0x00ED, 0x00EE, 0x00EF, 0x00F0,
    0x00F1, 0x00F2, 0x00F3, 0x00F4, 0x00F5, 0x00F6, 0x00F7, 0x00F8, 0x00F9, 0x00FA,
    0x00FB, 0x00FC, 0x00FD, 0x00FE, 0x00FF, 0x0152, 0x0153, 0x015E, 0x015F, 0x00AA,
    0x00BA, 0x00B9, 0x00B2, 0x00B3, 0x0024, 0x00A1, 0x00BF, 0x0021, 0x003F, 0x002C,
    0x002E, 0x2026, 0x00B7, 0x002F, 0x2018, 0x2019, 0x201C, 0x201D, 0x201E, 0x300A,
    0x300B, 0x0028, 0x0029, 0x2642, 0x2640, 0x002B, 0x002D, 0x002A, 0x0023, 0x003D,
    0x0026, 0x007E, 0x003A, 0x003B, 0x2660, 0x2663, 0x2665, 0x2666, 0x2605, 0x25C9,
    0x25CF, 0x25A0, 0x25B2, 0x25C6, 0x0040, 0x266A, 0x0025, 0x2600, 0x2601, 0x2602,
    0x2603, 0x263A, 0x265A, 0x265B, 0x2639, 0x2197, 0x2198, 0x263D, 0x0020, 0x2074,
    0x20A7, 0x20A6, 0x2009, 0x0000, 0x0000, 0x0000, 0x0000, 0x0000, 0x00B0, 0x005F,
    0xFF3F,
};

/* Appends one code point; false (nothing written) when it does not fit. */
static bool put_utf8(char* out, size_t out_size, size_t* n, uint32_t cp)
{
    uint8_t b[4];
    size_t len;
    if (cp < 0x80u) {
        b[0] = (uint8_t)cp;
        len = 1;
    } else if (cp < 0x800u) {
        b[0] = (uint8_t)(0xC0u | (cp >> 6));
        b[1] = (uint8_t)(0x80u | (cp & 0x3Fu));
        len = 2;
    } else if (cp < 0x10000u) {
        b[0] = (uint8_t)(0xE0u | (cp >> 12));
        b[1] = (uint8_t)(0x80u | ((cp >> 6) & 0x3Fu));
        b[2] = (uint8_t)(0x80u | (cp & 0x3Fu));
        len = 3;
    } else {
        b[0] = (uint8_t)(0xF0u | (cp >> 18));
        b[1] = (uint8_t)(0x80u | ((cp >> 12) & 0x3Fu));
        b[2] = (uint8_t)(0x80u | ((cp >> 6) & 0x3Fu));
        b[3] = (uint8_t)(0x80u | (cp & 0x3Fu));
        len = 4;
    }
    if (*n + len + 1 > out_size) {
        return false;
    }
    memcpy(out + *n, b, len);
    *n += len;
    return true;
}

size_t nds_gen4_decode_text(const uint8_t* raw, size_t units, char* out, size_t out_size)
{
    size_t n = 0;
    if (!out || out_size == 0) {
        return 0;
    }
    for (size_t i = 0; raw && i < units; i++) {
        uint16_t code = nds_le16(raw + 2 * i);
        if (code == 0xFFFFu) {
            break;
        }
        uint32_t cp = code < sizeof(k_gen4_glyphs) / sizeof(k_gen4_glyphs[0])
                          ? k_gen4_glyphs[code]
                          : 0u;
        if (!put_utf8(out, out_size, &n, cp ? cp : '?')) {
            break;
        }
    }
    out[n] = '\0';
    return n;
}

size_t nds_gen5_decode_text(const uint8_t* raw, size_t units, char* out, size_t out_size)
{
    size_t n = 0;
    if (!out || out_size == 0) {
        return 0;
    }
    for (size_t i = 0; raw && i < units; i++) {
        uint32_t cp = nds_le16(raw + 2 * i);
        if (cp == 0xFFFFu) {
            break;
        }
        if (cp >= 0xD800u && cp <= 0xDBFFu && i + 1 < units) {
            uint32_t low = nds_le16(raw + 2 * (i + 1));
            if (low >= 0xDC00u && low <= 0xDFFFu) {
                cp = 0x10000u + ((cp - 0xD800u) << 10) + (low - 0xDC00u);
                i++;
            }
        }
        if (cp < 0x20u || (cp >= 0xD800u && cp <= 0xDFFFu)) {
            cp = '?'; /* control code or unpaired surrogate */
        }
        if (!put_utf8(out, out_size, &n, cp)) {
            break;
        }
    }
    out[n] = '\0';
    return n;
}

/* ---- decoded records ----------------------------------------------------- */

NdsStatus nds_decode_status(uint32_t raw)
{
    NdsStatus s;
    s.raw = raw;
    s.sleep_turns = (uint8_t)(raw & 7u);
    s.poisoned = (raw & (1u << 3)) != 0;
    s.burned = (raw & (1u << 4)) != 0;
    s.frozen = (raw & (1u << 5)) != 0;
    s.paralyzed = (raw & (1u << 6)) != 0;
    s.badly_poisoned = (raw & (1u << 7)) != 0;
    return s;
}

static NdsStatBytes decode_ivs(uint32_t word)
{
    NdsStatBytes v;
    v.hp = (uint8_t)(word & 31u);
    v.attack = (uint8_t)((word >> 5) & 31u);
    v.defense = (uint8_t)((word >> 10) & 31u);
    v.speed = (uint8_t)((word >> 15) & 31u);
    v.sp_attack = (uint8_t)((word >> 20) & 31u);
    v.sp_defense = (uint8_t)((word >> 25) & 31u);
    return v;
}

/* The games never store a stat below 1, so a zero means this is not the record. */
static bool stats_positive(uint16_t attack, uint16_t defense, uint16_t speed, uint16_t sp_attack,
                           uint16_t sp_defense)
{
    return attack != 0 && defense != 0 && speed != 0 && sp_attack != 0 && sp_defense != 0;
}

static bool all_zero(const uint8_t* p, size_t length)
{
    for (size_t i = 0; i < length; i++) {
        if (p[i] != 0) {
            return false;
        }
    }
    return true;
}

/* Only the two real record sizes are accepted, so all later size arithmetic is
 * bounded and every fixed tail offset is backed by the record. */
static bool format_valid(const NdsRecordFormat* format)
{
    return format && format->decode_text &&
           (format->party_record_bytes == NDS_GEN4_PARTY_RECORD_BYTES ||
            format->party_record_bytes == NDS_GEN5_PARTY_RECORD_BYTES);
}

/* Decrypts and decodes the PID-seeded tail at 0x88. */
static bool parse_party_tail(const uint8_t* bytes, size_t length, NdsPokemon* m)
{
    uint8_t t[NDS_CORE_BYTES];
    size_t tail_length = length - NDS_BOX_RECORD_BYTES;
    if (tail_length > sizeof(t)) {
        return false;
    }
    memcpy(t, bytes + NDS_BOX_RECORD_BYTES, tail_length);
    if (!nds_crypt_words(t, tail_length, m->pid)) {
        return false;
    }
    m->has_party_stats = true;
    m->status = nds_decode_status(nds_le32(t));
    m->level = t[0x04];
    /* 0x05: ball capsule id */
    m->current_hp = nds_le16(t + 0x06);
    m->max_hp = nds_le16(t + 0x08);
    m->attack = nds_le16(t + 0x0A);
    m->defense = nds_le16(t + 0x0C);
    m->speed = nds_le16(t + 0x0E);
    m->sp_attack = nds_le16(t + 0x10);
    m->sp_defense = nds_le16(t + 0x12);
    return m->level >= 1 && m->level <= 100 &&
           (m->is_egg || (m->max_hp != 0 && m->current_hp <= m->max_hp &&
                          stats_positive(m->attack, m->defense, m->speed, m->sp_attack,
                                         m->sp_defense)));
}

bool nds_parse_record(const NdsRecordFormat* format, const uint8_t* bytes, size_t length,
                      NdsPokemon* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    if (!format_valid(format) || !bytes ||
        (length != NDS_BOX_RECORD_BYTES && length != format->party_record_bytes)) {
        return false;
    }
    if (all_zero(bytes, NDS_BOX_RECORD_BYTES)) {
        return true; /* storage the game has cleared but never initialized */
    }
    /* 0x04 bits 0-1: the game currently holds the record decrypted in place
     * (its checksum is stale); bit 2: checksum failure, i.e. a Bad Egg. */
    if ((nds_le16(bytes + 0x04) & 7u) != 0) {
        return false;
    }
    uint8_t core[NDS_CORE_BYTES];
    if (!nds_decrypt_core(bytes, length, core)) {
        return false;
    }
    const uint8_t* a = core;
    const uint8_t* b = core + NDS_BLOCK_BYTES;
    const uint8_t* c = core + 2 * NDS_BLOCK_BYTES;
    const uint8_t* d = core + 3 * NDS_BLOCK_BYTES;

    NdsPokemon m;
    memset(&m, 0, sizeof(m));
    m.species = nds_le16(a);
    if (m.species == 0) {
        return true; /* initialized but empty slot */
    }
    m.present = true;
    m.pid = nds_le32(bytes);
    m.held_item = nds_le16(a + 0x02);
    m.ot_id = nds_le16(a + 0x04);
    m.ot_secret_id = nds_le16(a + 0x06);
    m.is_shiny = (((m.pid >> 16) ^ (m.pid & 0xFFFFu) ^ m.ot_id ^ m.ot_secret_id) & 0xFFFFu) < 8u;
    m.experience = nds_le32(a + 0x08);
    m.friendship = a[0x0C];
    m.ability = a[0x0D];
    m.evs.hp = a[0x10];
    m.evs.attack = a[0x11];
    m.evs.defense = a[0x12];
    m.evs.speed = a[0x13];
    m.evs.sp_attack = a[0x14];
    m.evs.sp_defense = a[0x15];

    bool valid = m.species <= format->species_max;
    for (size_t i = 0; i < NDS_MOVE_SLOTS; i++) {
        m.moves[i] = nds_le16(b + 2 * i);
        m.pp[i] = b[0x08 + i];
        m.pp_ups[i] = b[0x0C + i];
        valid = valid && m.moves[i] <= format->move_max && m.pp_ups[i] <= 3;
    }
    uint32_t iv_word = nds_le32(b + 0x10);
    m.ivs = decode_ivs(iv_word);
    m.is_egg = (iv_word & (1u << 30)) != 0;
    m.is_nicknamed = (iv_word & (1u << 31)) != 0;
    m.fateful_encounter = (b[0x18] & 1u) != 0;
    m.gender = (uint8_t)((b[0x18] >> 1) & 3u);
    m.form = (uint8_t)(b[0x18] >> 3);
    if (format->has_nature_byte) {
        m.nature = b[0x19];
        m.hidden_ability = (b[0x1A] & 1u) != 0;
    } else {
        m.nature = (uint8_t)(m.pid % 25u);
    }
    m.pokerus = d[0x1A];
    format->decode_text(c, NDS_NICKNAME_UNITS, m.nickname, sizeof(m.nickname));
    format->decode_text(d, NDS_OT_NAME_UNITS, m.ot_name, sizeof(m.ot_name));

    if (!valid || m.gender > NDS_GENDER_NONE || m.nature >= 25 ||
        (length != NDS_BOX_RECORD_BYTES && !parse_party_tail(bytes, length, &m))) {
        return false;
    }
    *out = m;
    return true;
}

bool nds_read_party(NdsMemoryReadFn read, void* user, const NdsRecordFormat* format,
                    uint32_t party_address, NdsPartySnapshot* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    /* One contiguous read, so the count and the records are mutually consistent. */
    uint8_t raw[8 + NDS_PARTY_CAPACITY * NDS_GEN4_PARTY_RECORD_BYTES];
    if (!format_valid(format) || !nds_pointer_valid(party_address)) {
        return false;
    }
    size_t record = format->party_record_bytes;
    if (record > (sizeof(raw) - 8) / NDS_PARTY_CAPACITY ||
        !nds_read_consistent(read, user, party_address, raw, 8 + NDS_PARTY_CAPACITY * record)) {
        return false;
    }
    uint32_t count = nds_le32(raw + 4);
    /* The capacity also tells an initialized empty Party from cleared RAM. */
    if (nds_le32(raw) != NDS_PARTY_CAPACITY || count > NDS_PARTY_CAPACITY) {
        return false;
    }
    NdsPartySnapshot snap;
    memset(&snap, 0, sizeof(snap));
    snap.count = (uint8_t)count;
    for (size_t i = 0; i < count; i++) {
        if (!nds_parse_record(format, raw + 8 + i * record, record, &snap.members[i]) ||
            !snap.members[i].present) {
            return false;
        }
    }
    *out = snap;
    return true;
}

bool nds_read_box(NdsMemoryReadFn read, void* user, const NdsRecordFormat* format,
                  uint32_t box_address, uint8_t box_index, NdsBoxSnapshot* out)
{
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    uint8_t raw[NDS_BOX_SLOTS * NDS_BOX_RECORD_BYTES];
    if (!format_valid(format) || !nds_pointer_valid(box_address) ||
        !nds_read_consistent(read, user, box_address, raw, sizeof(raw))) {
        return false;
    }
    for (size_t i = 0; i < NDS_BOX_SLOTS; i++) {
        if (!nds_parse_record(format, raw + i * NDS_BOX_RECORD_BYTES, NDS_BOX_RECORD_BYTES,
                              &out->slots[i])) {
            memset(out, 0, sizeof(*out));
            return false;
        }
        out->occupied = (uint8_t)(out->occupied + (out->slots[i].present ? 1 : 0));
    }
    out->box_index = box_index;
    return true;
}

/* ---- live battle state --------------------------------------------------- */

bool nds_decode_stages(const uint8_t raw[NDS_STAGE_COUNT], NdsStatStages* out)
{
    int8_t v[NDS_STAGE_COUNT];
    if (!out) {
        return false;
    }
    memset(out, 0, sizeof(*out));
    if (!raw) {
        return false;
    }
    for (size_t i = 0; i < NDS_STAGE_COUNT; i++) {
        if (raw[i] > 12) {
            return false;
        }
        v[i] = (int8_t)(raw[i] - 6);
    }
    out->attack = v[0];
    out->defense = v[1];
    out->speed = v[2];
    out->sp_attack = v[3];
    out->sp_defense = v[4];
    out->accuracy = v[5];
    out->evasion = v[6];
    return true;
}

bool nds_battler_valid(const NdsBattler* b, uint16_t species_max, uint16_t move_max,
                       uint8_t type_max)
{
    if (!b || b->species == 0 || b->species > species_max || b->level < 1 || b->level > 100 ||
        b->max_hp == 0 || b->current_hp > b->max_hp ||
        !stats_positive(b->attack, b->defense, b->speed, b->sp_attack, b->sp_defense) ||
        b->type1 > type_max || b->type2 > type_max || b->gender > NDS_GENDER_NONE ||
        b->party_slot >= NDS_PARTY_CAPACITY) {
        return false;
    }
    for (size_t i = 0; i < NDS_MOVE_SLOTS; i++) {
        if (b->moves[i] > move_max) {
            return false;
        }
    }
    return true;
}

bool nds_battle_sides_present(const NdsBattleSnapshot* battle)
{
    bool present[NDS_SIDES] = {false, false};
    for (size_t i = 0; battle && i < battle->battler_count && i < NDS_MAX_BATTLERS; i++) {
        present[i & 1u] = present[i & 1u] || battle->battlers[i].present;
    }
    return present[0] && present[1];
}
