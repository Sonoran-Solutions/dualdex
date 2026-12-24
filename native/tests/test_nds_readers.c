/* ROM-free synthetic fixture tests for the clean-room Nintendo DS Gen 4 and
 * Gen 5 readers. Every fixture byte is authored here, including the encryption:
 * the encoder below is written independently of nds_crypto.c so that a shared
 * mistake cannot cancel out. No ROM, save, or emulator core is involved. */
#include "nds_crypto.h"
#include "nds_gen4_reader.h"
#include "nds_gen5_reader.h"
#include "nds_wire.h"

#include <stdio.h>
#include <stdlib.h>
#include <string.h>

static int g_checks = 0;
static int g_failures = 0;

#define CHECK(cond) \
    do { \
        g_checks++; \
        if (!(cond)) { \
            g_failures++; \
            printf("FAIL %s:%d: %s\n", __FILE__, __LINE__, #cond); \
        } \
    } while (0)

static bool all_zero(const void* p, size_t n)
{
    const uint8_t* b = (const uint8_t*)p;
    for (size_t i = 0; i < n; i++) {
        if (b[i] != 0) return false;
    }
    return true;
}

/* ---- synthetic main RAM -------------------------------------------------- */

#define RAM_BASE 0x02000000u
#define RAM_BYTES 0x400000u

typedef struct {
    uint8_t bytes[RAM_BYTES];
    int calls;
    int fail_at_call; /* fail the Nth callback (0-based); -1 = never */
    int torn_at_call; /* flip one returned bit on the Nth callback; -1 = never */
    int out_of_range; /* callbacks outside main RAM: must stay 0 */
} Ram;

static Ram g_ram;

static void ram_reset(void)
{
    memset(&g_ram, 0, sizeof(g_ram));
    g_ram.fail_at_call = -1;
    g_ram.torn_at_call = -1;
}

static bool ram_read(void* user, uint32_t address, void* out, size_t length)
{
    Ram* r = (Ram*)user;
    int call = r->calls++;
    if (address < RAM_BASE || length == 0 || length > RAM_BYTES ||
        address - RAM_BASE > RAM_BYTES - length) {
        r->out_of_range++;
        return false;
    }
    if (call == r->fail_at_call) {
        memset(out, 0xA5, length); /* a failing core may still scribble */
        return false;
    }
    memcpy(out, r->bytes + (address - RAM_BASE), length);
    if (call == r->torn_at_call) {
        ((uint8_t*)out)[length / 2] ^= 0x10;
    }
    return true;
}

static uint8_t* at(uint32_t address)
{
    return g_ram.bytes + (address - RAM_BASE);
}

static void p16(uint8_t* p, uint32_t v)
{
    p[0] = (uint8_t)v;
    p[1] = (uint8_t)(v >> 8);
}

static void p32(uint8_t* p, uint32_t v)
{
    p16(p, v);
    p16(p + 2, v >> 16);
}

static void w32(uint32_t address, uint32_t v)
{
    p32(at(address), v);
}

/* ---- record encoder ------------------------------------------------------ */

/* Position of blocks A, B, C, D for each shuffle value (the inverse view of the
 * production table). */
static const uint8_t k_block_position[24][4] = {
    {0, 1, 2, 3}, {0, 1, 3, 2}, {0, 2, 1, 3}, {0, 3, 1, 2}, {0, 2, 3, 1}, {0, 3, 2, 1},
    {1, 0, 2, 3}, {1, 0, 3, 2}, {2, 0, 1, 3}, {3, 0, 1, 2}, {2, 0, 3, 1}, {3, 0, 2, 1},
    {1, 2, 0, 3}, {1, 3, 0, 2}, {2, 1, 0, 3}, {3, 1, 0, 2}, {2, 3, 0, 1}, {3, 2, 0, 1},
    {1, 2, 3, 0}, {1, 3, 2, 0}, {2, 1, 3, 0}, {3, 1, 2, 0}, {2, 3, 1, 0}, {3, 2, 1, 0},
};

static void lcrng_xor(uint8_t* p, size_t length, uint32_t seed)
{
    for (size_t i = 0; i < length / 2; i++) {
        seed = (uint32_t)((uint64_t)seed * 1103515245u + 24691u);
        uint32_t word = ((uint32_t)p[2 * i] | ((uint32_t)p[2 * i + 1] << 8)) ^ (seed >> 16);
        p16(p + 2 * i, word);
    }
}

typedef struct {
    int gen;
    uint32_t pid;
    uint16_t tid, sid, species, item;
    uint32_t exp;
    uint8_t friendship, ability, evs[6]; /* HP Atk Def Spe SpA SpD */
    uint16_t moves[4];
    uint8_t pp[4], pp_ups[4], ivs[6];
    bool egg, nicknamed, fateful;
    uint8_t gender, form, nature, hidden, pokerus;
    uint16_t nickname[11], ot[8];
    uint32_t status;
    uint8_t level;
    uint16_t hp, stats[6]; /* MaxHP Atk Def Spe SpA SpD */
} Mon;

static void set_text(uint16_t* out, size_t units, const char* text, int gen)
{
    for (size_t i = 0; i < units; i++) out[i] = 0xFFFF;
    for (size_t i = 0; text[i] && i + 1 < units; i++) {
        char c = text[i];
        if (gen == 5) out[i] = (uint16_t)(uint8_t)c;
        else if (c >= 'A' && c <= 'Z') out[i] = (uint16_t)(0x12B + (c - 'A'));
        else if (c >= 'a' && c <= 'z') out[i] = (uint16_t)(0x145 + (c - 'a'));
        else out[i] = (uint16_t)(0x121 + (c - '0'));
    }
}

static Mon sample_mon(int gen, int n)
{
    Mon m;
    memset(&m, 0, sizeof(m));
    m.gen = gen;
    m.pid = 0x9A3C51E7u + (uint32_t)n * 0x01012F0Bu;
    m.tid = 12345;
    m.sid = 54321;
    m.species = (uint16_t)(gen == 5 ? 649 - n : 493 - n);
    m.item = (uint16_t)(230 + n);
    m.exp = 0x000F4240u + (uint32_t)n;
    m.friendship = 200;
    m.ability = (uint8_t)(20 + n);
    for (int i = 0; i < 6; i++) {
        m.evs[i] = (uint8_t)(10 * i + n);
        m.ivs[i] = (uint8_t)(31 - i - n);
        m.stats[i] = (uint16_t)(300 + 10 * i + n);
    }
    for (int i = 0; i < 4; i++) {
        m.moves[i] = (uint16_t)((gen == 5 ? 556 : 464) + i);
        m.pp[i] = (uint8_t)(5 + i);
        m.pp_ups[i] = (uint8_t)(3 - i);
    }
    m.nicknamed = true;
    m.gender = (uint8_t)(n % 3);
    m.form = (uint8_t)(n + 1);
    m.nature = (uint8_t)(24 - n);
    m.hidden = (uint8_t)(n & 1);
    m.pokerus = 0x12;
    set_text(m.nickname, 11, "Synth0Mon9", gen);
    set_text(m.ot, 8, "Tester1", gen);
    m.status = 0;
    m.level = (uint8_t)(50 + n);
    m.hp = (uint16_t)(m.stats[0] - 7);
    return m;
}

static size_t party_bytes(int gen)
{
    return gen == 5 ? 220 : 236;
}

static void encode(const Mon* m, uint8_t* out, size_t length)
{
    uint8_t block[4][32];
    memset(block, 0, sizeof(block));
    memset(out, 0, length);
    uint8_t *a = block[0], *b = block[1], *c = block[2], *d = block[3];
    p16(a + 0x00, m->species);
    p16(a + 0x02, m->item);
    p16(a + 0x04, m->tid);
    p16(a + 0x06, m->sid);
    p32(a + 0x08, m->exp);
    a[0x0C] = m->friendship;
    a[0x0D] = m->ability;
    memcpy(a + 0x10, m->evs, 6);
    for (int i = 0; i < 4; i++) {
        p16(b + 2 * i, m->moves[i]);
        b[0x08 + i] = m->pp[i];
        b[0x0C + i] = m->pp_ups[i];
    }
    uint32_t ivs = (m->egg ? 1u << 30 : 0) | (m->nicknamed ? 1u << 31 : 0);
    for (int i = 0; i < 6; i++) ivs |= (uint32_t)m->ivs[i] << (5 * i);
    p32(b + 0x10, ivs);
    b[0x18] = (uint8_t)((m->fateful ? 1 : 0) | (m->gender << 1) | (m->form << 3));
    if (m->gen == 5) {
        b[0x19] = m->nature;
        b[0x1A] = m->hidden;
    }
    for (int i = 0; i < 11; i++) p16(c + 2 * i, m->nickname[i]);
    for (int i = 0; i < 8; i++) p16(d + 2 * i, m->ot[i]);
    d[0x1A] = m->pokerus;

    uint8_t* core = out + 8;
    const uint8_t* position = k_block_position[((m->pid & 0x3E000u) >> 13) % 24];
    for (int i = 0; i < 4; i++) memcpy(core + 32 * position[i], block[i], 32);
    uint32_t sum = 0;
    for (int i = 0; i < 128; i += 2) sum += core[i] + 256u * core[i + 1];
    p32(out, m->pid);
    p16(out + 6, sum & 0xFFFFu);
    lcrng_xor(core, 128, sum & 0xFFFFu);

    if (length > 136) {
        uint8_t* t = out + 136;
        p32(t, m->status);
        t[4] = m->level;
        p16(t + 6, m->hp);
        for (int i = 0; i < 6; i++) p16(t + 8 + 2 * i, m->stats[i]);
        lcrng_xor(t, length - 136, m->pid);
    }
}

/* A slot the game has initialized as empty: zero plaintext, seed 0. */
static void encode_empty(uint8_t* out, size_t length)
{
    memset(out, 0, length);
    lcrng_xor(out + 8, 128, 0);
    if (length > 136) lcrng_xor(out + 136, length - 136, 0);
}

static bool parse(int gen, const uint8_t* raw, size_t length, NdsPokemon* out)
{
    if (length == 136) {
        return gen == 5 ? nds_gen5_parse_box_pokemon(raw, length, out)
                        : nds_gen4_parse_box_pokemon(raw, length, out);
    }
    return gen == 5 ? nds_gen5_parse_party_pokemon(raw, length, out)
                    : nds_gen4_parse_party_pokemon(raw, length, out);
}

static void check_mon(const NdsPokemon* p, const Mon* m, bool party)
{
    CHECK(p->present);
    CHECK(p->pid == m->pid);
    CHECK(p->ot_id == m->tid && p->ot_secret_id == m->sid);
    CHECK(p->species == m->species && p->held_item == m->item);
    CHECK(p->experience == m->exp && p->friendship == m->friendship);
    CHECK(p->ability == m->ability);
    CHECK(p->nature == (m->gen == 5 ? m->nature : m->pid % 25));
    CHECK(p->hidden_ability == (m->gen == 5 && m->hidden));
    for (int i = 0; i < 4; i++) {
        CHECK(p->moves[i] == m->moves[i] && p->pp[i] == m->pp[i] && p->pp_ups[i] == m->pp_ups[i]);
    }
    CHECK(p->ivs.hp == m->ivs[0] && p->ivs.attack == m->ivs[1] && p->ivs.defense == m->ivs[2] &&
          p->ivs.speed == m->ivs[3] && p->ivs.sp_attack == m->ivs[4] &&
          p->ivs.sp_defense == m->ivs[5]);
    CHECK(p->evs.hp == m->evs[0] && p->evs.attack == m->evs[1] && p->evs.defense == m->evs[2] &&
          p->evs.speed == m->evs[3] && p->evs.sp_attack == m->evs[4] &&
          p->evs.sp_defense == m->evs[5]);
    CHECK(p->is_egg == m->egg && p->is_nicknamed == m->nicknamed);
    CHECK(p->fateful_encounter == m->fateful);
    CHECK(p->gender == m->gender && p->form == m->form && p->pokerus == m->pokerus);
    CHECK(strcmp(p->nickname, "Synth0Mon9") == 0);
    CHECK(strcmp(p->ot_name, "Tester1") == 0);
    CHECK(p->has_party_stats == party);
    if (party) {
        CHECK(p->status.raw == m->status && p->level == m->level && p->current_hp == m->hp);
        CHECK(p->max_hp == m->stats[0] && p->attack == m->stats[1] && p->defense == m->stats[2] &&
              p->speed == m->stats[3] && p->sp_attack == m->stats[4] &&
              p->sp_defense == m->stats[5]);
    } else {
        CHECK(p->level == 0 && p->max_hp == 0 && p->current_hp == 0 && p->status.raw == 0);
    }
}

/* ---- memory access ------------------------------------------------------- */

static void test_memory_access(void)
{
    uint8_t buf[600];
    uint32_t v;
    CHECK(nds_range_valid(0x02000000u, 1) && nds_range_valid(0x02000000u, 0x400000));
    CHECK(nds_range_valid(0x023FFFFFu, 1) && !nds_range_valid(0x023FFFFFu, 2));
    CHECK(!nds_range_valid(0x01FFFFFFu, 4) && !nds_range_valid(0x02400000u, 1));
    CHECK(!nds_range_valid(0x02000000u, 0) && !nds_range_valid(0x02000000u, 0x400001));
    CHECK(!nds_range_valid(0xFFFFFFFCu, 8) && !nds_range_valid(0x02000004u, SIZE_MAX));
    CHECK(nds_pointer_valid(0x02000000u) && nds_pointer_valid(0x023FFFFCu));
    CHECK(!nds_pointer_valid(0) && !nds_pointer_valid(0x02000002u) &&
          !nds_pointer_valid(0x02000001u) && !nds_pointer_valid(0x01FFFFFCu) &&
          !nds_pointer_valid(0x02400000u) && !nds_pointer_valid(0xFFFFFFFCu));

    ram_reset();
    for (int i = 0; i < 600; i++) *at(0x02001000u + (uint32_t)i) = (uint8_t)(i * 7);
    CHECK(nds_read_consistent(ram_read, &g_ram, 0x02001000u, buf, sizeof(buf)));
    CHECK(memcmp(buf, at(0x02001000u), sizeof(buf)) == 0);
    int calls = g_ram.calls;
    CHECK(calls == 4); /* 1 full pass + 3 verification chunks of up to 256 bytes */
    for (int i = 0; i < calls; i++) {
        g_ram.calls = 0;
        g_ram.torn_at_call = i;
        memset(buf, 0xEE, sizeof(buf));
        CHECK(!nds_read_consistent(ram_read, &g_ram, 0x02001000u, buf, sizeof(buf)));
        CHECK(all_zero(buf, sizeof(buf)));
        g_ram.torn_at_call = -1;
        g_ram.calls = 0;
        g_ram.fail_at_call = i;
        memset(buf, 0xEE, sizeof(buf));
        CHECK(!nds_read_consistent(ram_read, &g_ram, 0x02001000u, buf, sizeof(buf)));
        CHECK(all_zero(buf, sizeof(buf)));
        g_ram.fail_at_call = -1;
    }
    memset(buf, 0xEE, sizeof(buf));
    CHECK(!nds_read_consistent(ram_read, &g_ram, 0x023FFFFCu, buf, 8) && all_zero(buf, 8));
    CHECK(!nds_read_consistent(ram_read, &g_ram, 0x01FFFFFCu, buf, 8));
    CHECK(!nds_read_consistent(NULL, &g_ram, 0x02001000u, buf, 8));
    CHECK(!nds_read_consistent(ram_read, &g_ram, 0x02001000u, NULL, 8));

    w32(0x02002000u, 0x02345678u);
    w32(0x02002004u, 0x0234567Au);
    w32(0x02002008u, 0x01FFFFFCu);
    w32(0x0200200Cu, 0x02400000u);
    CHECK(nds_read_u32(ram_read, &g_ram, 0x02002000u, &v) && v == 0x02345678u);
    CHECK(!nds_read_u32(ram_read, &g_ram, 0x02002002u, &v) && v == 0);
    CHECK(nds_read_pointer(ram_read, &g_ram, 0x02002000u, &v) && v == 0x02345678u);
    for (uint32_t a = 0x02002004u; a <= 0x02002010u; a += 4) { /* odd, low, high, NULL */
        v = 1;
        CHECK(!nds_read_pointer(ram_read, &g_ram, a, &v) && v == 0);
    }
    CHECK(!nds_read_u32(ram_read, &g_ram, 0x02002000u, NULL));
    CHECK(g_ram.out_of_range == 0);
}

/* ---- cipher and records -------------------------------------------------- */

static void test_cipher(void)
{
    /* First LCRNG outputs from seed 0: 0x00006073 -> 0, 0xE97E7B6A -> 0xE97E. */
    uint8_t zero[4] = {0, 0, 0, 0};
    CHECK(nds_crypt_words(zero, 4, 0));
    CHECK(zero[0] == 0x00 && zero[1] == 0x00 && zero[2] == 0x7E && zero[3] == 0xE9);
    CHECK(!nds_crypt_words(zero, 3, 0) && zero[2] == 0x7E);
    CHECK(!nds_crypt_words(NULL, 4, 0));

    uint8_t data[100], copy[100];
    for (int i = 0; i < 100; i++) copy[i] = data[i] = (uint8_t)(i * 13);
    CHECK(nds_crypt_words(data, 100, 0xDEADBEEFu) && memcmp(data, copy, 100) != 0);
    lcrng_xor(data, 100, 0xDEADBEEFu);
    CHECK(memcmp(data, copy, 100) == 0);
}

static void test_all_permutations(int gen)
{
    for (uint32_t value = 0; value < 32; value++) { /* 24..31 wrap to 0..7 */
        Mon m = sample_mon(gen, 0);
        uint8_t raw[236];
        NdsPokemon p;
        m.pid = 0xC5000000u | (value << 13) | 0x0ABCu;
        encode(&m, raw, party_bytes(gen));
        CHECK(parse(gen, raw, party_bytes(gen), &p));
        check_mon(&p, &m, true);
        CHECK(parse(gen, raw, 136, &p));
        check_mon(&p, &m, false);
    }
}

static void expect_reject(int gen, const uint8_t* raw, size_t length, int line)
{
    NdsPokemon p;
    memset(&p, 0xEE, sizeof(p));
    bool ok = parse(gen, raw, length, &p);
    if (ok || !all_zero(&p, sizeof(p))) printf("  expect_reject from line %d\n", line);
    CHECK(!ok);
    CHECK(all_zero(&p, sizeof(p)));
}

static void expect_reject_mon(const Mon* m, int line)
{
    uint8_t raw[236];
    encode(m, raw, party_bytes(m->gen));
    expect_reject(m->gen, raw, party_bytes(m->gen), line);
}

static void test_record_rejection(int gen)
{
    const size_t full = party_bytes(gen);
    uint8_t raw[236], bad[236];
    NdsPokemon p;
    Mon m = sample_mon(gen, 1);
    encode(&m, raw, full);

    /* Any single corrupted core or checksum byte must fail the checksum. */
    for (size_t i = 6; i < 136; i++) {
        memcpy(bad, raw, full);
        bad[i] ^= 0x01;
        expect_reject(gen, bad, full, __LINE__);
        expect_reject(gen, bad, 136, __LINE__);
    }
    /* Decrypted-in-place and Bad Egg flags; the 13 spare bits are ignored. */
    for (int bit = 0; bit < 16; bit++) {
        memcpy(bad, raw, full);
        bad[4 + bit / 8] ^= (uint8_t)(1 << (bit % 8));
        if (bit < 3) expect_reject(gen, bad, full, __LINE__);
        else CHECK(parse(gen, bad, full, &p) && p.present);
    }

    CHECK(!parse(gen, NULL, full, &p) && all_zero(&p, sizeof(p)));
    CHECK(!parse(gen, raw, full - 1, &p) && !parse(gen, raw, 0, &p));
    CHECK(!nds_gen4_parse_box_pokemon(raw, 136, NULL) && !nds_gen5_parse_box_pokemon(raw, 136, NULL));
    CHECK(!nds_gen4_parse_party_pokemon(raw, 136, &p) && !nds_gen5_parse_party_pokemon(raw, 136, &p));
    CHECK(!nds_gen4_parse_party_pokemon(raw, 220, &p) && !nds_gen5_parse_party_pokemon(raw, 236, &p));
    CHECK(!nds_gen4_parse_box_pokemon(raw, 236, &p) && !nds_gen5_parse_box_pokemon(raw, 220, &p));

    Mon v = m;
    v.species = (uint16_t)(gen == 5 ? 650 : 494);
    expect_reject_mon(&v, __LINE__);
    v = m;
    v.moves[3] = (uint16_t)(gen == 5 ? 560 : 468);
    expect_reject_mon(&v, __LINE__);
    v = m;
    v.pp_ups[2] = 4;
    expect_reject_mon(&v, __LINE__);
    v = m;
    v.gender = 3;
    expect_reject_mon(&v, __LINE__);
    v = m;
    v.level = 0;
    expect_reject_mon(&v, __LINE__);
    v.level = 101;
    expect_reject_mon(&v, __LINE__);
    v = m;
    v.hp = (uint16_t)(v.stats[0] + 1);
    expect_reject_mon(&v, __LINE__);
    v = m;
    v.hp = 0;
    v.stats[0] = 0;
    expect_reject_mon(&v, __LINE__);
    for (int s = 1; s < 6; s++) { /* no stat can be 0 */
        v = m;
        v.stats[s] = 0;
        expect_reject_mon(&v, __LINE__);
    }
    v = m;
    v.hp = 0; /* fainted is valid */
    encode(&v, raw, full);
    CHECK(parse(gen, raw, full, &p) && p.current_hp == 0 && p.max_hp == v.stats[0]);
}

static void test_record_variants(int gen)
{
    const size_t full = party_bytes(gen);
    uint8_t raw[236];
    NdsPokemon p;

    /* Boundary species and every status bit. */
    Mon m = sample_mon(gen, 0);
    m.species = 1;
    m.status = 5;
    encode(&m, raw, full);
    CHECK(parse(gen, raw, full, &p) && p.species == 1 && p.status.sleep_turns == 5);
    CHECK(!p.status.poisoned && !p.status.burned && !p.status.frozen && !p.status.paralyzed &&
          !p.status.badly_poisoned);
    for (int bit = 3; bit <= 7; bit++) {
        m.status = 1u << bit;
        encode(&m, raw, full);
        CHECK(parse(gen, raw, full, &p) && p.status.sleep_turns == 0);
        CHECK(p.status.poisoned == (bit == 3) && p.status.burned == (bit == 4));
        CHECK(p.status.frozen == (bit == 5) && p.status.paralyzed == (bit == 6));
        CHECK(p.status.badly_poisoned == (bit == 7));
    }

    /* Shiny threshold: xor of the four halves below 8. */
    for (uint16_t x = 6; x <= 9; x++) {
        m = sample_mon(gen, 0);
        m.pid = ((uint32_t)(0x1234u ^ m.tid ^ m.sid ^ x) << 16) | 0x1234u;
        encode(&m, raw, full);
        CHECK(parse(gen, raw, full, &p) && p.is_shiny == (x < 8));
    }

    /* Eggs keep the species inside and are exempt from the HP and stat checks. */
    m = sample_mon(gen, 2);
    m.egg = true;
    m.level = 1;
    m.hp = 0;
    memset(m.stats, 0, sizeof(m.stats));
    m.fateful = true;
    encode(&m, raw, full);
    CHECK(parse(gen, raw, full, &p));
    check_mon(&p, &m, true);

    /* Both empty-slot forms are valid but not present. */
    memset(&p, 0xEE, sizeof(p));
    encode_empty(raw, full);
    CHECK(!all_zero(raw, 136) && parse(gen, raw, full, &p) && all_zero(&p, sizeof(p)));
    CHECK(parse(gen, raw, 136, &p) && !p.present);
    memset(raw, 0, sizeof(raw));
    CHECK(parse(gen, raw, 136, &p) && !p.present);
}

static void test_generation_differences(void)
{
    uint8_t raw[236];
    NdsPokemon p;
    Mon m = sample_mon(5, 0);
    m.species = 25;
    for (int i = 0; i < 4; i++) m.moves[i] = 85;
    m.pid = 1000007; /* PID % 25 == 7 */
    m.nature = 3;
    m.hidden = 1;
    encode(&m, raw, 136);
    CHECK(nds_gen5_parse_box_pokemon(raw, 136, &p) && p.nature == 3 && p.hidden_ability);
    CHECK(strcmp(p.nickname, "Synth0Mon9") == 0);
    /* The same bytes under Gen 4 rules: PID nature, no flag, other alphabet. */
    CHECK(nds_gen4_parse_box_pokemon(raw, 136, &p) && p.nature == 7 && !p.hidden_ability);
    CHECK(strcmp(p.nickname, "Synth0Mon9") != 0);

    m.nature = 25;
    encode(&m, raw, 136);
    expect_reject(5, raw, 136, __LINE__);
    m.nature = 0;
    m.hidden = 2; /* bit 1 is unrelated to the ability */
    encode(&m, raw, 136);
    CHECK(nds_gen5_parse_box_pokemon(raw, 136, &p) && !p.hidden_ability);
}

/* The shared API takes a caller-supplied format. Records live in exactly sized
 * heap blocks so that ASan sees any read past `length`. */
static void test_shared_format_validation(void)
{
    static const size_t bad_sizes[] = {0,   1,   2,   135, 136, 137, 138, 155,  156,         219,
                                       221, 235, 237, 264, 265, 272, SIZE_MAX, SIZE_MAX / 6 + 1,
                                       (SIZE_MAX - 8) / 6 + 1};
    const uint32_t address = 0x02001000u;
    NdsRecordFormat good4 = {236, 493, 467, false, nds_gen4_decode_text};
    NdsRecordFormat good5 = {220, 649, 559, true, nds_gen5_decode_text};
    NdsPokemon p;
    NdsPartySnapshot party;
    static NdsBoxSnapshot box;

    for (int gen = 4; gen <= 5; gen++) {
        const NdsRecordFormat good = gen == 5 ? good5 : good4;
        const size_t full = party_bytes(gen);
        Mon m = sample_mon(gen, 1);
        uint8_t raw[236];
        encode(&m, raw, full);
        ram_reset();
        w32(address, 6);
        w32(address + 4, 1);
        memcpy(at(address + 8), raw, full);
        encode(&m, at(address + 0x1000), 136);
        CHECK(nds_parse_record(&good, raw, full, &p) && p.present);
        CHECK(nds_read_party(ram_read, &g_ram, &good, address, &party) && party.count == 1);
        CHECK(nds_read_box(ram_read, &g_ram, &good, address + 0x1000, 0, &box) &&
              box.occupied == 1);
        int calls = g_ram.calls;

        for (size_t i = 0; i < sizeof(bad_sizes) / sizeof(bad_sizes[0]); i++) {
            NdsRecordFormat bad = good;
            bad.party_record_bytes = bad_sizes[i];
            /* Both an all-zero and an occupied record of the claimed size. */
            size_t length = bad_sizes[i] <= 272 ? bad_sizes[i] : 236;
            uint8_t* bytes = (uint8_t*)calloc(1, length ? length : 1);
            if (!bytes) abort();
            for (int occupied = 0; occupied < 2; occupied++) {
                if (occupied) memcpy(bytes, raw, length < full ? length : full);
                memset(&p, 0xEE, sizeof(p));
                CHECK(!nds_parse_record(&bad, bytes, bad_sizes[i], &p) && all_zero(&p, sizeof(p)));
            }
            free(bytes);
            CHECK(!nds_parse_record(&bad, raw, 136, &p));
            memset(&party, 0xEE, sizeof(party));
            CHECK(!nds_read_party(ram_read, &g_ram, &bad, address, &party) &&
                  all_zero(&party, sizeof(party)));
            memset(&box, 0xEE, sizeof(box));
            CHECK(!nds_read_box(ram_read, &g_ram, &bad, address + 0x1000, 0, &box) &&
                  all_zero(&box, sizeof(box)));
        }

        NdsRecordFormat no_text = good;
        no_text.decode_text = NULL;
        const NdsRecordFormat* formats[] = {&no_text, NULL};
        for (size_t i = 0; i < 2; i++) {
            memset(&p, 0xEE, sizeof(p));
            CHECK(!nds_parse_record(formats[i], raw, full, &p) && all_zero(&p, sizeof(p)));
            CHECK(!nds_parse_record(formats[i], raw, 136, &p));
            memset(&party, 0xEE, sizeof(party));
            CHECK(!nds_read_party(ram_read, &g_ram, formats[i], address, &party) &&
                  all_zero(&party, sizeof(party)));
            memset(&box, 0xEE, sizeof(box));
            CHECK(!nds_read_box(ram_read, &g_ram, formats[i], address + 0x1000, 0, &box) &&
                  all_zero(&box, sizeof(box)));
        }
        CHECK(g_ram.calls == calls); /* rejected before any memory access */
    }
}

/* ---- text ---------------------------------------------------------------- */

static size_t text4(const uint16_t* units, size_t n, char* out, size_t size)
{
    uint8_t raw[64];
    for (size_t i = 0; i < n; i++) p16(raw + 2 * i, units[i]);
    return nds_gen4_decode_text(raw, n, out, size);
}

static size_t text5(const uint16_t* units, size_t n, char* out, size_t size)
{
    uint8_t raw[64];
    for (size_t i = 0; i < n; i++) p16(raw + 2 * i, units[i]);
    return nds_gen5_decode_text(raw, n, out, size);
}

static void test_text(void)
{
    char out[40];
    /* 0 9 A Z a z, e-acute, male, female, hyphen, space, hiragana A. */
    const uint16_t g4[] = {0x121, 0x12A, 0x12B, 0x144, 0x145, 0x15E, 0x188,
                           0x1BB, 0x1BC, 0x1BE, 0x1DE, 0x003, 0xFFFF, 0x12B};
    CHECK(text4(g4, 14, out, sizeof(out)) == strlen(out));
    CHECK(strcmp(out, "09AZaz\xC3\xA9\xE2\x99\x82\xE2\x99\x80- \xE3\x81\x82") == 0);
    const uint16_t unmapped[] = {0x000, 0x1EB, 0x400, 0xE000, 0xFFFE, 0xFFFF};
    CHECK(text4(unmapped, 6, out, sizeof(out)) == 5 && strcmp(out, "?????") == 0);
    CHECK(text4(g4, 2, out, sizeof(out)) == 2 && strcmp(out, "09") == 0); /* unterminated */

    const uint16_t g5[] = {'S', 0xE9, 0x2642, 0x30D4, 0xD83D, 0xDE00, 0xFFFF, 'x'};
    CHECK(text5(g5, 8, out, sizeof(out)) == 13);
    CHECK(strcmp(out, "S\xC3\xA9\xE2\x99\x82\xE3\x83\x94\xF0\x9F\x98\x80") == 0);
    const uint16_t lone_high[] = {'a', 0xD800, 'b', 0xFFFF};
    const uint16_t lone_low[] = {0xDC00, 'b', 0xFFFF};
    const uint16_t cut_pair[] = {'a', 0xD83D};
    const uint16_t control[] = {0x0000, 0x000A, 'c', 0xFFFF};
    CHECK(text5(lone_high, 4, out, sizeof(out)) == 3 && strcmp(out, "a?b") == 0);
    CHECK(text5(lone_low, 3, out, sizeof(out)) == 2 && strcmp(out, "?b") == 0);
    CHECK(text5(cut_pair, 2, out, sizeof(out)) == 2 && strcmp(out, "a?") == 0);
    CHECK(text5(control, 4, out, sizeof(out)) == 3 && strcmp(out, "??c") == 0);

    /* Truncation always lands on a glyph boundary and stays terminated. */
    for (size_t size = 1; size <= 14; size++) {
        memset(out, 0x7F, sizeof(out));
        size_t n = text5(g5, 8, out, size);
        CHECK(n < size && out[n] == '\0' && out[size] == 0x7F);
        CHECK(n == 0 || n == 1 || n == 3 || n == 6 || n == 9 || n == 13);
        memset(out, 0x7F, sizeof(out));
        n = text4(g4, 14, out, size);
        CHECK(n < size && out[n] == '\0' && out[size] == 0x7F);
        CHECK(n <= 6 || n == 8 || n == 11 || n >= 13);
    }
    /* The widest possible name fits its field. */
    uint16_t wide[11];
    for (int i = 0; i < 11; i++) wide[i] = 0x30D4;
    CHECK(text5(wide, 11, out, NDS_NICKNAME_UTF8_BYTES) == 33);

    out[0] = 'x';
    CHECK(nds_gen4_decode_text(NULL, 4, out, sizeof(out)) == 0 && out[0] == '\0');
    out[0] = 'x';
    CHECK(nds_gen5_decode_text(NULL, 4, out, sizeof(out)) == 0 && out[0] == '\0');
    CHECK(nds_gen4_decode_text((const uint8_t*)"ab", 1, NULL, 4) == 0);
    CHECK(nds_gen5_decode_text((const uint8_t*)"ab", 1, out, 0) == 0);
}

/* Party headers {capacity, count} the games never store in the save block. */
static const uint32_t k_bad_capacities[][2] = {
    {0, 6}, {0, 1}, {1, 1}, {2, 3}, {3, 3}, {5, 6}, {7, 6}, {0xFFFFFFFFu, 6}, {0x106, 2}};
#define BAD_CAPACITIES (sizeof(k_bad_capacities) / sizeof(k_bad_capacities[0]))

/* ---- Gen 4 fixtures ------------------------------------------------------ */

/* Heap placement chosen by the fixture; the games decide this at run time. */
#define G4_SAVE 0x02271000u
#define G4_FIELD 0x02300000u
#define G4_PROCESS 0x02300200u
#define G4_APP 0x02300300u
#define G4_SYSTEM 0x02301000u
#define G4_CONTEXT 0x02304000u

/* Authored independently of the production layouts. */
typedef struct {
    NdsGen4Variant variant;
    uint32_t save_ptr, field_ptr, battle_template;
    uint32_t body, table, box_first, box_stride;
    int field_page, box_page;
    bool kanto;
} G4Game;

static const G4Game k_g4_games[] = {
    {NDS_GEN4_DIAMOND_US, 0x021C59C8, 0x021C5A08, 0x020F2D94, 0x214, 0x20224, 4, 4080, 6, 35, false},
    {NDS_GEN4_PEARL_US, 0x021C59C8, 0x021C5A08, 0x020F2D94, 0x214, 0x20224, 4, 4080, 6, 35, false},
    {NDS_GEN4_PLATINUM_US, 0x021C0794, 0x021C07DC, 0x020EA358, 0x14, 0x20024, 4, 4080, 6, 37, false},
    {NDS_GEN4_RENEGADE_PLATINUM, 0x021C0794, 0x021C07DC, 0x020EA358, 0x14, 0x20024, 4, 4080, 6, 37, false},
    {NDS_GEN4_PLATINUM_KAIZO, 0x021C0794, 0x021C07DC, 0x020EA358, 0x14, 0x20024, 4, 4080, 6, 37, false},
    {NDS_GEN4_HEARTGOLD_US, 0x021D2228, 0x021D4158, 0x020FA484, 0x10, 0x23014, 0, 4096, 5, 41, true},
    {NDS_GEN4_SOULSILVER_US, 0x021D2228, 0x021D4158, 0x020FA484, 0x10, 0x23014, 0, 4096, 5, 41, true},
    {NDS_GEN4_SACRED_GOLD_STORM_SILVER, 0x021D2228, 0x021D4158, 0x020FA484, 0x10, 0x23014, 0, 4096, 5, 41, true},
};
#define G4_GAMES (sizeof(k_g4_games) / sizeof(k_g4_games[0]))
#define G4_PT (&k_g4_games[2])

#define PAGE_PLAYER 0x5Cu
#define PAGE_PARTY 0xA0u
#define PAGE_FIELD 0x1000u
#define PAGE_BOXES 0xD000u

static uint32_t g4_page(const G4Game* g, uint32_t page)
{
    return G4_SAVE + g->body + page;
}

static uint32_t g4_box_slot(const G4Game* g, int box, int slot)
{
    return g4_page(g, PAGE_BOXES) + g->box_first + (uint32_t)box * g->box_stride +
           (uint32_t)slot * 136u;
}

static void g4_page_entry(const G4Game* g, int id, uint32_t size, uint32_t offset)
{
    uint32_t e = G4_SAVE + g->table + (uint32_t)id * 16u;
    w32(e, (uint32_t)id);
    w32(e + 4, size);
    w32(e + 8, offset);
}

static void g4_put_party(const G4Game* g, int count)
{
    uint32_t party = g4_page(g, PAGE_PARTY);
    w32(party, 6);
    w32(party + 4, (uint32_t)count);
    for (int i = 0; i < 6; i++) {
        Mon m = sample_mon(4, i);
        uint8_t* p = at(party + 8 + 236u * (uint32_t)i);
        if (i < count) encode(&m, p, 236);
        else encode_empty(p, 236);
    }
}

static void g4_setup(const G4Game* g)
{
    ram_reset();
    w32(g->save_ptr, G4_SAVE);
    g4_page_entry(g, 1, 0x2C, PAGE_PLAYER);
    g4_page_entry(g, 2, 1424, PAGE_PARTY);
    g4_page_entry(g, g->field_page, 0xA0, PAGE_FIELD);
    g4_page_entry(g, g->box_page, 0x12300, PAGE_BOXES);
    g4_put_party(g, 6);
    for (int box = 0; box < 18; box++) {
        for (int slot = 0; slot < 30; slot++) encode_empty(at(g4_box_slot(g, box, slot)), 136);
    }
    uint8_t* trainer = at(g4_page(g, PAGE_PLAYER)) + 4;
    p16(trainer + 0x10, 12345);
    p16(trainer + 0x12, 54321);
    trainer[0x18] = 1;
    trainer[0x1A] = 0xA5;
    trainer[0x1F] = 0x3C;
    uint8_t* location = at(g4_page(g, PAGE_FIELD));
    p32(location, 411);
    p32(location + 4, 0xFFFFFFFFu);
    p32(location + 8, 123);
    p32(location + 12, 0xFFFFFFF0u);
    w32(g->field_ptr, G4_FIELD);
    w32(G4_FIELD, G4_PROCESS);
    /* child == NULL: overworld */
}

static bool g4_party(const G4Game* g, NdsPartySnapshot* out)
{
    memset(out, 0xEE, sizeof(*out));
    g_ram.calls = 0;
    return nds_gen4_read_party(ram_read, &g_ram, nds_gen4_layout(g->variant), out);
}

static bool g4_battle(const G4Game* g, NdsBattleSnapshot* out)
{
    memset(out, 0xEE, sizeof(*out));
    g_ram.calls = 0;
    return nds_gen4_read_battle(ram_read, &g_ram, nds_gen4_layout(g->variant), out);
}

static void test_g4_storage(const G4Game* g)
{
    const NdsGen4Layout* layout = nds_gen4_layout(g->variant);
    NdsPartySnapshot party;
    static NdsBoxSnapshot box;
    NdsGen4Progress progress;

    g4_setup(g);
    CHECK(g4_party(g, &party) && party.count == 6);
    for (int i = 0; i < 6; i++) {
        Mon m = sample_mon(4, i);
        check_mon(&party.members[i], &m, true);
    }
    g4_put_party(g, 2);
    CHECK(g4_party(g, &party) && party.count == 2 && party.members[1].present);
    CHECK(all_zero(&party.members[2], 4 * sizeof(NdsPokemon)));

    Mon first = sample_mon(4, 3), last = sample_mon(4, 4);
    encode(&first, at(g4_box_slot(g, 0, 0)), 136);
    encode(&last, at(g4_box_slot(g, 17, 29)), 136);
    CHECK(nds_gen4_read_box(ram_read, &g_ram, layout, 0, &box) && box.occupied == 1);
    check_mon(&box.slots[0], &first, false);
    CHECK(box.box_index == 0 && all_zero(&box.slots[1], 29 * sizeof(NdsPokemon)));
    CHECK(nds_gen4_read_box(ram_read, &g_ram, layout, 17, &box) && box.occupied == 1);
    check_mon(&box.slots[29], &last, false);
    CHECK(nds_gen4_read_box(ram_read, &g_ram, layout, 9, &box) && box.occupied == 0 &&
          box.box_index == 9);
    CHECK(!nds_gen4_read_box(ram_read, &g_ram, layout, 18, &box) && all_zero(&box, sizeof(box)));

    CHECK(nds_gen4_read_progress(ram_read, &g_ram, layout, &progress));
    CHECK(progress.trainer_id == 12345 && progress.trainer_secret_id == 54321);
    CHECK(progress.badges_mask == 0xA5 && progress.kanto_badges_mask == (g->kanto ? 0x3C : 0));
    CHECK(progress.map_id == 411 && progress.x == 123 && progress.z == -16);
    CHECK(g_ram.out_of_range == 0);
}

static void test_g4_storage_rejection(void)
{
    const G4Game* g = G4_PT;
    const NdsGen4Layout* layout = nds_gen4_layout(g->variant);
    NdsPartySnapshot party;
    static NdsBoxSnapshot box;
    NdsGen4Progress progress;

    static const uint32_t bad_pointers[] = {0,           0x01FFFFFCu, 0x02400000u, G4_SAVE + 1,
                                            G4_SAVE + 2, 0xFFFFFFFCu, 0x023FFFFCu, 0x80000000u};
    for (size_t i = 0; i < sizeof(bad_pointers) / sizeof(bad_pointers[0]); i++) {
        g4_setup(g);
        w32(g->save_ptr, bad_pointers[i]);
        CHECK(!g4_party(g, &party) && all_zero(&party, sizeof(party)));
        memset(&box, 0xEE, sizeof(box));
        CHECK(!nds_gen4_read_box(ram_read, &g_ram, layout, 0, &box) && all_zero(&box, sizeof(box)));
        memset(&progress, 0xEE, sizeof(progress));
        CHECK(!nds_gen4_read_progress(ram_read, &g_ram, layout, &progress) &&
              all_zero(&progress, sizeof(progress)));
        CHECK(g_ram.out_of_range == 0);
    }

    /* Page-table entries: wrong id, undersized, past the body, misaligned. */
    uint32_t entry = G4_SAVE + g->table + 2 * 16;
    static const uint32_t bad_entries[][3] = {{3, 1424, PAGE_PARTY},      {2, 1423, PAGE_PARTY},
                                              {2, 1424, 0x20000 - 1420},  {2, 1424, 0xFFFFFFF0u},
                                              {2, 0xFFFFFFFFu, PAGE_PARTY}, {2, 1424, PAGE_PARTY + 2}};
    for (size_t i = 0; i < sizeof(bad_entries) / sizeof(bad_entries[0]); i++) {
        g4_setup(g);
        w32(entry, bad_entries[i][0]);
        w32(entry + 4, bad_entries[i][1]);
        w32(entry + 8, bad_entries[i][2]);
        CHECK(!g4_party(g, &party) && all_zero(&party, sizeof(party)));
    }

    uint32_t address = g4_page(g, PAGE_PARTY);
    g4_setup(g);
    w32(address + 4, 7);
    CHECK(!g4_party(g, &party) && all_zero(&party, sizeof(party)));
    w32(address + 4, 0xFFFFFFFFu);
    CHECK(!g4_party(g, &party));
    w32(address + 4, 0);
    CHECK(g4_party(g, &party) && party.count == 0);
    w32(address, 0); /* cleared RAM is not an empty party */
    CHECK(!g4_party(g, &party));
    for (size_t i = 0; i < BAD_CAPACITIES; i++) {
        g4_put_party(g, (int)k_bad_capacities[i][1]);
        CHECK(g4_party(g, &party) && party.count == k_bad_capacities[i][1]);
        w32(address, k_bad_capacities[i][0]);
        CHECK(!g4_party(g, &party) && all_zero(&party, sizeof(party)));
    }

    g4_put_party(g, 5);
    w32(address + 4, 6); /* count claims a slot that is empty */
    CHECK(!g4_party(g, &party) && all_zero(&party, sizeof(party)));
    g4_put_party(g, 6);
    *at(address + 8 + 236 * 5 + 40) ^= 1; /* corrupt only the last member */
    CHECK(!g4_party(g, &party) && all_zero(&party, sizeof(party)));

    g4_setup(g);
    Mon m = sample_mon(4, 0);
    encode(&m, at(g4_box_slot(g, 2, 5)), 136);
    *at(g4_box_slot(g, 2, 5) + 50) ^= 1;
    memset(&box, 0xEE, sizeof(box));
    CHECK(!nds_gen4_read_box(ram_read, &g_ram, layout, 2, &box) && all_zero(&box, sizeof(box)));
    CHECK(nds_gen4_read_box(ram_read, &g_ram, layout, 3, &box));

    at(g4_page(g, PAGE_PLAYER))[4 + 0x18] = 2;
    CHECK(!nds_gen4_read_progress(ram_read, &g_ram, layout, &progress));
    at(g4_page(g, PAGE_PLAYER))[4 + 0x18] = 0;
    CHECK(nds_gen4_read_progress(ram_read, &g_ram, layout, &progress));
    w32(g4_page(g, PAGE_FIELD), 0x10000);
    CHECK(!nds_gen4_read_progress(ram_read, &g_ram, layout, &progress) &&
          all_zero(&progress, sizeof(progress)));

    CHECK(nds_gen4_layout((NdsGen4Variant)99) == NULL);
    CHECK(!nds_gen4_read_party(ram_read, &g_ram, NULL, &party) && all_zero(&party, sizeof(party)));
    CHECK(!nds_gen4_read_box(ram_read, &g_ram, NULL, 0, &box));
    CHECK(!nds_gen4_read_progress(ram_read, &g_ram, NULL, &progress));
    CHECK(!nds_gen4_read_party(NULL, NULL, layout, &party));
    CHECK(!nds_gen4_read_party(ram_read, &g_ram, layout, NULL));
}

typedef struct {
    uint16_t species, item;
    uint8_t ability, type1, type2, form, level, gender;
    bool shiny;
    uint32_t hp, max_hp, status, status2, substitute_hp;
    uint8_t stages[8]; /* HP(unused) Atk Def Spe SpA SpD Acc Eva */
} Fighter;

static Fighter sample_fighter(int n)
{
    Fighter f;
    memset(&f, 0, sizeof(f));
    f.species = (uint16_t)(445 + n);
    f.item = (uint16_t)(270 + n);
    f.ability = (uint8_t)(24 + n);
    f.type1 = 16;
    f.type2 = 4;
    f.level = (uint8_t)(78 - n);
    f.gender = (uint8_t)(n & 1);
    f.max_hp = 320;
    f.hp = 200u + (uint32_t)n;
    memset(f.stages, 6, 8);
    return f;
}

static void g4_put_fighter(uint32_t context, int position, const Fighter* f)
{
    uint8_t* p = at(context + 0x2D40u + 0xC0u * (uint32_t)position);
    memset(p, 0, 0xC0);
    p16(p, f->species);
    for (int i = 0; i < 5; i++) p16(p + 2 + 2 * i, 150u + (uint32_t)i);
    for (int i = 0; i < 4; i++) {
        p16(p + 0x0C + 2 * i, 400u + (uint32_t)i);
        p[0x2C + i] = (uint8_t)(10 + i);
    }
    memcpy(p + 0x18, f->stages, 8);
    p[0x24] = f->type1;
    p[0x25] = f->type2;
    p[0x26] = (uint8_t)(f->form | (f->shiny ? 0x20 : 0));
    p[0x27] = f->ability;
    p[0x34] = f->level;
    p32(p + 0x4C, f->hp);
    p32(p + 0x50, f->max_hp);
    p32(p + 0x6C, f->status);
    p32(p + 0x70, f->status2);
    p16(p + 0x78, f->item);
    p[0x7E] = (uint8_t)(f->gender | 0x10); /* high nibble: OT gender */
    p32(p + 0xA0, f->substitute_hp);
}

static void g4_start_battle(const G4Game* g, bool doubles)
{
    static const uint32_t tmpl[4] = {0x0203D1B9u, 0x0203D1BDu, 0x0203D1D1u, 16};
    g4_setup(g);
    for (uint32_t i = 0; i < 4; i++) {
        w32(g->battle_template + 4 * i, tmpl[i]);
        w32(G4_APP + 4 * i, tmpl[i]);
    }
    w32(G4_PROCESS + 4, G4_APP);
    w32(G4_APP + 0x10, 2);
    w32(G4_APP + 0x14, 9);
    w32(G4_APP + 0x1C, G4_SYSTEM);
    w32(G4_SYSTEM + 0x2C, doubles ? 3 : 1);
    w32(G4_SYSTEM + 0x30, G4_CONTEXT);
    w32(G4_SYSTEM + 0x44, doubles ? 4 : 2);
    for (int i = 0; i < (doubles ? 4 : 2); i++) {
        Fighter f = sample_fighter(i);
        g4_put_fighter(G4_CONTEXT, i, &f);
        *at(G4_CONTEXT + 0x219Cu + (uint32_t)i) = (uint8_t)(i / 2);
    }
}

static void test_g4_battle_modes(const G4Game* g)
{
    NdsBattleSnapshot b;
    g4_setup(g);
    CHECK(g4_battle(g, &b) && all_zero(&b, sizeof(b))); /* overworld */

    g4_start_battle(g, false);
    CHECK(g4_battle(g, &b) && b.in_battle && !b.is_doubles && b.battler_count == 2);
    const NdsBattler* p = &b.battlers[0];
    CHECK(p->present && p->side == 0 && b.battlers[1].side == 1);
    CHECK(p->species == 445 && b.battlers[1].species == 446);
    CHECK(p->held_item == 270 && p->ability == 24 && p->type1 == 16 && p->type2 == 4);
    CHECK(p->level == 78 && p->gender == 0 && b.battlers[1].gender == 1 && !p->is_shiny);
    CHECK(p->current_hp == 200 && p->max_hp == 320);
    CHECK(p->attack == 150 && p->defense == 151 && p->speed == 152 && p->sp_attack == 153 &&
          p->sp_defense == 154);
    CHECK(p->moves[0] == 400 && p->moves[3] == 403 && p->pp[0] == 10 && p->pp[3] == 13);
    NdsStatStages neutral;
    memset(&neutral, 0, sizeof(neutral));
    CHECK(memcmp(&p->stages, &neutral, sizeof(neutral)) == 0);
    CHECK(!p->transformed && !p->substitute && !p->illusion && p->status.raw == 0);
    CHECK(b.weather == NDS_WEATHER_NONE && b.trick_room_turns == 0 && b.gravity_turns == 0);
    CHECK(all_zero(b.sides, sizeof(b.sides)) && all_zero(&b.battlers[2], 2 * sizeof(NdsBattler)));

    g4_start_battle(g, true);
    CHECK(g4_battle(g, &b) && b.in_battle && b.is_doubles && b.battler_count == 4);
    for (int i = 0; i < 4; i++) {
        CHECK(b.battlers[i].present && b.battlers[i].side == (i & 1) &&
              b.battlers[i].party_slot == i / 2 && b.battlers[i].species == 445 + i);
    }
    CHECK(g_ram.out_of_range == 0);
}

static void test_g4_battle_state(void)
{
    const G4Game* g = G4_PT;
    const uint32_t field = G4_CONTEXT + 0x180, turns = field + 4;
    const uint32_t side0 = G4_CONTEXT + 0x1BC, side1 = side0 + 4;
    const uint32_t screens0 = G4_CONTEXT + 0x1C4, screens1 = screens0 + 8;
    NdsBattleSnapshot b;

    /* Transform, Substitute, stages, status. */
    g4_start_battle(g, false);
    Fighter f = sample_fighter(0);
    f.species = 151;
    f.form = 27;
    f.shiny = true;
    f.gender = 2;
    f.status = (1u << 7) | (3u << 8);
    f.status2 = (1u << 21) | (1u << 24);
    f.substitute_hp = 80;
    static const uint8_t stages[8] = {6, 12, 0, 7, 5, 8, 4, 9};
    memcpy(f.stages, stages, 8);
    g4_put_fighter(G4_CONTEXT, 0, &f);
    f = sample_fighter(1);
    f.substitute_hp = 55; /* stale value: the Substitute flag is clear */
    f.hp = 0;
    f.status = 2;
    g4_put_fighter(G4_CONTEXT, 1, &f);
    CHECK(g4_battle(g, &b));
    const NdsBattler* p = &b.battlers[0];
    CHECK(p->transformed && p->substitute && p->substitute_hp == 80 && p->species == 151);
    CHECK(p->volatile_raw == ((1u << 21) | (1u << 24)));
    CHECK(p->form == 27 && p->is_shiny && p->gender == NDS_GENDER_NONE);
    CHECK(p->status.badly_poisoned && !p->status.poisoned && p->status.sleep_turns == 0);
    CHECK(p->stages.attack == 6 && p->stages.defense == -6 && p->stages.speed == 1 &&
          p->stages.sp_attack == -1 && p->stages.sp_defense == 2 && p->stages.accuracy == -2 &&
          p->stages.evasion == 3);
    CHECK(!b.battlers[1].substitute && b.battlers[1].substitute_hp == 0);
    CHECK(b.battlers[1].present && b.battlers[1].current_hp == 0 &&
          b.battlers[1].status.sleep_turns == 2);

    /* A 178 HP Substitute from Blissey, Baton Passed to a 1 HP Shedinja. The
     * field is 32 bits wide; anything that fits the 16-bit output is kept. */
    static const uint32_t passed_hp[] = {178, 1, 0xFFFF};
    for (size_t i = 0; i < 3; i++) {
        g4_start_battle(g, false);
        f = sample_fighter(0);
        f.species = 292;
        f.hp = f.max_hp = 1;
        f.status2 = 1u << 24;
        f.substitute_hp = passed_hp[i];
        g4_put_fighter(G4_CONTEXT, 0, &f);
        CHECK(g4_battle(g, &b) && b.battlers[0].species == 292 && b.battlers[0].max_hp == 1);
        CHECK(b.battlers[0].substitute && b.battlers[0].substitute_hp == passed_hp[i]);
    }

    /* Weather pairs, fog, and the counter being meaningful only when temporary. */
    static const NdsWeather kinds[] = {NDS_WEATHER_RAIN, NDS_WEATHER_SANDSTORM, NDS_WEATHER_SUN,
                                       NDS_WEATHER_HAIL};
    w32(turns, 4);
    for (int i = 0; i < 8; i++) {
        w32(field, 1u << i);
        CHECK(g4_battle(g, &b) && b.weather == kinds[i / 2]);
        CHECK(b.weather_permanent == (i & 1) && b.weather_turns == ((i & 1) ? 0u : 4u));
    }
    w32(field, 1u << 15);
    CHECK(g4_battle(g, &b) && b.weather == NDS_WEATHER_FOG && b.weather_permanent);
    w32(field, (1u << 0) | (1u << 4)); /* rain and sun together */
    CHECK(!g4_battle(g, &b) && all_zero(&b, sizeof(b)));
    w32(field, (5u << 12) | (3u << 16) | (0xFu << 8));
    CHECK(g4_battle(g, &b) && b.gravity_turns == 5 && b.trick_room_turns == 3 &&
          b.weather == NDS_WEATHER_NONE && b.weather_turns == 0);

    /* Player: Reflect 4, Light Screen 7, Tailwind 3, Stealth Rock, 3 Spikes.
     * Opponent: Safeguard 5, Mist 2, Lucky Chant 5, 2 Toxic Spikes. */
    w32(side0, (1u << 0) | (1u << 1) | (1u << 2) | (1u << 7) | (3u << 8));
    w32(screens0, 1u | (4u << 2) | (1u << 5) | (7u << 7));
    w32(screens0 + 4, 3);
    w32(side1, (1u << 3) | (1u << 6) | (1u << 10) | (5u << 12));
    w32(screens1, (3u << 2) | (2u << 12) | (5u << 17)); /* Reflect counter is stale */
    w32(screens1 + 4, 2u << 2);
    CHECK(g4_battle(g, &b));
    const NdsSideState *s = &b.sides[0], *o = &b.sides[1];
    CHECK(s->reflect && s->reflect_turns == 4 && s->light_screen && s->light_screen_turns == 7);
    CHECK(s->tailwind_turns == 3 && s->stealth_rock && s->spikes_layers == 3);
    CHECK(!s->safeguard && !s->mist && s->lucky_chant_turns == 0 && s->toxic_spikes_layers == 0);
    CHECK(o->safeguard && o->safeguard_turns == 5 && o->mist && o->mist_turns == 2);
    CHECK(o->lucky_chant_turns == 5 && o->toxic_spikes_layers == 2 && o->spikes_layers == 0);
    CHECK(!o->reflect && o->reflect_turns == 0 && !o->light_screen && !o->stealth_rock);
    w32(screens1 + 4, 3u << 2);
    CHECK(!g4_battle(g, &b) && all_zero(&b, sizeof(b)));

    /* Doubles with one position gone: never filled, or fainted for good. */
    g4_start_battle(g, true);
    memset(at(G4_CONTEXT + 0x2D40u + 3 * 0xC0u), 0, 0xC0);
    f = sample_fighter(2);
    f.hp = 0;
    g4_put_fighter(G4_CONTEXT, 2, &f);
    *at(G4_CONTEXT + 0x219Eu) = 6;
    CHECK(g4_battle(g, &b) && b.battler_count == 4 && b.battlers[0].present);
    CHECK(all_zero(&b.battlers[2], 2 * sizeof(NdsBattler)));
    memset(at(G4_CONTEXT + 0x2D40u + 0xC0u), 0, 0xC0); /* no opponent left at all */
    CHECK(!g4_battle(g, &b) && all_zero(&b, sizeof(b)));
}

static void test_g4_battle_rejection(void)
{
    const G4Game* g = G4_PT;
    NdsBattleSnapshot b;

    /* Not in a running battle: a clean "no", not an error. */
    g4_start_battle(g, false);
    w32(g->field_ptr, 0);
    CHECK(g4_battle(g, &b) && all_zero(&b, sizeof(b)));
    for (int word = 0; word < 4; word++) { /* a different application */
        g4_start_battle(g, false);
        *at(G4_APP + 4u * (uint32_t)word) ^= 4;
        CHECK(g4_battle(g, &b) && all_zero(&b, sizeof(b)));
    }
    for (uint32_t state = 0; state < 16; state++) {
        g4_start_battle(g, false);
        w32(G4_APP + 0x14, state);
        CHECK(g4_battle(g, &b) && b.in_battle == (state == 9));
    }

    /* Every pointer hop, with null / low / high / misaligned targets. */
    static const uint32_t bad[] = {0, 0x01FFFFFCu, 0x02400000u, 0x02301002u, 0xFFFFFFFCu};
    const uint32_t hops[] = {g->field_ptr, G4_FIELD, G4_PROCESS + 4, G4_APP + 0x1C,
                             G4_SYSTEM + 0x30};
    for (size_t h = 0; h < 5; h++) {
        for (size_t i = 0; i < 5; i++) {
            bool no_battle = bad[i] == 0 && (h == 0 || h == 2); /* NULL is meaningful there */
            g4_start_battle(g, false);
            w32(hops[h], bad[i]);
            CHECK(g4_battle(g, &b) == no_battle && all_zero(&b, sizeof(b)));
            CHECK(g_ram.out_of_range == 0);
        }
    }
    g4_start_battle(g, false);
    w32(G4_SYSTEM + 0x30, 0x023FF000u); /* context runs past the end of RAM */
    CHECK(!g4_battle(g, &b) && all_zero(&b, sizeof(b)) && g_ram.out_of_range == 0);
    g4_start_battle(g, false);
    memset(at(g->battle_template), 0, 16); /* unloaded game: template must not match zeros */
    memset(at(G4_APP), 0, 16);
    CHECK(!g4_battle(g, &b));

    /* Unsupported battle types and battler-count mismatches. */
    static const uint32_t types[][2] = {{1u << 2, 2}, {1u << 5, 2}, {1u << 9, 2}, {1, 4},
                                        {3, 2},       {1, 3},       {3, 0xFFFFFFFFu}};
    for (size_t i = 0; i < sizeof(types) / sizeof(types[0]); i++) {
        g4_start_battle(g, true);
        w32(G4_SYSTEM + 0x2C, types[i][0]);
        w32(G4_SYSTEM + 0x44, types[i][1]);
        CHECK(!g4_battle(g, &b) && all_zero(&b, sizeof(b)));
    }

    /* Out-of-range battler fields. */
    for (int k = 0; k < 15; k++) {
        g4_start_battle(g, false);
        Fighter f = sample_fighter(1);
        switch (k) {
        case 0: f.species = 494; break;
        case 1: f.level = 0; break;
        case 2: f.level = 101; break;
        case 3: f.hp = f.max_hp + 1; break;
        case 4: f.hp = 0xFFFFFFFFu; break; /* signed -1 */
        case 5: f.max_hp = 0x10000; break;
        case 6: f.hp = f.max_hp = 0; break;
        case 7: f.type1 = 18; break;
        case 8: f.type2 = 18; break;
        case 9: f.gender = 3; break;
        case 10: f.stages[1] = 13; break;
        case 11: f.stages[7] = 0xFF; break;
        case 12: f.status2 = 1u << 24; f.substitute_hp = 0x10000; break;
        case 13: f.status2 = 1u << 24; f.substitute_hp = 0xFFFFFFFFu; break; /* signed -1 */
        default: f.status2 = 1u << 24; f.substitute_hp = 0; break; /* active but broken */
        }
        g4_put_fighter(G4_CONTEXT, 1, &f);
        CHECK(!g4_battle(g, &b) && all_zero(&b, sizeof(b)));
    }
    g4_start_battle(g, false);
    for (uint32_t s = 0; s < 5; s++) { /* no stat can be 0 */
        g4_start_battle(g, false);
        p16(at(G4_CONTEXT + 0x2D40u + 2 + 2 * s), 0);
        CHECK(!g4_battle(g, &b) && all_zero(&b, sizeof(b)));
    }
    g4_start_battle(g, false);
    *at(G4_CONTEXT + 0x219Cu) = 6; /* a healthy battler must have a party slot */
    CHECK(!g4_battle(g, &b));
    g4_start_battle(g, false);
    p16(at(G4_CONTEXT + 0x2D40u + 0x0C), 468);
    CHECK(!g4_battle(g, &b));
    g4_start_battle(g, false);
    *at(G4_CONTEXT + 0x2D40u + 0x17) |= 0x40; /* Egg flag */
    CHECK(!g4_battle(g, &b));

    g4_start_battle(g, false);
    CHECK(!nds_gen4_read_battle(ram_read, &g_ram, NULL, &b) && all_zero(&b, sizeof(b)));
    CHECK(!nds_gen4_read_battle(NULL, NULL, nds_gen4_layout(g->variant), &b));
    CHECK(!nds_gen4_read_battle(ram_read, &g_ram, nds_gen4_layout(g->variant), NULL));
}

static void test_g4_custom_layout(void)
{
    /* A hack that moved the save pointer and enlarged its move table. */
    NdsGen4Layout custom = *nds_gen4_layout(NDS_GEN4_SACRED_GOLD_STORM_SILVER);
    const G4Game* g = &k_g4_games[7];
    const uint32_t shift = 0x400;
    NdsPartySnapshot party;
    static NdsBoxSnapshot box;
    NdsBattleSnapshot b;
    g4_start_battle(g, false);
    w32(g->save_ptr, 0);
    w32(0x021D3000u, G4_SAVE);
    memmove(at(G4_CONTEXT + 0x2D40u + shift), at(G4_CONTEXT + 0x2D40u), 4 * 0xC0);
    memset(at(G4_CONTEXT + 0x2D40u), 0, 0xC0);
    memmove(at(G4_CONTEXT + 0x219Cu + shift), at(G4_CONTEXT + 0x219Cu), 4);
    CHECK(!nds_gen4_read_party(ram_read, &g_ram, &custom, &party));
    CHECK(!nds_gen4_read_battle(ram_read, &g_ram, &custom, &b));
    custom.save_data_ptr = 0x021D3000u;
    custom.battle_mons_offset += shift;
    custom.selected_slots_offset += shift;
    CHECK(nds_gen4_read_party(ram_read, &g_ram, &custom, &party) && party.count == 6);
    CHECK(nds_gen4_read_battle(ram_read, &g_ram, &custom, &b) && b.battlers[0].species == 445);

    /* Nonsense overrides must fail without an out-of-range callback. */
    for (int k = 0; k < 10; k++) {
        NdsGen4Layout bad = custom;
        switch (k) {
        case 0: bad.save_data_ptr = 0x021D3001u; break;
        case 1: bad.save_page_table_offset = 0xFFFFFFF0u; break;
        case 2: bad.save_body_offset = 0xFFFFFFF0u; break;
        case 3: bad.box_stride = 4079; break;
        case 4: bad.box_stride = 0xFFFFFFFFu; break;
        case 5: bad.box_records_offset = 0xFFFFFFFFu; break;
        case 6: bad.battle_mons_offset = 0xFFFFFFFFu; break;
        case 7: bad.field_conditions_offset = 0x3FFFFFu; break;
        case 8: bad.selected_slots_offset = 0xFFFFFFFFu; break;
        default: bad.battle_template = 0; break;
        }
        if (k < 3) CHECK(!nds_gen4_read_party(ram_read, &g_ram, &bad, &party));
        else if (k < 6) CHECK(!nds_gen4_read_box(ram_read, &g_ram, &bad, 17, &box));
        else CHECK(!nds_gen4_read_battle(ram_read, &g_ram, &bad, &b));
    }

    /* Combined overrides that wrap back onto box 0 in 32-bit arithmetic: with a
     * matching page entry, box 0 would be returned labelled as `box_index`. */
    static const struct {
        uint32_t body_bytes, records_offset, stride;
        uint8_t box_index;
    } wraps[] = {
        {0xFFFFFFFFu, 0xFFFFF000u, 0x1000, 1},
        {0xFFFFFFFFu, 0xFFFFE000u, 0x1000, 2},
        {0xFFFFFFFFu, 0xFFFEF000u, 0x1000, 17},
        {0xFFFFFFFFu, 0x20000000u, 0x0E000000u, 16},
        {0x400000, 0xFFFFF000u, 0x1000, 1},
        {0x23000, 0xFFFFF000u, 0x1000, 1},
        {0x23000, 0xFFFFF010u, 0x1000, 0}, /* only offset + box size wraps, to 0 */
        {0x23000, 0x22011, 0x1000, 0}, /* one byte past the body, no wrap */
        {0, 0, 0x1000, 0},
    };
    g4_setup(g);
    Mon first = sample_mon(4, 3);
    encode(&first, at(g4_box_slot(g, 0, 0)), 136);
    for (size_t i = 0; i < sizeof(wraps) / sizeof(wraps[0]); i++) {
        NdsGen4Layout bad = *nds_gen4_layout(g->variant);
        CHECK(nds_gen4_read_box(ram_read, &g_ram, &bad, 0, &box) && box.occupied == 1);
        bad.save_body_bytes = wraps[i].body_bytes;
        bad.box_records_offset = wraps[i].records_offset;
        bad.box_stride = wraps[i].stride;
        memset(&box, 0xEE, sizeof(box));
        CHECK(!nds_gen4_read_box(ram_read, &g_ram, &bad, wraps[i].box_index, &box) &&
              all_zero(&box, sizeof(box)));
    }
    /* The whole body must fit in RAM, whatever the page entry says. */
    static const uint32_t bodies[] = {0, 0x200000, 0x400000, 0x400001, 0xFFFFFFFFu};
    for (size_t i = 0; i < sizeof(bodies) / sizeof(bodies[0]); i++) {
        NdsGen4Layout bad = *nds_gen4_layout(g->variant);
        NdsGen4Progress progress;
        bad.save_body_bytes = bodies[i];
        CHECK(!nds_gen4_read_party(ram_read, &g_ram, &bad, &party));
        CHECK(!nds_gen4_read_box(ram_read, &g_ram, &bad, 0, &box));
        CHECK(!nds_gen4_read_progress(ram_read, &g_ram, &bad, &progress));
    }
    CHECK(g_ram.out_of_range == 0);
}

/* Fails, then tears, every single callback of one read in turn. */
#define SWEEP(expr, object) \
    do { \
        g_ram.calls = 0; \
        CHECK(expr); \
        int sweep_total = g_ram.calls; \
        CHECK(sweep_total > 0); \
        for (int sweep = 0; sweep < 2 * sweep_total; sweep++) { \
            g_ram.calls = 0; \
            g_ram.fail_at_call = sweep < sweep_total ? sweep : -1; \
            g_ram.torn_at_call = sweep < sweep_total ? -1 : sweep - sweep_total; \
            memset(&(object), 0xEE, sizeof(object)); \
            CHECK(!(expr)); \
            CHECK(all_zero(&(object), sizeof(object))); \
        } \
        g_ram.fail_at_call = g_ram.torn_at_call = -1; \
        CHECK(g_ram.out_of_range == 0); \
    } while (0)

static void test_g4_fault_sweep(void)
{
    const G4Game* g = G4_PT;
    const NdsGen4Layout* layout = nds_gen4_layout(g->variant);
    NdsPartySnapshot party;
    static NdsBoxSnapshot box;
    NdsGen4Progress progress;
    NdsBattleSnapshot b;
    g4_start_battle(g, true);
    SWEEP(nds_gen4_read_party(ram_read, &g_ram, layout, &party), party);
    SWEEP(nds_gen4_read_box(ram_read, &g_ram, layout, 4, &box), box);
    SWEEP(nds_gen4_read_progress(ram_read, &g_ram, layout, &progress), progress);
    SWEEP(nds_gen4_read_battle(ram_read, &g_ram, layout, &b), b);
}

/* Moves the heap object behind `pointer` after `after` callbacks, leaving the
 * old copy intact: each individual read is consistent, the chain is not. */
typedef struct {
    uint32_t pointer, new_value;
    int after, seen;
} Relocation;

static bool relocating_read(void* user, uint32_t address, void* out, size_t length)
{
    Relocation* r = (Relocation*)user;
    if (r->seen++ == r->after) w32(r->pointer, r->new_value);
    return ram_read(&g_ram, address, out, length);
}

static void test_g4_relocation(void)
{
    const G4Game* g = G4_PT;
    const NdsGen4Layout* layout = nds_gen4_layout(g->variant);
    NdsPartySnapshot party;
    NdsBattleSnapshot b;
    g4_setup(g);
    g_ram.calls = 0;
    CHECK(nds_gen4_read_party(ram_read, &g_ram, layout, &party));
    /* An identical SaveData elsewhere: only the final address check can object. */
    memcpy(at(G4_SAVE + 0x24000u), at(G4_SAVE), 0x24000);
    Relocation r = {g->save_ptr, G4_SAVE + 0x24000u, 5, 0};
    CHECK(!nds_gen4_read_party(relocating_read, &r, layout, &party) &&
          all_zero(&party, sizeof(party)));

    /* Only the field page moves, through its own page-table entry, once the old
     * location bytes have been read; the player page still resolves. */
    NdsGen4Progress progress;
    const uint32_t field_entry = G4_SAVE + g->table + (uint32_t)g->field_page * 16u;
    g4_setup(g);
    memcpy(at(g4_page(g, PAGE_FIELD + 0x400)), at(g4_page(g, PAGE_FIELD)), 0xA0);
    w32(g4_page(g, PAGE_FIELD + 0x400), 412);
    r = (Relocation){field_entry + 8, PAGE_FIELD + 0x400, 12, 0};
    memset(&progress, 0xEE, sizeof(progress));
    CHECK(!nds_gen4_read_progress(relocating_read, &r, layout, &progress) &&
          all_zero(&progress, sizeof(progress)));
    CHECK(r.seen > r.after);
    CHECK(nds_gen4_read_progress(ram_read, &g_ram, layout, &progress) && progress.map_id == 412);
    /* At every other moment too, never the old map: either new or rejected. */
    for (int after = 0; after < 16; after++) {
        w32(field_entry + 8, PAGE_FIELD);
        r = (Relocation){field_entry + 8, PAGE_FIELD + 0x400, after, 0};
        CHECK(!nds_gen4_read_progress(relocating_read, &r, layout, &progress) ||
              progress.map_id == 412);
    }

    g4_start_battle(g, false);
    memcpy(at(G4_CONTEXT + 0x8000u), at(G4_CONTEXT), 0x4000);
    r = (Relocation){G4_SYSTEM + 0x30, G4_CONTEXT + 0x8000u, 24, 0};
    CHECK(!nds_gen4_read_battle(relocating_read, &r, layout, &b) && all_zero(&b, sizeof(b)));
    CHECK(r.seen > r.after);
    CHECK(nds_gen4_read_battle(ram_read, &g_ram, layout, &b) && b.in_battle);
}

/* ---- Gen 5 fixtures ------------------------------------------------------ */

typedef struct {
    NdsGen5Variant variant;
    uint32_t first_party_mon, badges; /* absolute addresses */
} G5Game;

static const G5Game k_g5_games[] = {
    {NDS_GEN5_BLACK_US, 0x022349B4u, 0x0223CDB0u},
    {NDS_GEN5_WHITE_US, 0x022349D4u, 0x0223CDD0u},
    {NDS_GEN5_BLACK2_US, 0x0221E3ECu, 0x022266E8u},
    {NDS_GEN5_WHITE2_US, 0x0221E42Cu, 0x02226728u},
    {NDS_GEN5_BLAZE_BLACK2_REDUX, 0x0221E3ECu, 0x022266E8u},
    {NDS_GEN5_VOLT_WHITE2_REDUX, 0x0221E42Cu, 0x02226728u},
};
#define G5_GAMES (sizeof(k_g5_games) / sizeof(k_g5_games[0]))

static uint32_t g5_box_slot(const G5Game* g, int box, int slot)
{
    uint32_t save = g->first_party_mon - 0x18E08u;
    return save + 0x400u + (uint32_t)box * 0x1000u + (uint32_t)slot * 136u;
}

static void g5_setup(const G5Game* g, int count)
{
    ram_reset();
    w32(g->first_party_mon - 8, 6);
    w32(g->first_party_mon - 4, (uint32_t)count);
    for (int i = 0; i < 6; i++) {
        Mon m = sample_mon(5, i);
        uint8_t* p = at(g->first_party_mon + 220u * (uint32_t)i);
        if (i < count) encode(&m, p, 220);
        else encode_empty(p, 220);
    }
    for (int box = 0; box < 24; box++) {
        for (int slot = 0; slot < 30; slot++) encode_empty(at(g5_box_slot(g, box, slot)), 136);
    }
    *at(g->badges) = 0x7F;
}

static void test_g5_storage(const G5Game* g)
{
    const NdsGen5Layout* layout = nds_gen5_layout(g->variant);
    NdsPartySnapshot party;
    static NdsBoxSnapshot box;
    NdsGen5Progress progress;
    NdsBattleSnapshot b;

    g5_setup(g, 6);
    CHECK(nds_gen5_read_party(ram_read, &g_ram, layout, &party) && party.count == 6);
    for (int i = 0; i < 6; i++) {
        Mon m = sample_mon(5, i);
        check_mon(&party.members[i], &m, true);
    }
    Mon first = sample_mon(5, 1), last = sample_mon(5, 2);
    encode(&first, at(g5_box_slot(g, 0, 0)), 136);
    encode(&last, at(g5_box_slot(g, 23, 29)), 136);
    CHECK(nds_gen5_read_box(ram_read, &g_ram, layout, 0, &box) && box.occupied == 1);
    check_mon(&box.slots[0], &first, false);
    CHECK(nds_gen5_read_box(ram_read, &g_ram, layout, 23, &box) && box.occupied == 1 &&
          box.box_index == 23);
    check_mon(&box.slots[29], &last, false);
    CHECK(!nds_gen5_read_box(ram_read, &g_ram, layout, 24, &box) && all_zero(&box, sizeof(box)));

    CHECK(nds_gen5_read_progress(ram_read, &g_ram, layout, &progress));
    CHECK(progress.badges_mask == 0x7F && !progress.map_id_known && progress.map_id == 0);
    NdsGen5Layout custom = *layout;
    custom.map_id_ptr = 0x02100010u;
    p16(at(0x02100010u), 427);
    CHECK(nds_gen5_read_progress(ram_read, &g_ram, &custom, &progress) && progress.map_id_known &&
          progress.map_id == 427);
    custom.map_id_ptr = 0x023FFFFFu;
    CHECK(!nds_gen5_read_progress(ram_read, &g_ram, &custom, &progress) &&
          all_zero(&progress, sizeof(progress)));

    /* No stock live-battle layout exists, so stock variants must refuse. */
    CHECK(!layout->battle.available);
    memset(&b, 0xEE, sizeof(b));
    CHECK(!nds_gen5_read_battle(ram_read, &g_ram, layout, &b) && all_zero(&b, sizeof(b)));
    CHECK(g_ram.out_of_range == 0);
}

static void test_g5_storage_rejection(void)
{
    const G5Game* g = &k_g5_games[2];
    const NdsGen5Layout* layout = nds_gen5_layout(g->variant);
    NdsPartySnapshot party;
    static NdsBoxSnapshot box;
    NdsGen5Progress progress;

    ram_reset(); /* no game loaded */
    CHECK(!nds_gen5_read_party(ram_read, &g_ram, layout, &party));
    CHECK(!nds_gen5_read_progress(ram_read, &g_ram, layout, &progress));
    for (uint8_t i = 0; i < 24; i++) {
        memset(&box, 0xEE, sizeof(box));
        CHECK(!nds_gen5_read_box(ram_read, &g_ram, layout, i, &box) && all_zero(&box, sizeof(box)));
    }
    /* The same all-zero box is a real empty box once a party vouches for it. */
    for (int count = 0; count <= 6; count += 3) {
        g5_setup(g, count);
        memset(at(g5_box_slot(g, 4, 0)), 0, 30 * 136);
        CHECK(nds_gen5_read_box(ram_read, &g_ram, layout, 4, &box) && box.occupied == 0 &&
              box.box_index == 4);
        CHECK(nds_gen5_read_box(ram_read, &g_ram, layout, 5, &box) && box.occupied == 0);
    }
    w32(g->first_party_mon - 8, 0);
    memset(&box, 0xEE, sizeof(box));
    CHECK(!nds_gen5_read_box(ram_read, &g_ram, layout, 4, &box) && all_zero(&box, sizeof(box)));
    for (size_t i = 0; i < BAD_CAPACITIES; i++) {
        g5_setup(g, (int)k_bad_capacities[i][1]);
        CHECK(nds_gen5_read_party(ram_read, &g_ram, layout, &party));
        w32(g->first_party_mon - 8, k_bad_capacities[i][0]);
        CHECK(!nds_gen5_read_party(ram_read, &g_ram, layout, &party) &&
              all_zero(&party, sizeof(party)));
    }
    g5_setup(g, 0);
    CHECK(nds_gen5_read_party(ram_read, &g_ram, layout, &party) && party.count == 0);
    g5_setup(g, 3);
    CHECK(nds_gen5_read_party(ram_read, &g_ram, layout, &party) && party.count == 3 &&
          all_zero(&party.members[3], 3 * sizeof(NdsPokemon)));
    w32(g->first_party_mon - 4, 7);
    CHECK(!nds_gen5_read_party(ram_read, &g_ram, layout, &party) && all_zero(&party, sizeof(party)));
    w32(g->first_party_mon - 4, 4);
    CHECK(!nds_gen5_read_party(ram_read, &g_ram, layout, &party));
    g5_setup(g, 6);
    *at(g->first_party_mon + 220 + 9) ^= 0x80;
    memset(&progress, 0xEE, sizeof(progress));
    CHECK(!nds_gen5_read_party(ram_read, &g_ram, layout, &party) && all_zero(&party, sizeof(party)));
    CHECK(!nds_gen5_read_progress(ram_read, &g_ram, layout, &progress) &&
          all_zero(&progress, sizeof(progress)));

    g5_setup(g, 6);
    SWEEP(nds_gen5_read_party(ram_read, &g_ram, layout, &party), party);
    SWEEP(nds_gen5_read_box(ram_read, &g_ram, layout, 7, &box), box);
    SWEEP(nds_gen5_read_progress(ram_read, &g_ram, layout, &progress), progress);

    for (int k = 0; k < 7; k++) {
        NdsGen5Layout bad = *layout;
        switch (k) {
        case 0: bad.save_image = 0x01FFFFFCu; break;
        case 1: bad.save_image = 0x02400000u; break;
        case 2: bad.save_image += 2; break;
        case 3: bad.party_offset = 0xFFFFFFF0u; bad.boxes_offset = 0xFFFFFFF0u; break;
        case 4: bad.save_image = 0xFFFFFFFCu; break;
        case 5: bad.save_image = 0x023FFFFCu; break;
        default: bad.box_stride = 0; bad.party_offset = 0x3FFFFCu; break;
        }
        CHECK(!nds_gen5_read_party(ram_read, &g_ram, &bad, &party));
        CHECK(!nds_gen5_read_box(ram_read, &g_ram, &bad, 1, &box));
    }
    CHECK(g_ram.out_of_range == 0);
    CHECK(nds_gen5_layout((NdsGen5Variant)99) == NULL);
    CHECK(!nds_gen5_read_party(ram_read, &g_ram, NULL, &party));
    CHECK(!nds_gen5_read_box(ram_read, &g_ram, NULL, 0, &box));
    CHECK(!nds_gen5_read_progress(ram_read, &g_ram, NULL, &progress));
    CHECK(!nds_gen5_read_party(NULL, NULL, layout, &party));
    CHECK(!nds_gen5_read_party(ram_read, &g_ram, layout, NULL));
}

/* An INVENTED live-battle layout. It exercises the descriptor-driven reader and
 * says nothing about where the real games keep this state. */
#define G5_CONTEXT_PTR 0x02150000u
#define G5_CONTEXT 0x02260000u
#define G5_MON(i) (G5_CONTEXT + 0x100u + 0x80u * (uint32_t)(i))
#define G5_SIDE(i) (G5_CONTEXT + 0x40u + 0x10u * (uint32_t)(i))

static NdsGen5Layout g5_battle_layout(void)
{
    NdsGen5Layout l = *nds_gen5_layout(NDS_GEN5_BLACK2_US);
    l.battle = (NdsGen5BattleLayout){
        .available = true, .context_ptr = G5_CONTEXT_PTR, .context_bytes = 0x300,
        .mode = 0x00, .weather = 0x01, .weather_turns = 0x02, .trick_room_turns = 0x03,
        .gravity_turns = 0x04, .sides = 0x40, .side_stride = 0x10,
        .battlers = 0x100, .battler_stride = 0x80,
        .side_reflect = 0, .side_light_screen = 1, .side_safeguard = 2, .side_mist = 3,
        .side_tailwind = 4, .side_lucky_chant = 5, .side_spikes = 6, .side_toxic_spikes = 7,
        .side_stealth_rock = 8,
        .mon_species = 0x00, .mon_held_item = 0x02, .mon_ability = 0x04, .mon_current_hp = 0x06,
        .mon_max_hp = 0x08, .mon_stats = 0x0A, .mon_moves = 0x14, .mon_pp = 0x1C,
        .mon_stages = 0x20, .mon_types = 0x27, .mon_level = 0x29, .mon_form = 0x2A,
        .mon_gender = 0x2B, .mon_party_slot = 0x2C, .mon_status = 0x30, .mon_transformed = 0x34,
        .mon_illusion = 0x35, .mon_substitute_hp = 0x36,
    };
    return l;
}

static void g5_start_battle(uint8_t mode)
{
    ram_reset();
    w32(G5_CONTEXT_PTR, G5_CONTEXT);
    *at(G5_CONTEXT) = mode;
    for (int i = 0; i < 4; i++) {
        uint8_t* p = at(G5_MON(i));
        p16(p, 571u + (uint32_t)i);
        p16(p + 0x02, 236);
        p16(p + 0x04, 149);
        p16(p + 0x06, 180);
        p16(p + 0x08, 261);
        for (int s = 0; s < 5; s++) p16(p + 0x0A + 2 * s, 200u + (uint32_t)s);
        for (int s = 0; s < 4; s++) {
            p16(p + 0x14 + 2 * s, 500u + (uint32_t)s);
            p[0x1C + s] = (uint8_t)(8 + s);
        }
        memset(p + 0x20, 6, 7);
        p[0x27] = 16;
        p[0x28] = 7;
        p[0x29] = 70;
        p[0x2C] = (uint8_t)(i / 2);
    }
}

static bool g5_battle(const NdsGen5Layout* l, NdsBattleSnapshot* out)
{
    memset(out, 0xEE, sizeof(*out));
    return nds_gen5_read_battle(ram_read, &g_ram, l, out);
}

static void test_g5_battle(void)
{
    NdsGen5Layout l = g5_battle_layout();
    NdsBattleSnapshot b;

    g5_start_battle(0);
    CHECK(g5_battle(&l, &b) && b.in_battle && !b.is_doubles && b.battler_count == 2);
    const NdsBattler* p = &b.battlers[0];
    CHECK(p->present && p->side == 0 && b.battlers[1].side == 1 && p->species == 571);
    CHECK(p->held_item == 236 && p->ability == 149 && p->current_hp == 180 && p->max_hp == 261);
    CHECK(p->attack == 200 && p->defense == 201 && p->speed == 202 && p->sp_attack == 203 &&
          p->sp_defense == 204 && p->level == 70);
    CHECK(p->moves[3] == 503 && p->pp[3] == 11 && p->type1 == 16 && p->type2 == 7);
    CHECK(!p->illusion && !p->transformed && !p->substitute && p->stages.attack == 0);
    CHECK(all_zero(&b.battlers[2], 2 * sizeof(NdsBattler)));

    g5_start_battle(1);
    uint8_t* m0 = at(G5_MON(0));
    m0[0x20] = 12;
    m0[0x26] = 0;
    p32(m0 + 0x30, 1u << 4);
    m0[0x34] = 1;
    at(G5_MON(1))[0x35] = 1;
    p16(at(G5_MON(2)) + 0x36, 65);
    p16(at(G5_MON(3)), 0);
    static const uint8_t field[4] = {2, 5, 4, 3}; /* rain 5, Trick Room 4, Gravity 3 */
    memcpy(at(G5_CONTEXT + 1), field, 4);
    static const uint8_t side0[9] = {8, 5, 0, 0, 3, 0, 3, 0, 1};
    static const uint8_t side1[9] = {0, 0, 5, 4, 0, 2, 0, 2, 0};
    memcpy(at(G5_SIDE(0)), side0, 9);
    memcpy(at(G5_SIDE(1)), side1, 9);
    CHECK(g5_battle(&l, &b) && b.is_doubles && b.battler_count == 4);
    CHECK(b.battlers[0].transformed && b.battlers[0].status.burned);
    CHECK(b.battlers[0].stages.attack == 6 && b.battlers[0].stages.evasion == -6);
    CHECK(b.battlers[1].illusion && !b.battlers[0].illusion);
    CHECK(b.battlers[2].substitute && b.battlers[2].substitute_hp == 65 &&
          b.battlers[2].party_slot == 1);
    CHECK(all_zero(&b.battlers[3], sizeof(NdsBattler)));
    CHECK(b.weather == NDS_WEATHER_RAIN && !b.weather_permanent && b.weather_turns == 5);
    CHECK(b.trick_room_turns == 4 && b.gravity_turns == 3);
    CHECK(b.sides[0].reflect_turns == 8 && b.sides[0].reflect && b.sides[0].light_screen &&
          b.sides[0].tailwind_turns == 3 && b.sides[0].spikes_layers == 3 &&
          b.sides[0].stealth_rock && !b.sides[0].safeguard);
    CHECK(b.sides[1].safeguard_turns == 5 && b.sides[1].mist && b.sides[1].lucky_chant_turns == 2 &&
          b.sides[1].toxic_spikes_layers == 2 && !b.sides[1].stealth_rock);
    SWEEP(nds_gen5_read_battle(ram_read, &g_ram, &l, &b), b);

    *at(G5_CONTEXT + 1) = 4;
    *at(G5_CONTEXT + 2) = 0xFF;
    CHECK(g5_battle(&l, &b) && b.weather == NDS_WEATHER_SANDSTORM && b.weather_permanent &&
          b.weather_turns == 0);

    /* Triple, Rotation, and unknown modes are refused. */
    for (int mode = 2; mode < 256; mode++) {
        g5_start_battle((uint8_t)mode);
        CHECK(!g5_battle(&l, &b) && all_zero(&b, sizeof(b)));
    }

    w32(G5_CONTEXT_PTR, 0);
    CHECK(g5_battle(&l, &b) && all_zero(&b, sizeof(b)));
    static const uint32_t bad[] = {G5_CONTEXT + 2, 0x01FFFFFCu, 0x02400000u, 0x023FFF00u};
    for (size_t i = 0; i < 4; i++) {
        g5_start_battle(0);
        w32(G5_CONTEXT_PTR, bad[i]);
        CHECK(!g5_battle(&l, &b) && all_zero(&b, sizeof(b)));
    }

    /* A 178 HP Substitute Baton Passed to a 1 HP Shedinja. */
    g5_start_battle(0);
    p16(at(G5_MON(0)), 292);
    p16(at(G5_MON(0)) + 0x06, 1);
    p16(at(G5_MON(0)) + 0x08, 1);
    p16(at(G5_MON(0)) + 0x36, 178);
    CHECK(g5_battle(&l, &b) && b.battlers[0].species == 292 && b.battlers[0].max_hp == 1);
    CHECK(b.battlers[0].substitute && b.battlers[0].substitute_hp == 178);

    /* Out-of-range values: {address, value}. */
    const uint32_t cases[][2] = {
        {G5_CONTEXT + 1, 5},        {G5_CONTEXT + 3, 6},        {G5_CONTEXT + 4, 6},
        {G5_SIDE(0) + 0, 9},        {G5_SIDE(1) + 6, 4},        {G5_SIDE(1) + 7, 3},
        {G5_SIDE(0) + 8, 2},        {G5_MON(1) + 0x01, 3},      {G5_MON(1) + 0x07, 2},
        {G5_MON(0) + 0x20, 13},     {G5_MON(0) + 0x27, 17},     {G5_MON(0) + 0x29, 0},
        {G5_MON(0) + 0x2B, 3},      {G5_MON(0) + 0x2C, 6},      {G5_MON(0) + 0x34, 2},
        {G5_MON(1) + 0x35, 2},      {G5_MON(1) + 0x15, 3},
    };
    for (size_t i = 0; i < sizeof(cases) / sizeof(cases[0]); i++) {
        g5_start_battle(0);
        *at(cases[i][0]) = (uint8_t)cases[i][1];
        CHECK(!g5_battle(&l, &b) && all_zero(&b, sizeof(b)));
    }
    g5_start_battle(0);
    p16(at(G5_MON(1)), 0); /* no opponent */
    CHECK(!g5_battle(&l, &b) && all_zero(&b, sizeof(b)));

    /* Descriptor members that leave their record or the context. */
    g5_start_battle(1);
    CHECK(g5_battle(&l, &b));
    for (int k = 0; k < 10; k++) {
        NdsGen5Layout x = l;
        switch (k) {
        case 0: x.battle.mon_substitute_hp = 0x7F; break;
        case 1: x.battle.mon_species = 0xFFFFFFFFu; break;
        case 2: x.battle.battler_stride = 0x81; break; /* 4 records no longer fit */
        case 3: x.battle.battler_stride = 0; break;
        case 4: x.battle.sides = 0xFFFFFFF0u; break;
        case 5: x.battle.mode = 0x300; break;
        case 6: x.battle.context_bytes = 0; break;
        case 7: x.battle.context_bytes = 0x2FF; break; /* last record cut by one byte */
        case 8: x.battle.available = false; break;
        default: x.battle.context_ptr = 0; break;
        }
        CHECK(!g5_battle(&x, &b) && all_zero(&b, sizeof(b)));
    }
    CHECK(g_ram.out_of_range == 0);
    CHECK(!nds_gen5_read_battle(ram_read, &g_ram, NULL, &b));
    CHECK(!nds_gen5_read_battle(NULL, NULL, &l, &b));
    CHECK(!nds_gen5_read_battle(ram_read, &g_ram, &l, NULL));
}

/* ---- Kotlin wire ----------------------------------------------------------- */

enum { PARTY_WIRE_SIZE = 254, BOX_WIRE_SIZE = 148, BATTLE_WIRE_SIZE = 223 };
#define PARTY_WIRE_HASH 0x9EC51F17u
#define BOX_WIRE_HASH 0x3405AD00u
#define BATTLE_WIRE_HASH 0x4478978Fu

static uint32_t wire_hash(const NdsWire* w)
{
    uint32_t h = 2166136261u; /* FNV-1a */
    for (size_t i = 0; i < w->size; i++) h = (h ^ w->bytes[i]) * 16777619u;
    return h;
}

static void sample_pokemon(NdsPokemon* p, int n)
{
    memset(p, 0, sizeof(*p));
    p->present = true;
    p->pid = 0x89ABCDEFu;
    p->ot_id = 0xB0B1;
    p->ot_secret_id = 0xC0C1;
    p->is_shiny = true;
    p->species = (uint16_t)(445 + n);
    p->held_item = 270;
    p->experience = 0x01020304u;
    p->friendship = 255;
    p->ability = 8;
    p->nature = 13;
    for (int i = 0; i < NDS_MOVE_SLOTS; i++) {
        p->moves[i] = (uint16_t)(400 + i);
        p->pp[i] = (uint8_t)(10 + i);
        p->pp_ups[i] = (uint8_t)i;
    }
    p->ivs = (NdsStatBytes){31, 30, 29, 28, 27, 26};
    p->evs = (NdsStatBytes){1, 252, 3, 200, 5, 6};
    p->is_nicknamed = true;
    p->gender = NDS_GENDER_FEMALE;
    p->form = 1;
    p->pokerus = 0x12;
    strcpy(p->nickname, "Gible\xC3\xA9");
    strcpy(p->ot_name, "Cynthia");
    p->has_party_stats = true;
    p->status = nds_decode_status(0x90);
    p->level = 62;
    p->current_hp = 200;
    p->max_hp = 210;
    p->attack = 211;
    p->defense = 212;
    p->speed = 213;
    p->sp_attack = 214;
    p->sp_defense = 215;
}

static void sample_battler(NdsBattler* b, int position)
{
    memset(b, 0, sizeof(*b));
    b->present = position != 2;
    if (!b->present) return;
    b->side = (uint8_t)(position & 1);
    b->party_slot = (uint8_t)position;
    b->species = (uint16_t)(445 + position);
    b->gender = NDS_GENDER_NONE;
    b->held_item = 220;
    b->ability = 24;
    b->type1 = 4;
    b->type2 = 16;
    b->level = 50;
    b->current_hp = 0x0101;
    b->max_hp = 0x0202;
    b->attack = 0x0303;
    b->defense = 0x0304;
    b->speed = 0x0305;
    b->sp_attack = 0x0306;
    b->sp_defense = 0x0307;
    for (int i = 0; i < NDS_MOVE_SLOTS; i++) {
        b->moves[i] = (uint16_t)(89 + i);
        b->pp[i] = (uint8_t)(5 + i);
    }
    b->stages = (NdsStatStages){-6, 6, -1, 1, 2, -2, 3};
    b->status = nds_decode_status(0x40);
    b->volatile_raw = 0x01000002u;
    b->substitute = true;
    b->substitute_hp = 77;
}

/* The sizes and hashes below are asserted by NdsLiveReaderAdapterTest.kt on the
 * wires it builds and decodes, so the two sides cannot drift apart unnoticed. */
static void test_wire(void)
{
    static NdsWire w;
    static NdsPartySnapshot party;
    static NdsBoxSnapshot box;
    static NdsBattleSnapshot battle;

    memset(&party, 0, sizeof(party));
    party.count = 2;
    sample_pokemon(&party.members[0], 0);
    sample_pokemon(&party.members[1], 1);
    party.members[1].has_party_stats = false;
    CHECK(nds_wire_party(&w, 4, &party));
    CHECK(w.size == PARTY_WIRE_SIZE && wire_hash(&w) == PARTY_WIRE_HASH);

    memset(&box, 0, sizeof(box));
    box.box_index = 17;
    box.occupied = 1;
    sample_pokemon(&box.slots[29], 2);
    box.slots[29].has_party_stats = false;
    CHECK(nds_wire_box(&w, 5, &box));
    CHECK(w.size == BOX_WIRE_SIZE && wire_hash(&w) == BOX_WIRE_HASH);
    for (int i = 0; i < NDS_BOX_SLOTS; i++) sample_pokemon(&box.slots[i], i);
    CHECK(nds_wire_box(&w, 5, &box)); /* the largest wire fits */

    memset(&battle, 0, sizeof(battle));
    CHECK(nds_wire_battle(&w, 4, &battle) && w.size == 3 && w.bytes[2] == 0);
    battle.in_battle = true;
    battle.is_doubles = true;
    battle.battler_count = 4;
    for (int i = 0; i < NDS_MAX_BATTLERS; i++) sample_battler(&battle.battlers[i], i);
    battle.weather = NDS_WEATHER_SANDSTORM;
    battle.weather_turns = 3;
    battle.trick_room_turns = 4;
    battle.gravity_turns = 5;
    battle.sides[1] = (NdsSideState){.reflect = true, .stealth_rock = true, .reflect_turns = 2, .spikes_layers = 3};
    CHECK(nds_wire_battle(&w, 4, &battle));
    CHECK(w.size == BATTLE_WIRE_SIZE && wire_hash(&w) == BATTLE_WIRE_HASH);

    const NdsGen4Progress g4 = {0x1234, 0x5678, 0xFF, 0x0F, 411, -7, 900};
    static const uint8_t g4_bytes[] = {4, 3, 0x34, 0x12, 0x78, 0x56, 0xFF, 0x0F, 0x9B, 0x01,
                                       0xF9, 0xFF, 0xFF, 0xFF, 0x84, 0x03, 0x00, 0x00};
    CHECK(nds_wire_gen4_progress(&w, &g4));
    CHECK(w.size == sizeof(g4_bytes) && memcmp(w.bytes, g4_bytes, sizeof(g4_bytes)) == 0);

    const NdsGen5Progress g5 = {0x07, false, 999}; /* an unknown map id is never sent */
    static const uint8_t g5_bytes[] = {5, 3, 0x07, 0, 0, 0};
    CHECK(nds_wire_gen5_progress(&w, &g5));
    CHECK(w.size == sizeof(g5_bytes) && memcmp(w.bytes, g5_bytes, sizeof(g5_bytes)) == 0);
}

int main(void)
{
    test_memory_access();
    test_cipher();
    test_text();
    for (int gen = 4; gen <= 5; gen++) {
        test_all_permutations(gen);
        test_record_rejection(gen);
        test_record_variants(gen);
    }
    test_generation_differences();
    test_shared_format_validation();
    for (size_t i = 0; i < G4_GAMES; i++) {
        test_g4_storage(&k_g4_games[i]);
        test_g4_battle_modes(&k_g4_games[i]);
    }
    test_g4_storage_rejection();
    test_g4_battle_state();
    test_g4_battle_rejection();
    test_g4_custom_layout();
    test_g4_fault_sweep();
    test_g4_relocation();
    for (size_t i = 0; i < G5_GAMES; i++) test_g5_storage(&k_g5_games[i]);
    test_g5_storage_rejection();
    test_g5_battle();
    test_wire();

    printf("NDS Gen 4 / Gen 5 readers: %d checks, %d failures\n", g_checks, g_failures);
    return g_failures == 0 ? 0 : 1;
}
