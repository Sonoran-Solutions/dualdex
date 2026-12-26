#include <jni.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include <android/log.h>
#include "pokemon_reader.h"
#include "hns_live_battle_layout_gen.h"
#include "pokemon_text.h"
#include "libretro_host.h"
#include "gb_gen1_reader.h"
#include "gbc_gen2_reader.h"
#include "nds_wire.h"
#include "ra_bridge.h"
#include "js_calc_engine.h"

#define TAG "DualDex_JNI"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, TAG, __VA_ARGS__)
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)

static jclass g_parsed_pokemon_cls = NULL;
static jmethodID g_parsed_pokemon_ctor = NULL;

static jclass g_player_location_cls = NULL;
static jmethodID g_player_location_ctor = NULL;

// Trailing "IZZIIZII" carries hiddenNature, natureModified, gigantamaxFactor, shinyState,
// shinyModifier, abilitySlotKnown, rawForm and rawSpecies, in ParsedPokemon constructor order.
#define PARSED_POKEMON_SIG "(ZZJIILjava/lang/String;Ljava/lang/String;IIIILjava/lang/String;ZIZIJIIIIIIIIIIII[I[IIIIIIIIJIZZIIZIIZZ)V"
#define PLAYER_LOCATION_SIG "(IIIIIIIIIZZ)V"

static void init_class_cache(JNIEnv* env) {
    if (g_parsed_pokemon_cls == NULL) {
        jclass local_cls = (*env)->FindClass(env, "com/dualdex/pokemon/ParsedPokemon");
        if (!local_cls) {
            LOGE("Failed to find com.dualdex.pokemon.ParsedPokemon");
            (*env)->ExceptionClear(env);
        } else {
            g_parsed_pokemon_cls = (jclass)(*env)->NewGlobalRef(env, local_cls);
            (*env)->DeleteLocalRef(env, local_cls);
        }
    }

    if (g_parsed_pokemon_ctor == NULL && g_parsed_pokemon_cls != NULL) {
        g_parsed_pokemon_ctor = (*env)->GetMethodID(
            env,
            g_parsed_pokemon_cls,
            "<init>",
            PARSED_POKEMON_SIG
        );

        if (!g_parsed_pokemon_ctor) {
            LOGE("Failed to find ParsedPokemon constructor with signature: %s", PARSED_POKEMON_SIG);
            (*env)->ExceptionClear(env);
        } else {
            LOGI("ParsedPokemon constructor resolved successfully");
        }
    }

    if (g_player_location_cls == NULL) {
        jclass local_cls = (*env)->FindClass(env, "com/dualdex/pokemon/PlayerLocation");
        if (!local_cls) {
            LOGE("Failed to find com.dualdex.pokemon.PlayerLocation");
            (*env)->ExceptionClear(env);
        } else {
            g_player_location_cls = (jclass)(*env)->NewGlobalRef(env, local_cls);
            (*env)->DeleteLocalRef(env, local_cls);
        }
    }

    if (g_player_location_ctor == NULL && g_player_location_cls != NULL) {
        g_player_location_ctor = (*env)->GetMethodID(
            env,
            g_player_location_cls,
            "<init>",
            PLAYER_LOCATION_SIG
        );

        if (!g_player_location_ctor) {
            LOGE("Failed to find PlayerLocation constructor with signature: %s", PLAYER_LOCATION_SIG);
            (*env)->ExceptionClear(env);
        } else {
            LOGI("PlayerLocation constructor resolved successfully");
        }
    }
}

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void* reserved) {
    (void)reserved;
    JNIEnv* env = NULL;
    if ((*vm)->GetEnv(vm, (void**)&env, JNI_VERSION_1_6) != JNI_OK) {
        LOGE("JNI_OnLoad: GetEnv failed");
        return JNI_ERR;
    }

    init_class_cache(env);
    LOGI("DualDex JNI_OnLoad completed");
    return JNI_VERSION_1_6;
}

static jobject create_parsed_pokemon_object(JNIEnv* env, const ParsedPokemon* p) {
    if (!g_parsed_pokemon_cls || !g_parsed_pokemon_ctor) {
        init_class_cache(env);
        if (!g_parsed_pokemon_cls || !g_parsed_pokemon_ctor) return NULL;
    }

    jstring j_nickname = (*env)->NewStringUTF(env, p->nickname);
    if (!j_nickname) return NULL;
    jstring j_otname = (*env)->NewStringUTF(env, p->ot_name);
    if (!j_otname) {
        (*env)->DeleteLocalRef(env, j_nickname);
        return NULL;
    }
    jstring j_nature_name = (*env)->NewStringUTF(env, p->nature_name ? p->nature_name : "");
    if (!j_nature_name) {
        (*env)->DeleteLocalRef(env, j_nickname);
        (*env)->DeleteLocalRef(env, j_otname);
        return NULL;
    }

    jintArray j_moves = (*env)->NewIntArray(env, 4);
    if (!j_moves) {
        (*env)->DeleteLocalRef(env, j_nickname);
        (*env)->DeleteLocalRef(env, j_otname);
        (*env)->DeleteLocalRef(env, j_nature_name);
        return NULL;
    }
    jint moves_buf[4];
    for (int i = 0; i < 4; i++) moves_buf[i] = p->moves[i];
    (*env)->SetIntArrayRegion(env, j_moves, 0, 4, moves_buf);

    jintArray j_pp = (*env)->NewIntArray(env, 4);
    if (!j_pp) {
        (*env)->DeleteLocalRef(env, j_nickname);
        (*env)->DeleteLocalRef(env, j_otname);
        (*env)->DeleteLocalRef(env, j_nature_name);
        (*env)->DeleteLocalRef(env, j_moves);
        return NULL;
    }
    jint pp_buf[4];
    for (int i = 0; i < 4; i++) pp_buf[i] = p->pp[i];
    (*env)->SetIntArrayRegion(env, j_pp, 0, 4, pp_buf);

    // For R.O.W.E. packed 76-byte slots, an unverified non-zero raw_form must never be
    // silently published as form 0 (species = raw_species); keep species unresolved (0)
    // while carrying both rawForm and rawSpecies across JNI for verified form resolution.
    const jint effective_species =
        (p->storage_layout == PKMN_STORAGE_ROWE_76 && p->raw_form != 0)
            ? 0
            : (jint)p->species;

    jobject obj = (*env)->NewObject(
        env,
        g_parsed_pokemon_cls,
        g_parsed_pokemon_ctor,
        (jboolean)p->is_valid,
        (jboolean)p->is_empty,
        (jlong)p->pid,
        (jint)p->tid,
        (jint)p->sid,
        j_nickname,
        j_otname,
        effective_species,
        (jint)p->held_item,
        (jint)p->level,
        (jint)p->nature,
        j_nature_name,
        (jboolean)p->is_shiny,
        (jint)(p->ability_slot_known ? p->ability_slot : -1),
        (jboolean)p->is_egg,
        (jint)p->friendship,
        (jlong)p->experience,
        (jint)p->hp_iv,
        (jint)p->attack_iv,
        (jint)p->defense_iv,
        (jint)p->speed_iv,
        (jint)p->sp_attack_iv,
        (jint)p->sp_defense_iv,
        (jint)p->hp_ev,
        (jint)p->attack_ev,
        (jint)p->defense_ev,
        (jint)p->speed_ev,
        (jint)p->sp_attack_ev,
        (jint)p->sp_defense_ev,
        j_moves,
        j_pp,
        (jint)p->current_hp,
        (jint)p->max_hp,
        (jint)p->attack,
        (jint)p->defense,
        (jint)p->speed,
        (jint)p->sp_attack,
        (jint)p->sp_defense,
        (jlong)p->status_condition,
        (jint)p->hidden_nature,
        (jboolean)p->nature_modified,
        (jboolean)p->gigantamax_factor,
        (jint)p->shiny_state,
        (jint)p->shiny_modifier,
        (jboolean)p->ability_slot_known,
        (jint)p->raw_form,
        (jint)p->species,
        (jboolean)p->held_item_known,
        (jboolean)p->ivs_evs_known
    );

    if (!obj || (*env)->ExceptionCheck(env)) {
        LOGE("create_parsed_pokemon_object: NewObject failed! Species: %d, raw_form: %d",
             p->species, p->raw_form);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionDescribe(env);
            (*env)->ExceptionClear(env);
        }
        if (obj) {
            (*env)->DeleteLocalRef(env, obj);
            obj = NULL;
        }
    }

    (*env)->DeleteLocalRef(env, j_nickname);
    (*env)->DeleteLocalRef(env, j_otname);
    (*env)->DeleteLocalRef(env, j_nature_name);
    (*env)->DeleteLocalRef(env, j_moves);
    (*env)->DeleteLocalRef(env, j_pp);

    return obj;
}

/**
 * Builds a ParsedPokemon[] of length [count] from [snapshot].
 * Fail-closed: if converting any member returns NULL or raises a JNI exception,
 * aborts immediately and returns NULL so a partial/null-element array can never escape.
 */
static jobjectArray create_party_array(JNIEnv* env, const PartySnapshot* snapshot, uint8_t count) {
    if (!g_parsed_pokemon_cls || !g_parsed_pokemon_ctor) {
        init_class_cache(env);
        if (!g_parsed_pokemon_cls || !g_parsed_pokemon_ctor) return NULL;
    }
    if (count > 6) return NULL;

    jobjectArray array = (*env)->NewObjectArray(env, count, g_parsed_pokemon_cls, NULL);
    if (!array) {
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionDescribe(env);
            (*env)->ExceptionClear(env);
        }
        return NULL;
    }

    for (uint8_t i = 0; i < count; i++) {
        jobject p_obj = create_parsed_pokemon_object(env, &snapshot->members[i]);
        if (!p_obj || (*env)->ExceptionCheck(env)) {
            if (p_obj) (*env)->DeleteLocalRef(env, p_obj);
            if ((*env)->ExceptionCheck(env)) {
                (*env)->ExceptionDescribe(env);
                (*env)->ExceptionClear(env);
            }
            (*env)->DeleteLocalRef(env, array);
            LOGE("create_party_array: failed converting slot %u (species=%u, raw_form=%u)",
                 (unsigned)i,
                 (unsigned)snapshot->members[i].species,
                 (unsigned)snapshot->members[i].raw_form);
            return NULL;
        }
        (*env)->SetObjectArrayElement(env, array, i, p_obj);
        (*env)->DeleteLocalRef(env, p_obj);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->ExceptionDescribe(env);
            (*env)->ExceptionClear(env);
            (*env)->DeleteLocalRef(env, array);
            return NULL;
        }
    }

    return array;
}

// -------------------------------------------------------------
// Pokemon Memory Reader JNI
// -------------------------------------------------------------

// Defined next to the cached battler-slot state below; forward-declared for the lifecycle entries.
static void jni_reset_active_battler_cache(void);

/**
 * System-dispatched reader guard. Every live-core JNI reader in this file is a GBA
 * pokemon_reader path (GBA EWRAM pointer, GBA absolute addresses, GBA struct offsets), so each
 * one first checks the active session's memory capabilities and fails closed for
 * GB/GBC/NDS/unknown sessions instead of interpreting a foreign RAM block with GBA layouts.
 */
static bool jni_gba_session_active(void) {
    DualDexMemoryCapabilities caps = libretro_host_get_memory_capabilities();
    return caps.system_id == DUALDEX_SYSTEM_GBA && caps.supports_gba_address_map &&
           caps.supports_gba_ewram_direct;
}

/** GBA EWRAM for the live session, or NULL (size 0) for any non-GBA session. */
static uint8_t* jni_gba_ewram(size_t* out_size) {
    if (out_size) *out_size = 0;
    if (!jni_gba_session_active()) return NULL;
    return libretro_host_get_ewram(out_size);
}

/** Bounds-checked absolute GBA read for the live session; false for any non-GBA session. */
static bool jni_gba_read(uint32_t gba_address, void* out, size_t length) {
    if (!jni_gba_session_active()) return false;
    return libretro_host_read_gba_address(gba_address, out, length);
}

/**
 * Adapter that lets the pure native readers reach an absolute emulated GBA address through the
 * memory-map regions the core published. Every access stays bounds-checked inside
 * libretro_host_read_gba_address, so no raw pointer arithmetic escapes to Kotlin or JNI.
 */
static bool jni_gba_read_cb(void* user, uint32_t gba_address, uint8_t* out, size_t length) {
    (void)user;
    return jni_gba_read(gba_address, out, length);
}

JNIEXPORT jint JNICALL
Java_com_dualdex_pokemon_PokemonBridge_detectGame(JNIEnv* env, jobject thiz, jstring rom_title) {
    (void)thiz;
    if (!rom_title) return GAME_UNKNOWN;

    const char* title_str = (*env)->GetStringUTFChars(env, rom_title, NULL);
    GbaGameId game_id = pokemon_detect_game(title_str);
    (*env)->ReleaseStringUTFChars(env, rom_title, title_str);

    return (jint)game_id;
}

JNIEXPORT jobject JNICALL
Java_com_dualdex_pokemon_PokemonBridge_parsePokemon(
    JNIEnv* env,
    jobject thiz,
    jbyteArray raw_bytes,
    jboolean is_party_mon
) {
    (void)thiz;
    if (!raw_bytes) return NULL;

    jsize len = (*env)->GetArrayLength(env, raw_bytes);
    if (len < (is_party_mon ? 100 : 80)) return NULL;

    jbyte* bytes = (*env)->GetByteArrayElements(env, raw_bytes, NULL);
    ParsedPokemon parsed;
    bool ok = pokemon_parse_single((const uint8_t*)bytes, (bool)is_party_mon, &parsed);
    (*env)->ReleaseByteArrayElements(env, raw_bytes, bytes, JNI_ABORT);

    if (!ok && !parsed.is_empty) return NULL;

    return create_parsed_pokemon_object(env, &parsed);
}

JNIEXPORT jobjectArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_readPlayerParty(
    JNIEnv* env,
    jobject thiz,
    jbyteArray ewram_bytes,
    jint game_id
) {
    (void)thiz;
    init_class_cache(env);
    if (!g_parsed_pokemon_cls || !g_parsed_pokemon_ctor) return NULL;

    if (!ewram_bytes) return NULL;

    jsize len = (*env)->GetArrayLength(env, ewram_bytes);
    if (len <= 0) return NULL;
    jbyte* bytes = (*env)->GetByteArrayElements(env, ewram_bytes, NULL);
    if (!bytes) return NULL;

    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
    if (!cfg) {
        (*env)->ReleaseByteArrayElements(env, ewram_bytes, bytes, JNI_ABORT);
        return NULL;
    }

    PartySnapshot snapshot;
    uint8_t count = 0;
    if (cfg->storage_layout == PKMN_STORAGE_ROWE_76) {
        int rowe_res = pokemon_read_rowe_player_party_gba(
            NULL, NULL, (const uint8_t*)bytes, (size_t)len, cfg, &snapshot);
        (*env)->ReleaseByteArrayElements(env, ewram_bytes, bytes, JNI_ABORT);
        if (rowe_res < 0) {
            return NULL;
        }
        count = (uint8_t)rowe_res;
    } else if (cfg->player_party_count_gba_address != 0 || cfg->player_party_gba_address != 0) {
        // GBA-address party configs (e.g. Ruby/Sapphire IWRAM parties) cannot be read from an
        // EWRAM-only buffer; fail closed (NULL) rather than falling through to an empty snapshot.
        (*env)->ReleaseByteArrayElements(env, ewram_bytes, bytes, JNI_ABORT);
        return NULL;
    } else if (cfg->player_party_policy == PARTY_DISCOVERY_AUTHORITATIVE_STATIC &&
               cfg->player_party_count_offset != 0) {
        if (cfg->player_party_offset == 0 ||
            (size_t)cfg->player_party_count_offset >= (size_t)len) {
            (*env)->ReleaseByteArrayElements(env, ewram_bytes, bytes, JNI_ABORT);
            return NULL;
        }
        uint8_t declared_count = ((const uint8_t*)bytes)[cfg->player_party_count_offset];
        if (declared_count > 6) {
            (*env)->ReleaseByteArrayElements(env, ewram_bytes, bytes, JNI_ABORT);
            return NULL;
        }
        count = pokemon_read_player_party((const uint8_t*)bytes, (size_t)len, cfg, &snapshot);
        (*env)->ReleaseByteArrayElements(env, ewram_bytes, bytes, JNI_ABORT);
        // Distinguish a legitimate empty party (declared_count == 0) from a bounds/corrupt-slot
        // failure (declared_count > 0 but parser failed closed with 0).
        if (declared_count > 0 && count != declared_count) {
            return NULL;
        }
    } else {
        count = pokemon_read_player_party((const uint8_t*)bytes, (size_t)len, cfg, &snapshot);
        (*env)->ReleaseByteArrayElements(env, ewram_bytes, bytes, JNI_ABORT);
    }

    return create_party_array(env, &snapshot, count);
}

JNIEXPORT jobjectArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_readEnemyParty(
    JNIEnv* env,
    jobject thiz,
    jbyteArray ewram_bytes,
    jint game_id
) {
    (void)thiz;
    init_class_cache(env);
    if (!g_parsed_pokemon_cls || !g_parsed_pokemon_ctor) return NULL;

    if (!ewram_bytes) return NULL;

    jsize len = (*env)->GetArrayLength(env, ewram_bytes);
    if (len <= 0) return NULL;
    jbyte* bytes = (*env)->GetByteArrayElements(env, ewram_bytes, NULL);
    if (!bytes) return NULL;

    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
    // Authoritative enemy-party layouts require the GBA battle-lifecycle gate (IWRAM + EWRAM),
    // which is unavailable from an EWRAM-only buffer. Fail closed (NULL) instead of returning an
    // empty array that looks like a valid empty opponent party.
    if (!cfg ||
        cfg->storage_layout == PKMN_STORAGE_ROWE_76 ||
        cfg->enemy_party_count_offset != 0 ||
        cfg->enemy_party_count_gba_address != 0) {
        (*env)->ReleaseByteArrayElements(env, ewram_bytes, bytes, JNI_ABORT);
        return NULL;
    }

    PartySnapshot snapshot;
    uint8_t count = pokemon_read_enemy_party((const uint8_t*)bytes, (size_t)len, cfg, &snapshot);
    (*env)->ReleaseByteArrayElements(env, ewram_bytes, bytes, JNI_ABORT);

    return create_party_array(env, &snapshot, count);
}

JNIEXPORT jobject JNICALL
Java_com_dualdex_pokemon_PokemonBridge_readPlayerLocation(
    JNIEnv* env,
    jobject thiz,
    jbyteArray ewram_bytes,
    jint game_id
) {
    (void)thiz;
    init_class_cache(env);
    if (!g_player_location_cls || !g_player_location_ctor) return NULL;
    if (!ewram_bytes) return NULL;

    jsize len = (*env)->GetArrayLength(env, ewram_bytes);
    jbyte* bytes = (*env)->GetByteArrayElements(env, ewram_bytes, NULL);

    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
    if (!cfg) {
        (*env)->ReleaseByteArrayElements(env, ewram_bytes, bytes, JNI_ABORT);
        return NULL;
    }

    PlayerLocationRaw loc;
    // This entry point only receives an EWRAM snapshot and has no IWRAM access, so a layout that
    // resolves SaveBlock1 through the IWRAM gSaveBlock1Ptr symbol (Heart & Soul 2.0.5) fails
    // closed here. LibretroHost.nativeReadPlayerLocation uses the region-checked reader instead.
    bool ok = pokemon_read_player_location((const uint8_t*)bytes, (size_t)len, cfg, &loc);
    (*env)->ReleaseByteArrayElements(env, ewram_bytes, bytes, JNI_ABORT);

    if (!ok || !loc.is_valid) return NULL;

    return (*env)->NewObject(
        env,
        g_player_location_cls,
        g_player_location_ctor,
        (jint)loc.map_group,
        (jint)loc.map_num,
        (jint)loc.warp_id,
        (jint)loc.x,
        (jint)loc.y,
        (jint)loc.local_x,
        (jint)loc.local_y,
        (jint)loc.escape_map_group,
        (jint)loc.escape_map_num,
        (jboolean)loc.is_indoors,
        (jboolean)loc.is_valid
    );
}

static void write32_le_buf(uint8_t* dst, uint32_t value) {
    dst[0] = (uint8_t)(value & 0xFFu);
    dst[1] = (uint8_t)((value >> 8) & 0xFFu);
    dst[2] = (uint8_t)((value >> 16) & 0xFFu);
    dst[3] = (uint8_t)((value >> 24) & 0xFFu);
}

/**
 * Live Pokédex seen/caught bitfields from the running Libretro core.
 *
 * Wire format (336 bytes):
 *   [0..3]     max_dex_entries (int32 LE)
 *   [4..7]     national_dex_unlocked (int32 LE: 0 or 1)
 *   [8..11]    seen_count (int32 LE)
 *   [12..15]   caught_count (int32 LE)
 *   [16..175]  seen_bits[160]
 *   [176..335] caught_bits[160]
 *
 * Returns NULL when unavailable or when anti-cheat/bounds verification fails closed.
 */
JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadPokedex(
    JNIEnv* env,
    jobject thiz,
    jint game_id
) {
    (void)thiz;
    if (!jni_gba_session_active()) return NULL;
    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
    if (!cfg) return NULL;

    PokedexSnapshot snapshot;
    if (!pokemon_read_pokedex_gba(jni_gba_read_cb, NULL, cfg, &snapshot) || !snapshot.valid) {
        return NULL;
    }

    enum { HEADER_BYTES = 16, WIRE_BYTES = HEADER_BYTES + 2 * DUALDEX_POKEDEX_MAX_BYTES };
    uint8_t wire[WIRE_BYTES];
    write32_le_buf(wire + 0, (uint32_t)snapshot.max_dex_entries);
    write32_le_buf(wire + 4, (uint32_t)snapshot.national_dex_unlocked);
    write32_le_buf(wire + 8, (uint32_t)snapshot.seen_count);
    write32_le_buf(wire + 12, (uint32_t)snapshot.caught_count);
    memcpy(wire + HEADER_BYTES, snapshot.seen_bits, DUALDEX_POKEDEX_MAX_BYTES);
    memcpy(wire + HEADER_BYTES + DUALDEX_POKEDEX_MAX_BYTES, snapshot.caught_bits, DUALDEX_POKEDEX_MAX_BYTES);

    jbyteArray result = (*env)->NewByteArray(env, (jsize)WIRE_BYTES);
    if (!result) return NULL;
    (*env)->SetByteArrayRegion(env, result, 0, (jsize)WIRE_BYTES, (const jbyte*)wire);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->DeleteLocalRef(env, result);
        return NULL;
    }
    return result;
}

static void write16_le_buf(uint8_t* dst, uint16_t value) {
    dst[0] = (uint8_t)(value & 0xFFu);
    dst[1] = (uint8_t)((value >> 8) & 0xFFu);
}

static bool jni_copy_gba_iwram(uint8_t* dst, size_t dst_size) {
    if (!dst || dst_size < 0x8000u) return false;
    return jni_gba_read(0x03000000u, dst, 0x8000u);
}

/**
 * Live Trainer Card snapshot from the running Libretro core (verified FireRed / Emerald).
 *
 * Wire format (36 bytes):
 *   [0..15]  player_name[16] (NUL-padded ASCII)
 *   [16]     player_gender (0 = Male, 1 = Female)
 *   [17]     badge_count
 *   [18..19] trainer_id (u16 LE)
 *   [20..21] secret_id (u16 LE)
 *   [22..25] money (u32 LE)
 *   [26..27] play_hours (u16 LE)
 *   [28]     play_minutes (u8)
 *   [29]     play_seconds (u8)
 *   [30..31] badge_bits (u16 LE)
 *   [32..35] reserved (0)
 */
JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadTrainerCard(
    JNIEnv* env,
    jobject thiz,
    jint game_id
) {
    (void)thiz;
    size_t ewram_sz = 0;
    const uint8_t* ewram = jni_gba_ewram(&ewram_sz);
    if (!ewram || ewram_sz == 0) return NULL;

    uint8_t* iwram = (uint8_t*)malloc(0x8000u);
    if (!iwram) return NULL;
    if (!jni_copy_gba_iwram(iwram, 0x8000u)) {
        free(iwram);
        return NULL;
    }

    TrainerCardData card;
    bool ok = pokemon_read_trainer_card(ewram, ewram_sz, iwram, 0x8000u, (int)game_id, &card) && card.valid;
    free(iwram);
    if (!ok) return NULL;

    uint8_t wire[36];
    memset(wire, 0, sizeof(wire));
    memcpy(wire, card.player_name, sizeof(card.player_name));
    wire[16] = card.player_gender;
    wire[17] = card.badge_count;
    write16_le_buf(wire + 18, card.trainer_id);
    write16_le_buf(wire + 20, card.secret_id);
    write32_le_buf(wire + 22, card.money);
    write16_le_buf(wire + 26, card.play_hours);
    wire[28] = card.play_minutes;
    wire[29] = card.play_seconds;
    write16_le_buf(wire + 30, card.badge_bits);

    jbyteArray result = (*env)->NewByteArray(env, (jsize)sizeof(wire));
    if (!result) return NULL;
    (*env)->SetByteArrayRegion(env, result, 0, (jsize)sizeof(wire), (const jbyte*)wire);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->DeleteLocalRef(env, result);
        return NULL;
    }
    return result;
}

/**
 * Live 5-pocket Bag snapshot from the running Libretro core (verified FireRed / Emerald).
 *
 * Wire format (5 + 4 * sum(pocket_counts) bytes):
 *   [0..4]  pocket_counts[0..4] (each <= BAG_MAX_SLOTS_PER_POCKET)
 *   [...]   For each pocket 0..4, pocket_counts[p] pairs of (item_id u16 LE, quantity u16 LE).
 */
JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadBag(
    JNIEnv* env,
    jobject thiz,
    jint game_id
) {
    (void)thiz;
    size_t ewram_sz = 0;
    const uint8_t* ewram = jni_gba_ewram(&ewram_sz);
    if (!ewram || ewram_sz == 0) return NULL;

    uint8_t* iwram = (uint8_t*)malloc(0x8000u);
    if (!iwram) return NULL;
    if (!jni_copy_gba_iwram(iwram, 0x8000u)) {
        free(iwram);
        return NULL;
    }

    BagData bag;
    bool ok = pokemon_read_bag(ewram, ewram_sz, iwram, 0x8000u, (int)game_id, &bag) && bag.valid;
    free(iwram);
    if (!ok) return NULL;

    for (int p = 0; p < BAG_POCKET_COUNT; p++) {
        if (bag.pocket_counts[p] > BAG_MAX_SLOTS_PER_POCKET) return NULL;
    }

    uint8_t wire[BAG_POCKET_COUNT + (BAG_POCKET_COUNT * BAG_MAX_SLOTS_PER_POCKET * 4)];
    size_t pos = BAG_POCKET_COUNT;
    for (int p = 0; p < BAG_POCKET_COUNT; p++) {
        wire[p] = bag.pocket_counts[p];
        for (uint8_t s = 0; s < bag.pocket_counts[p]; s++) {
            write16_le_buf(wire + pos, bag.pockets[p][s].item_id);
            write16_le_buf(wire + pos + 2, bag.pockets[p][s].quantity);
            pos += 4;
        }
    }

    jbyteArray result = (*env)->NewByteArray(env, (jsize)pos);
    if (!result) return NULL;
    (*env)->SetByteArrayRegion(env, result, 0, (jsize)pos, (const jbyte*)wire);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->DeleteLocalRef(env, result);
        return NULL;
    }
    return result;
}

// -------------------------------------------------------------
// Libretro Emulator Host JNI
// -------------------------------------------------------------

JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeLoadCore(JNIEnv* env, jobject thiz, jstring core_path) {
    (void)thiz;
    if (!core_path) return JNI_FALSE;

    const char* path_str = (*env)->GetStringUTFChars(env, core_path, NULL);
    if (!path_str) return JNI_FALSE;
    jni_reset_active_battler_cache();
    bool ok = libretro_host_load_core(path_str);
    (*env)->ReleaseStringUTFChars(env, core_path, path_str);

    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeUnloadCore(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    jni_reset_active_battler_cache();
    libretro_host_unload_core();
}

/* The host maps the file read-only itself, so no image byte ever crosses into the JVM heap. */
JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeLoadGamePath(JNIEnv* env, jobject thiz, jstring game_path,
                                                          jint system_id) {
    (void)thiz;
    if (!game_path) return JNI_FALSE;

    const char* path_str = (*env)->GetStringUTFChars(env, game_path, NULL);
    if (!path_str) return JNI_FALSE;
    jni_reset_active_battler_cache();
    bool ok = libretro_host_load_game_path(path_str, (DualDexSystemId)system_id);
    (*env)->ReleaseStringUTFChars(env, game_path, path_str);

    return ok ? JNI_TRUE : JNI_FALSE;
}

static int16_t jni_clamp_axis(jint value) {
    if (value < -0x7fff) return -0x7fff;
    if (value > 0x7fff) return 0x7fff;
    return (int16_t)value;
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeSetPointer(JNIEnv* env, jobject thiz, jint x, jint y,
                                                        jboolean pressed) {
    (void)env;
    (void)thiz;
    libretro_host_set_pointer(jni_clamp_axis(x), jni_clamp_axis(y), pressed == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeSetMicActive(JNIEnv* env, jobject thiz, jboolean active) {
    (void)env;
    (void)thiz;
    libretro_host_set_mic_active(active == JNI_TRUE);
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeSetLidClosed(JNIEnv* env, jobject thiz, jboolean closed) {
    (void)env;
    (void)thiz;
    libretro_host_set_lid_closed(closed == JNI_TRUE);
}

JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeLoadRom(JNIEnv* env, jobject thiz, jstring rom_path,
                                                     jint system_id) {
    (void)thiz;
    if (!rom_path) return JNI_FALSE;

    const char* path_str = (*env)->GetStringUTFChars(env, rom_path, NULL);
    if (!path_str) return JNI_FALSE;
    jni_reset_active_battler_cache();
    bool ok = libretro_host_load_rom_for_system(path_str, (DualDexSystemId)system_id);
    (*env)->ReleaseStringUTFChars(env, rom_path, path_str);

    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeSetCoreOption(JNIEnv* env, jobject thiz, jstring key,
                                                           jstring value) {
    (void)thiz;
    if (!key || !value) return JNI_FALSE;
    const char* key_str = (*env)->GetStringUTFChars(env, key, NULL);
    if (!key_str) return JNI_FALSE;
    const char* value_str = (*env)->GetStringUTFChars(env, value, NULL);
    bool ok = value_str && libretro_host_set_core_option(key_str, value_str);
    if (value_str) (*env)->ReleaseStringUTFChars(env, value, value_str);
    (*env)->ReleaseStringUTFChars(env, key, key_str);
    return ok ? JNI_TRUE : JNI_FALSE;
}

/* A null directory clears it, so the core's directory query fails instead of seeing a stale path. */
JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeSetDirectories(JNIEnv* env, jobject thiz, jstring system_dir,
                                                            jstring save_dir) {
    (void)thiz;
    const char* system_str = system_dir ? (*env)->GetStringUTFChars(env, system_dir, NULL) : NULL;
    if (system_dir && !system_str) return JNI_FALSE;
    const char* save_str = save_dir ? (*env)->GetStringUTFChars(env, save_dir, NULL) : NULL;
    bool ok = !save_dir || save_str;
    if (ok) {
        ok = libretro_host_set_system_directory(system_str);
        ok = libretro_host_set_save_directory(save_str) && ok;
    }
    if (save_str) (*env)->ReleaseStringUTFChars(env, save_dir, save_str);
    if (system_str) (*env)->ReleaseStringUTFChars(env, system_dir, system_str);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeStepFrame(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    libretro_host_step_frame();
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeSetInputButtons(JNIEnv* env, jobject thiz, jint button_mask) {
    (void)env;
    (void)thiz;
    libretro_host_set_input_buttons((uint32_t)button_mask);
}

/*
 * libretro's XRGB8888 is B,G,R,X in memory. Every JVM consumer (the GL_RGBA upload, slot thumbnails)
 * reads format 1 as R,G,B,X, so the copy is converted here, once. Rows are already packed.
 */
static void jni_bgrx_to_rgbx(void* pixels, size_t count) {
    unsigned char* p = (unsigned char*)pixels;
    for (size_t i = 0; i < count; i++, p += 4) {
        uint32_t v;
        memcpy(&v, p, sizeof(v));
        v = (v & 0xff00ff00u) | ((v >> 16) & 0xffu) | ((v & 0xffu) << 16);
        memcpy(p, &v, sizeof(v));
    }
}

JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeGetVideoFrame(
    JNIEnv* env,
    jobject thiz,
    jobject direct_buffer,
    jintArray out_metadata
) {
    (void)thiz;
    void* dst = (*env)->GetDirectBufferAddress(env, direct_buffer);
    if (!dst) return JNI_FALSE;

    jlong dst_capacity = (*env)->GetDirectBufferCapacity(env, direct_buffer);
    if (dst_capacity <= 0) return JNI_FALSE;

    unsigned int w = 0, h = 0;
    size_t pitch = 0;
    int fmt = 0;

    bool ok = libretro_host_copy_video_frame(dst, (size_t)dst_capacity, &w, &h, &pitch, &fmt);
    if (!ok) return JNI_FALSE;
    if (fmt == 1) jni_bgrx_to_rgbx(dst, pitch / 4 * h);

    if (out_metadata) {
        jint meta[4] = {
            (jint)w,
            (jint)h,
            (jint)pitch,
            (jint)fmt
        };
        (*env)->SetIntArrayRegion(env, out_metadata, 0, 4, meta);
    }

    return JNI_TRUE;
}

JNIEXPORT jint JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeGetAudioSamples(
    JNIEnv* env,
    jobject thiz,
    jshortArray out_buffer
) {
    (void)thiz;
    if (!out_buffer) return 0;
    jsize len = (*env)->GetArrayLength(env, out_buffer);
    jshort* buf = (*env)->GetShortArrayElements(env, out_buffer, NULL);
    size_t read = libretro_host_get_audio_samples((int16_t*)buf, (size_t)len);
    (*env)->ReleaseShortArrayElements(env, out_buffer, buf, 0);
    return (jint)read;
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeClearAudio(
    JNIEnv* env,
    jobject thiz
) {
    (void)env;
    (void)thiz;
    libretro_host_clear_audio();
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeSetTargetAudioSampleRate(
    JNIEnv* env,
    jobject thiz,
    jint rate
) {
    (void)env;
    (void)thiz;
    libretro_host_set_target_audio_sample_rate((uint32_t)rate);
}

JNIEXPORT jint JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeGetOutputAudioSampleRate(
    JNIEnv* env,
    jobject thiz
) {
    (void)env;
    (void)thiz;
    return (jint)libretro_host_get_output_sample_rate();
}

/**
 * Last observed active-battler results.
 *
 * `known` is tracked next to each slot on purpose: a slot of 0 is a real party slot, so it can
 * never double as "unknown". Callers receive -1 unless the native reader resolved the slot from
 * authoritative battler state in the same read that produced the party.
 */
static int8_t  s_last_active_battler_slot = -1;
static bool    s_last_active_battler_known = false;
static int8_t  s_last_active_enemy_battler_slot = -1;
static bool    s_last_active_enemy_battler_known = false;
static int8_t  s_last_active_enemy_state = ACTIVE_ENEMY_UNKNOWN;
static int8_t  s_last_active_enemy_battler_index = -1;
static uint8_t s_last_opponent_battler_count = 0;
static bool    s_last_active_enemy_fainted = false;

// Return every cached battler answer to its initial unknown/empty value. Called whenever no
// GBA session backs the cache (load/unload/reset/cleanup, or EWRAM unavailable) so a stale slot
// from a previous game or session can never be reported.
static void jni_reset_active_battler_cache(void) {
    s_last_active_battler_slot = -1;
    s_last_active_battler_known = false;
    s_last_active_enemy_battler_slot = -1;
    s_last_active_enemy_battler_known = false;
    s_last_active_enemy_state = ACTIVE_ENEMY_UNKNOWN;
    s_last_active_enemy_battler_index = -1;
    s_last_opponent_battler_count = 0;
    s_last_active_enemy_fainted = false;
}

/**
 * Bounds-checked absolute-address reader handed to the production native readers.
 *
 * Heart & Soul 2.0.5 keeps the authoritative battle-lifecycle flag (`gMain.inBattle`) in IWRAM
 * while the battle globals live in EWRAM, so the readers need a region-checked reader rather
 * than only the EWRAM pointer. libretro_host_read_gba_address performs that check against the
 * region table the core published and returns false for anything unmapped.
 */
static bool dualdex_jni_gba_read(void* user, uint32_t gba_address, uint8_t* out, size_t length) {
    (void)user;
    return jni_gba_read(gba_address, out, length);
}

JNIEXPORT jobjectArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeReadPcBoxFromCore(
    JNIEnv* env, jobject thiz, jint game_id, jint box_index, jintArray metadata
) {
    (void)thiz;
    enum { HEADER_WORDS = 4, SLOT_WORDS = 3, WORDS = HEADER_WORDS + DUALDEX_PC_BOX_MAX_SLOTS * SLOT_WORDS };
    if (!metadata || (*env)->GetArrayLength(env, metadata) != WORDS) return NULL;
    if (!jni_gba_session_active()) {
        const jint status = PC_BOX_UNSUPPORTED;
        (*env)->SetIntArrayRegion(env, metadata, 0, 1, &status);
        return NULL;
    }

    PcBoxRawSnapshot snapshot;
    const PcBoxAvailability availability = pokemon_read_pc_box_gba(
        dualdex_jni_gba_read, NULL, (GbaGameId)game_id, box_index, &snapshot);
    if (availability != PC_BOX_AVAILABLE) {
        const jint status = availability;
        (*env)->SetIntArrayRegion(env, metadata, 0, 1, &status);
        return NULL;
    }

    init_class_cache(env);
    if (!g_parsed_pokemon_cls || !g_parsed_pokemon_ctor) return NULL;
    jobjectArray mons = (*env)->NewObjectArray(env, snapshot.slot_count, g_parsed_pokemon_cls, NULL);
    if (!mons) return NULL;

    jint words[WORDS] = { availability, snapshot.box_index, snapshot.box_count, snapshot.current_box };
    for (uint8_t i = 0; i < snapshot.slot_count; i++) {
        const PcBoxRawSlot* slot = &snapshot.slots[i];
        if (!slot->mon.species) continue;
        jobject mon = create_parsed_pokemon_object(env, &slot->mon);
        if (!mon) return NULL;
        (*env)->SetObjectArrayElement(env, mons, i, mon);
        (*env)->DeleteLocalRef(env, mon);
        if ((*env)->ExceptionCheck(env)) return NULL;

        const int offset = HEADER_WORDS + i * SLOT_WORDS;
        words[offset] = slot->national_dex;
        words[offset + 1] = slot->ability_id;
        words[offset + 2] = slot->growth_rate;
    }
    (*env)->SetIntArrayRegion(env, metadata, 0, WORDS, words);
    return mons;
}

JNIEXPORT jobjectArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeReadPartyFromCore(JNIEnv* env, jobject thiz, jint game_id) {
    (void)thiz;
    init_class_cache(env);
    if (!g_parsed_pokemon_cls || !g_parsed_pokemon_ctor) {
        LOGE("nativeReadPartyFromCore: g_parsed_pokemon_cls or ctor is NULL!");
        return NULL;
    }

    size_t ewram_sz = 0;
    uint8_t* ewram = jni_gba_ewram(&ewram_sz);
    if (!ewram || ewram_sz == 0) {
        jni_reset_active_battler_cache();
        return NULL;
    }

    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
    if (!cfg) {
        // Fail closed: an unknown/unsupported game has no verified memory layout, so no parsing is
        // attempted and no previously observed battler slot may survive.
        s_last_active_battler_slot = -1;
        s_last_active_battler_known = false;
        LOGI("nativeReadPartyFromCore: game_id=%d has no supported layout; party unavailable", game_id);
        return NULL;
    }

    PartySnapshot snapshot;
    uint8_t count = 0;
    if (cfg->storage_layout == PKMN_STORAGE_ROWE_76) {
        int rowe_res = pokemon_read_rowe_player_party_gba(
            dualdex_jni_gba_read, NULL, ewram, ewram_sz, cfg, &snapshot);
        if (rowe_res < 0) {
            s_last_active_battler_known = false;
            s_last_active_battler_slot = -1;
            return NULL;
        }
        count = (uint8_t)rowe_res;
        s_last_active_battler_known = snapshot.active_battler_known;
        s_last_active_battler_slot = snapshot.active_battler_known ? snapshot.active_battler_slot : -1;
    } else {
        count = pokemon_read_player_party_gba(
            dualdex_jni_gba_read, NULL, ewram, ewram_sz, cfg, &snapshot);
        s_last_active_battler_known = snapshot.active_battler_known;
        s_last_active_battler_slot = snapshot.active_battler_known ? snapshot.active_battler_slot : -1;
    }

    static int s_party_log_counter = 0;
    if ((++s_party_log_counter % 30) == 1) {
        LOGI("nativeReadPartyFromCore: game_id=%d, ewram_sz=%zu, count=%d, lead_species=%d, lead_nickname='%s', lead_level=%d",
             game_id, ewram_sz, count,
             count > 0 ? snapshot.members[0].species : 0,
             count > 0 ? snapshot.members[0].nickname : "None",
             count > 0 ? snapshot.members[0].level : 0);
    }

    return create_party_array(env, &snapshot, count);
}

JNIEXPORT jobjectArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeReadEnemyPartyFromCore(JNIEnv* env, jobject thiz, jint game_id) {
    (void)thiz;
    init_class_cache(env);
    if (!g_parsed_pokemon_cls || !g_parsed_pokemon_ctor) {
        LOGE("nativeReadEnemyPartyFromCore: g_parsed_pokemon_cls or ctor is NULL!");
        return NULL;
    }

    size_t ewram_sz = 0;
    uint8_t* ewram = jni_gba_ewram(&ewram_sz);
    if (!ewram || ewram_sz == 0) {
        jni_reset_active_battler_cache();
        return NULL;
    }

    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
    if (!cfg) {
        s_last_active_enemy_battler_slot = -1;
        s_last_active_enemy_battler_known = false;
        s_last_active_enemy_state = ACTIVE_ENEMY_UNKNOWN;
        s_last_active_enemy_battler_index = -1;
        s_last_opponent_battler_count = 0;
        s_last_active_enemy_fainted = false;
        LOGI("nativeReadEnemyPartyFromCore: game_id=%d has no supported enemy layout; enemy party unavailable", game_id);
        return NULL;
    }

    PartySnapshot snapshot;
    ActiveEnemyInfo enemy_info;
    uint8_t count = pokemon_read_enemy_party_gba(
        dualdex_jni_gba_read, NULL, ewram, ewram_sz, cfg, &snapshot);
    pokemon_resolve_active_enemy(dualdex_jni_gba_read, NULL, ewram, ewram_sz, cfg, &snapshot, &enemy_info);

    s_last_active_enemy_state = (int8_t)enemy_info.state;
    s_last_active_enemy_battler_index = enemy_info.battler_index;
    s_last_opponent_battler_count = enemy_info.opponent_battlers;
    s_last_active_enemy_fainted = enemy_info.fainted;
    s_last_active_enemy_battler_known = (enemy_info.state == ACTIVE_ENEMY_SLOT);
    s_last_active_enemy_battler_slot =
        (enemy_info.state == ACTIVE_ENEMY_SLOT) ? enemy_info.party_slot : -1;

    return create_party_array(env, &snapshot, count);
}

JNIEXPORT jint JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeGetActiveBattlerSlot(JNIEnv* env, jobject thiz, jint game_id) {
    (void)env;
    (void)thiz;
    (void)game_id;
    if (!jni_gba_session_active()) return -1;
    // -1 is the only "unknown" answer. Slot 0 is never used as a stand-in for it.
    return s_last_active_battler_known ? (jint)s_last_active_battler_slot : -1;
}

JNIEXPORT jint JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeGetActiveEnemyBattlerSlot(JNIEnv* env, jobject thiz, jint game_id) {
    (void)env;
    (void)thiz;
    (void)game_id;
    if (!jni_gba_session_active()) return -1;
    return s_last_active_enemy_battler_known ? (jint)s_last_active_enemy_battler_slot : -1;
}

/**
 * Active-opponent resolution as an explicit tuple rather than an ambiguous integer.
 *
 * Layout: [0] ActiveEnemyState, [1] opponent battler index (-1 unknown),
 *         [2] enemy party slot (-1 unknown/ambiguous/none), [3] active opponent battler count,
 *         [4] fainted flag (1 when the resolved opponent is at 0 HP).
 *
 * Returning the state alongside the slot is what removes the old "is 0 a slot or 'unknown'?"
 * ambiguity: a caller that needs a slot must check element [0] == ACTIVE_ENEMY_SLOT.
 */
JNIEXPORT jintArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeResolveActiveEnemy(JNIEnv* env, jobject thiz, jint game_id) {
    (void)thiz;
    size_t ewram_sz = 0;
    uint8_t* ewram = jni_gba_ewram(&ewram_sz);
    if (!ewram || ewram_sz == 0) jni_reset_active_battler_cache();

    jint values[5] = {
        (jint)ACTIVE_ENEMY_UNKNOWN, -1, -1, 0, 0
    };

    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
    if (ewram && ewram_sz > 0 && cfg) {
        PartySnapshot snapshot;
        ActiveEnemyInfo info;
        pokemon_resolve_active_enemy(dualdex_jni_gba_read, NULL, ewram, ewram_sz, cfg, &snapshot, &info);

        values[0] = (jint)info.state;
        values[1] = (jint)info.battler_index;
        values[2] = (jint)info.party_slot;
        values[3] = (jint)info.opponent_battlers;
        values[4] = info.fainted ? 1 : 0;

        s_last_active_enemy_state = (int8_t)info.state;
        s_last_active_enemy_battler_index = info.battler_index;
        s_last_opponent_battler_count = info.opponent_battlers;
        s_last_active_enemy_fainted = info.fainted;
        s_last_active_enemy_battler_known = (info.state == ACTIVE_ENEMY_SLOT);
        s_last_active_enemy_battler_slot = (info.state == ACTIVE_ENEMY_SLOT) ? info.party_slot : -1;
    }

    jintArray result = (*env)->NewIntArray(env, 5);
    if (!result) return NULL;
    (*env)->SetIntArrayRegion(env, result, 0, 5, values);
    return result;
}

JNIEXPORT jintArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeReadBattleStatStages(JNIEnv* env, jobject thiz, jint game_id, jint battler_index) {
    (void)thiz;
    size_t ewram_sz = 0;
    uint8_t* ewram = jni_gba_ewram(&ewram_sz);
    if (!ewram || ewram_sz == 0) return NULL;

    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
    if (!cfg) return NULL;

    int8_t stages[7];
    bool ok = pokemon_read_battle_stat_stages_gba(dualdex_jni_gba_read, NULL, ewram, ewram_sz,
                                                cfg, (uint8_t)battler_index, stages);
    if (!ok) return NULL;

    jintArray result = (*env)->NewIntArray(env, 7);
    if (!result) return NULL;

    jint int_stages[7];
    for (int i = 0; i < 7; i++) {
        int_stages[i] = (jint)stages[i];
    }
    (*env)->SetIntArrayRegion(env, result, 0, 7, int_stages);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeReadBattleUiState(JNIEnv* env, jobject thiz, jint game_id) {
    (void)env;
    (void)thiz;
    size_t ewram_sz = 0;
    uint8_t* ewram = jni_gba_ewram(&ewram_sz);
    if (!ewram || ewram_sz == 0) return 0;

    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
    if (!cfg) return 0;
    return (jint)pokemon_read_battle_ui_gba(dualdex_jni_gba_read, NULL, ewram, ewram_sz, cfg);
}

/**
 * H&S 2.0.5 SaveBlock3.challengeSettings as a typed flat tuple.
 *
 * Layout: [0] ChallengeSettingsStatus, then one triple per decoded field in the
 * fixed model order:
 *         [1+3i] observed (1 when the field was decoded from live memory),
 *         [2+3i] raw decoded value (undefined when observed == 0),
 *         [3+3i] out-of-domain flag (1 when the pinned source never assigns
 *                this value; never set for 1-bit fields).
 *
 * A failed/unauthorized read returns status 0 with all triples zeroed: the
 * caller must not substitute source defaults, and a zero field value from a
 * REAL read (observed == 1, raw == 0) is a legitimate observation, not a
 * failure.
 */
JNIEXPORT jintArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeReadChallengeSettings(JNIEnv* env, jobject thiz, jint game_id) {
    (void)thiz;
    size_t ewram_sz = 0;
    uint8_t* ewram = jni_gba_ewram(&ewram_sz);

    ChallengeSettingsSnapshot snapshot;
    bool ok = false;
    if (ewram && ewram_sz > 0) {
        const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
        if (cfg) {
            ok = pokemon_read_challenge_settings_gba(
                dualdex_jni_gba_read, NULL, ewram, ewram_sz, cfg, &snapshot);
        }
    }
    if (!ok) {
        // Fail closed: status 0 (UNAVAILABLE), everything else zero.
        memset(&snapshot, 0, sizeof(snapshot));
        snapshot.status = CHALLENGE_SETTINGS_UNAVAILABLE;
    }

    const ChallengeSettingField* fields[] = {
        &snapshot.option_style,
        &snapshot.tx_mode_fairy_types,
        &snapshot.tx_random_type,
        &snapshot.tx_random_type_effectiveness,
        &snapshot.tx_random_abilities,
        &snapshot.tx_random_moves,
        &snapshot.tx_challenges_no_evs,
        &snapshot.tx_challenges_base_stat_equalizer,
        &snapshot.tx_challenges_mirror,
        &snapshot.tx_challenges_mirror_thief,
        &snapshot.tx_challenges_trainer_scaling_ivs,
        &snapshot.tx_challenges_trainer_scaling_evs,
        &snapshot.tx_challenges_max_party_ivs,
        &snapshot.tx_mode_sturdy,
        &snapshot.tx_challenges_level_cap,
        &snapshot.tx_challenges_exp_multiplier,
        &snapshot.tx_mode_legendary_abilities
    };
    const size_t field_count = sizeof(fields) / sizeof(fields[0]);

    jint values[1 + 17 * 3];
    values[0] = (jint)snapshot.status;
    for (size_t i = 0; i < field_count; i++) {
        values[1 + 3 * i + 0] = fields[i]->observed ? 1 : 0;
        values[1 + 3 * i + 1] = (jint)fields[i]->raw;
        values[1 + 3 * i + 2] = fields[i]->invalid ? 1 : 0;
    }

    jintArray result = (*env)->NewIntArray(env, (jsize)(1 + 3 * field_count));
    if (!result) return NULL;
    (*env)->SetIntArrayRegion(env, result, 0, (jsize)(1 + 3 * field_count), values);
    return result;
}

/**
 * The tuple length of the native battler-runtime-state flat tuple.
 *
 * Centralized so JNI (nativeReadBattlerRuntimeState), the Kotlin decoder
 * (HnsBattlerRuntimeState.fromNativeArray), and the capability policy can
 * never silently drift apart.  Every public surface that touches this tuple
 * references BATTLER_RUNTIME_STATE_TUPLE_LEN instead of a local literal.
 */
/* Legacy 103 words preserved. [103] packet presence; [104..161] version 1:
 * version/count/absent/followMe[2]/actionFlags + 4 x 13 indexed records.
 * See read_doubles_operands and HnsDoublesRuntimeState.decode. */
/* [178] ateBerry observed (Belch party-state authority), [179] PartyState.ateBerry for the
 * authoritative party slot. [180] autotomizeCount observed, [181] Volatiles.autotomizeCount (0..255).
 * Appended; legacy indexes [0..179] are unchanged.
 * [182..203] live move-power operands, each group behind its own observed bit:
 * [182] friendship observed, [183] friendship; [184] moves/pp observed, [185..188] moves,
 * [189..192] pp; [193] volatile counters observed, [194] stockpileCounter, [195] furyCutterCounter;
 * [196] timesGotHit observed, [197] value; [198] stompingTantrumTimer observed, [199] value;
 * [200] own-side retaliateTimer observed, [201] value; [202] echoedVoiceCounter observed, [203] value.
 * [204..207] accuracy operands: [204] battlerWithSureHit observed, [205] target battler index + 1 or 0;
 * [206] usedMicleBerry observed, [207] value. */
#define BATTLER_RUNTIME_STATE_TUPLE_LEN 208

/**
 * Live battler ability + effective types + current held item for one authoritative
 * active H&S 2.0.5 battler, as a typed flat tuple.
 *
 * Layout: [0] BattlerRuntimeStateStatus, [1] battler index (-1 = none), [2] party slot
 * (-1 = unknown), [3] partySlotKnown, [4] abilityObserved, [5] abilityInvalid,
 * [6] ability id, [7] typesObserved, [8] typesInvalid, [9] type count,
 * [10..12] raw type values, [13] itemObserved, [14] itemInvalid, [15] item id,
 * [16] statsObserved, [17..21] raw atk, def, spe, spa, spd,
 * [22] stagesObserved, [23..30] stat stages, [31] badgesObserved,
 * [32..36] badge boost atk, def, spe, spa, spd, [37] raw badges byte,
 * [38] absentBattlerFlags flags (0 when not readable, possibly unreliable),
 * [39] absentFlagsReadable (1 when the absent_flags field was actually read,
 * 0 for both 'no absent battlers' and 'unreadable'),
 * [40] battlersCount (gBattlersCount: 2 singles / 4 doubles; 0 when unreadable),
 * [41] battlersCountReadable (1 when the battlers_count field was actually read,
 * 0 when it was never read),
 *         NOTE: absent_flags_readable distinguishes "the read produced 0" from
 *         "the read never happened" so Kotlin can't conflate 'none absent' with
 *         'unreadable'. The same rule applies to battlers_count: 0 means
 *         'unreadable', never 'zero battlers'.
 * [42] hpObserved, [43] hp, [44] maxHp, [45] statusObserved, [46] status1,
 * [47] volatilesObserved, [48] volatileElectrified, [49] volatileGlaiveRush,
 * [50] volatileMinimize, [51] volatileSemiInvulnerable,
 * [52] gimmickObserved, [53] activeGimmick,
 * [54] fieldStatusesReadable, [55] fieldStatuses,
 * [56] weatherReadable, [57] battleWeather,
 * [58] sideStatusesReadable, [59] sideStatuses,
 * [60] volatileChargeTimer, [61] volatileTarShot,
 * [62] volatileForesight, [63] volatileMiracleEye, [64] volatileRoot,
 * [65] volatileSmackDown, [66] volatileTelekinesis, [67] volatileMagnetRise,
 * [68] volatileGastroAcid, [69] volatileRoostActive,
 * [70] volatileSubstitute, [71] volatileEndured.
 * [72] speciesObserved, [73] current species id from gBattleMons[battler].species,
 * [74] switchInPhaseObserved, [75] switchInEventsSettled,
 * [76] personalityObserved, [77] live personality,
 * [78] slowStartTimer, [79] flashFireBoosted, [80] transformed,
 * [81] boosterEnergyActivated, [82] paradoxBoostedStat,
 * [83..86] Vessel/Sword/Tablets/Beads of Ruin volatile flags,
 * [87] isFirstTurnObserved, [88] raw two-bit isFirstTurn,
 * [89] supremeOverlordCounterObserved, [90] stored counter,
 * [91] selectedGimmickObserved, [92] selectedGimmick (NONE when playerSelect is false),
 * [93] analyticTurnOrderObserved, [94] analyticTurnOrder (0 unknown, 1 last, 2 not last),
 * [95] neutralizingGas, [96] current move ID for the observed Analytic action.
 * [97] volatileEmbargo, [98] metronomeItemCounter, [99] transformedMonSpecies.
 *         Every Gap C4e `*Observed` bit separates an observed neutral value
 *         (bit 1, payload 0) from a field that was never read (bit 0). Slots
 *         [60]/[61] are only meaningful while [47] volatilesObserved is 1;
 *         [62..71] are the review-round-4 persistent volatiles and are only
 *         meaningful while [47] volatilesObserved is 1.
 *
 * A failed/unauthorized read returns status 0 (UNAVAILABLE) with everything else
 * zeroed: the caller must not substitute a declared ability, a party slot or a
 * previous observation, and AMBIGUOUS (doubles) publishes no ability at all.
 * ITEM_NONE (0) is an authoritative item observation, never an unknown.
 */
JNIEXPORT jintArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeReadBattlerRuntimeState(JNIEnv* env, jobject thiz, jint game_id, jint role) {
    (void)thiz;
    size_t ewram_sz = 0;
    uint8_t* ewram = jni_gba_ewram(&ewram_sz);

    BattlerRuntimeState state;
    // Pre-zeroed so a read that never ran (no EWRAM, unknown game) is a clean UNAVAILABLE too.
    memset(&state, 0, sizeof(state));
    state.status = BATTLER_RUNTIME_STATE_UNAVAILABLE;
    state.battler_index = -1;
    state.party_slot = -1;
    bool ok = false;
    if (ewram && ewram_sz > 0 &&
        (role >= 0 && role <= (jint)BATTLER_ROLE_INDEX_3)) {
        const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
        if (cfg) {
            ok = pokemon_read_battler_runtime_state_gba(
                dualdex_jni_gba_read, NULL, ewram, ewram_sz, cfg,
                (BattlerRole)role, &state);
        }
    }
    if (!ok) {
        // Fail closed. The reader leaves exactly UNAVAILABLE or AMBIGUOUS in status (with every
        // field zeroed, so no ability, battler or slot survives); a read that never ran keeps
        // the pre-set UNAVAILABLE. Both must publish no observation data.
        if (state.status != BATTLER_RUNTIME_STATE_AMBIGUOUS) {
            state.status = BATTLER_RUNTIME_STATE_UNAVAILABLE;
        }
        state.battler_index = -1;
        state.party_slot = -1;
    }

    /* P0 FIX: stack buffer sized to the centralized constant, not 38. */
    jint values[BATTLER_RUNTIME_STATE_TUPLE_LEN];
    memset(values, 0, sizeof(values));
    values[0] = (jint)state.status;
    values[1] = (jint)state.battler_index;
    values[2] = (jint)state.party_slot;
    values[3] = state.party_slot_known ? 1 : 0;
    values[4] = state.ability_observed ? 1 : 0;
    values[5] = state.ability_invalid ? 1 : 0;
    values[6] = (jint)state.ability_id;
    values[7] = state.types_observed ? 1 : 0;
    values[8] = state.types_invalid ? 1 : 0;
    values[9] = (jint)state.type_count;
    for (int t = 0; t < 3 && t < (int)state.type_count; t++) {
        values[10 + t] = (jint)state.types[t];
    }
    values[13] = state.item_observed ? 1 : 0;
    values[14] = state.item_invalid ? 1 : 0;
    values[15] = (jint)state.item_id;
    values[16] = state.stats_observed ? 1 : 0;
    values[17] = (jint)state.raw_attack;
    values[18] = (jint)state.raw_defense;
    values[19] = (jint)state.raw_speed;
    values[20] = (jint)state.raw_sp_attack;
    values[21] = (jint)state.raw_sp_defense;
    values[22] = state.stages_observed ? 1 : 0;
    for (int s = 0; s < 8; s++) {
        values[23 + s] = (jint)state.stat_stages[s];
    }
    values[31] = state.badges_observed ? 1 : 0;
    values[32] = state.badge_boost_atk ? 1 : 0;
    values[33] = state.badge_boost_def ? 1 : 0;
    values[34] = state.badge_boost_spe ? 1 : 0;
    values[35] = state.badge_boost_spa ? 1 : 0;
    values[36] = state.badge_boost_spd ? 1 : 0;
    values[37] = (jint)state.raw_badges_byte;
    values[38] = (jint)state.absent_battler_flags;
    /* [39] absentFlagsReadable: 1 when the native reader actually read gAbsentBattlerFlags,
     * 0 when the read never ran or the layout does not declare the field. */
    values[39] = (state.absent_flags_readable) ? 1 : 0;
    /* [40]/[41] battlersCount + readability: battle-level gBattlersCount carried
     * verbatim from the authoritative battle observation. 0 with the readable bit
     * clear means 'never read'; the count must never be inferred from the game
     * type (that is topology inference, forbidden by the C4c authority rule). */
    values[40] = (jint)state.battlers_count;
    values[41] = (state.battlers_count_readable) ? 1 : 0;
    /* [42..55] Gap C4e live damage operands. Each `*Observed` bit distinguishes "the read
     * produced a neutral value" (1 with a zero payload) from "the field was never read"
     * (0), so Kotlin can never conflate a real zero with an unobserved one. */
    values[42] = (state.hp_observed) ? 1 : 0;
    values[43] = (jint)state.hp;
    values[44] = (jint)state.max_hp;
    values[45] = (state.status_observed) ? 1 : 0;
    values[46] = (jint)state.status1;
    values[47] = (state.volatiles_observed) ? 1 : 0;
    values[48] = (state.volatile_electrified) ? 1 : 0;
    values[49] = (state.volatile_glaive_rush) ? 1 : 0;
    values[50] = (state.volatile_minimize) ? 1 : 0;
    values[51] = (jint)state.volatile_semi_invulnerable;
    values[52] = (state.gimmick_observed) ? 1 : 0;
    values[53] = (jint)state.active_gimmick;
    values[54] = (state.field_statuses_readable) ? 1 : 0;
    values[55] = (jint)state.field_statuses;
    /* [56..59] Gap C4e correction: the live field conditions the ordinary Ready path depends on.
     * A missing readability bit leaves the value unobserved, never neutral. */
    values[56] = (state.weather_readable) ? 1 : 0;
    values[57] = (jint)state.battle_weather;
    values[58] = (state.side_statuses_readable) ? 1 : 0;
    values[59] = (jint)state.side_statuses;
    /* [60]/[61] Gap C4e correction: the two generic ordinary-damage volatile modifiers
     * (Charge's Electric x2 via chargeTimer, Tar Shot's Fire x2 via tarShot). They are
     * only meaningful while [47] volatilesObserved is 1; the reader's fail-closed window
     * guarantees both were decoded in the same read. */
    values[60] = (jint)state.volatile_charge_timer;
    values[61] = (state.volatile_tar_shot) ? 1 : 0;
    /* [62..69] Gap C4e correction (review round 4): persistent volatiles the pinned ordinary
     * damage path reads (Foresight / Miracle Eye type-immunity bypass, Ingrain / Smack Down
     * grounding, Telekinesis / Magnet Rise ungrounding, Gastro Acid ability suppression,
     * Roost effective-type change). They are decoded from the same window as [48..51] and
     * are only meaningful while [47] volatilesObserved is 1. */
    values[62] = (state.volatile_foresight) ? 1 : 0;
    values[63] = (state.volatile_miracle_eye) ? 1 : 0;
    values[64] = (state.volatile_root) ? 1 : 0;
    values[65] = (state.volatile_smack_down) ? 1 : 0;
    values[66] = (state.volatile_telekinesis) ? 1 : 0;
    values[67] = (state.volatile_magnet_rise) ? 1 : 0;
    values[68] = (state.volatile_gastro_acid) ? 1 : 0;
    values[69] = (state.volatile_roost_active) ? 1 : 0;
    /* [70]/[71] GetAdjustedDamage states: a substitute redirects the computed damage and
     * `endured` caps it at HP-1. Same window, same [47] authority. */
    values[70] = (state.volatile_substitute) ? 1 : 0;
    values[71] = (state.volatile_endured) ? 1 : 0;
    values[72] = (state.species_observed) ? 1 : 0;
    values[73] = (jint)state.species_id;
    values[74] = (state.switch_in_phase_observed) ? 1 : 0;
    values[75] = (state.switch_in_events_settled) ? 1 : 0;
    values[76] = state.personality_observed ? 1 : 0;
    values[77] = (jint)state.personality;
    values[78] = (jint)state.volatile_slow_start_timer;
    values[79] = state.volatile_flash_fire_boosted ? 1 : 0;
    values[80] = state.volatile_transformed ? 1 : 0;
    values[81] = state.volatile_booster_energy_activated ? 1 : 0;
    values[82] = (jint)state.volatile_paradox_boosted_stat;
    values[83] = state.volatile_vessel_of_ruin ? 1 : 0;
    values[84] = state.volatile_sword_of_ruin ? 1 : 0;
    values[85] = state.volatile_tablets_of_ruin ? 1 : 0;
    values[86] = state.volatile_beads_of_ruin ? 1 : 0;
    values[87] = state.first_turn_observed ? 1 : 0;
    values[88] = (jint)state.is_first_turn;
    values[89] = state.supreme_overlord_counter_observed ? 1 : 0;
    values[90] = (jint)state.supreme_overlord_counter;
    values[91] = state.selected_gimmick_observed ? 1 : 0;
    values[92] = (jint)state.selected_gimmick;
    values[93] = state.analytic_turn_order_observed ? 1 : 0;
    values[94] = (jint)state.analytic_turn_order;
    values[95] = state.volatile_neutralizing_gas ? 1 : 0;
    values[96] = (jint)state.analytic_current_move;
    values[97] = state.volatile_embargo ? 1 : 0;
    values[98] = (jint)state.volatile_metronome_item_counter;
    values[99] = (jint)state.volatile_transformed_mon_species;
    values[100] = (jint)HNS_LIVE_NUM_SPECIES;
    values[101] = (jint)HNS_LIVE_BP_VOLATILE_METRONOME_ITEM_COUNTER_WIDTH;
    values[102] = (jint)HNS_LIVE_BP_VOLATILE_TRANSFORMED_MON_SPECIES_WIDTH;

    values[103] = state.doubles_observed ? 1 : 0;
    for (int i = 0; i < 58; i++) values[104 + i] = (jint)state.doubles_operands[i];
    /* Additive versioned Heal Block payload; legacy 162 words stay intact. */
    values[162] = 1;
    values[163] = state.heal_block_observed ? 1 : 0;
    values[164] = state.volatile_heal_block ? 1 : 0;
    /* Rollout payload v1; all legacy indices preserved. */
    values[165] = 1;
    values[166] = state.rollout_state_observed ? 1 : 0;
    values[167] = state.volatile_rollout_timer;
    values[168] = state.volatile_defense_curl ? 1 : 0;
    values[169] = state.volatile_multiple_turns ? 1 : 0;
    values[170] = state.locked_move;
    values[171] = HNS_LIVE_BP_VOLATILE_ROLLOUT_TIMER_WIDTH;
    values[172] = state.volatile_recharge_timer;
    values[173] = HNS_LIVE_BP_VOLATILE_RECHARGE_TIMER_WIDTH;
    values[174] = 1;
    values[175] = state.contact_reaction_state_observed ? 1 : 0;
    values[176] = state.chosen_move;
    values[177] = state.protected_method;
    values[178] = state.ate_berry_observed ? 1 : 0;
    values[179] = state.ate_berry ? 1 : 0;
    values[180] = state.autotomize_count_observed ? 1 : 0;
    values[181] = (jint)state.volatile_autotomize_count;
    values[182] = state.friendship_observed ? 1 : 0;
    values[183] = (jint)state.friendship;
    values[184] = state.moves_observed ? 1 : 0;
    for (int m = 0; m < 4; m++) {
        values[185 + m] = (jint)state.moves[m];
        values[189 + m] = (jint)state.pp[m];
    }
    values[193] = state.move_counters_observed ? 1 : 0;
    values[194] = (jint)state.volatile_stockpile_counter;
    values[195] = (jint)state.volatile_fury_cutter_counter;
    values[196] = state.times_got_hit_observed ? 1 : 0;
    values[197] = (jint)state.times_got_hit;
    values[198] = state.stomping_tantrum_timer_observed ? 1 : 0;
    values[199] = (jint)state.stomping_tantrum_timer;
    values[200] = state.retaliate_timer_observed ? 1 : 0;
    values[201] = (jint)state.retaliate_timer;
    values[202] = state.echoed_voice_counter_observed ? 1 : 0;
    values[203] = (jint)state.echoed_voice_counter;
    values[204] = state.sure_hit_target_observed ? 1 : 0;
    values[205] = (jint)state.volatile_battler_with_sure_hit;
    values[206] = state.used_micle_berry_observed ? 1 : 0;
    values[207] = state.used_micle_berry ? 1 : 0;
    jintArray result = (*env)->NewIntArray(env, BATTLER_RUNTIME_STATE_TUPLE_LEN);
    if (!result) return NULL;
    (*env)->SetIntArrayRegion(env, result, 0, BATTLER_RUNTIME_STATE_TUPLE_LEN, values);
    return result;
}

JNIEXPORT jint JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeReadBattlePresence(JNIEnv* env, jobject thiz, jint game_id) {
    (void)env;
    (void)thiz;
    size_t ewram_sz = 0;
    uint8_t* ewram = jni_gba_ewram(&ewram_sz);
    if (!ewram || ewram_sz == 0) return 2;

    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
    if (!cfg) return 2;
    // Authoritative presence: for a layout that declares the lifecycle gate (Heart & Soul 2.0.5
    // gMain.inBattle) this is the ONLY source of truth, so a stale gBattleMons species word can no
    // longer present itself as a running battle. Legacy layouts keep their historical reading.
    return (jint)pokemon_read_battle_presence_gba(
        dualdex_jni_gba_read, NULL, ewram, ewram_sz, cfg);
}

JNIEXPORT jobject JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeReadPlayerLocation(JNIEnv* env, jobject thiz, jint game_id) {
    (void)thiz;
    init_class_cache(env);
    if (!g_player_location_cls || !g_player_location_ctor) {
        LOGE("nativeReadPlayerLocation: g_player_location_cls is NULL!");
        return NULL;
    }

    size_t ewram_sz = 0;
    uint8_t* ewram = jni_gba_ewram(&ewram_sz);
    if (!ewram || ewram_sz == 0) {
        return NULL;
    }

    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
    if (!cfg) return NULL; // Fail closed: unknown game has no verified SaveBlock1 layout.

    PlayerLocationRaw loc;
    bool ok = pokemon_read_player_location_gba(
        jni_gba_read_cb, NULL, ewram, ewram_sz, cfg, &loc);
    if (!ok || !loc.is_valid) {
        return NULL;
    }

    return (*env)->NewObject(
        env,
        g_player_location_cls,
        g_player_location_ctor,
        (jint)loc.map_group,
        (jint)loc.map_num,
        (jint)loc.warp_id,
        (jint)loc.x,
        (jint)loc.y,
        (jint)loc.local_x,
        (jint)loc.local_y,
        (jint)loc.escape_map_group,
        (jint)loc.escape_map_num,
        (jboolean)loc.is_indoors,
        (jboolean)loc.is_valid
    );
}

JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeSaveState(JNIEnv* env, jobject thiz, jstring state_path) {
    (void)thiz;
    if (!state_path) return JNI_FALSE;
    const char* path_str = (*env)->GetStringUTFChars(env, state_path, NULL);
    bool ok = libretro_host_save_state(path_str);
    (*env)->ReleaseStringUTFChars(env, state_path, path_str);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeLoadState(JNIEnv* env, jobject thiz, jstring state_path) {
    (void)thiz;
    if (!state_path) return JNI_FALSE;
    const char* path_str = (*env)->GetStringUTFChars(env, state_path, NULL);
    bool ok = libretro_host_load_state(path_str);
    (*env)->ReleaseStringUTFChars(env, state_path, path_str);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeSerializeState(JNIEnv* env, jobject thiz) {
    (void)thiz;
    size_t sz = libretro_host_get_save_state_size();
    if (sz == 0 || sz > DUALDEX_MAX_REWIND_STATE_BYTES) return NULL;

    uint8_t* buf = (uint8_t*)malloc(sz);
    if (!buf) return NULL;

    size_t actual_sz = 0;
    bool ok = libretro_host_serialize_state_bytes(buf, sz, &actual_sz);
    if (!ok || actual_sz == 0 || actual_sz > sz) {
        free(buf);
        return NULL;
    }

    jbyteArray result = (*env)->NewByteArray(env, (jsize)actual_sz);
    if (!result || (*env)->ExceptionCheck(env)) {
        if (result) (*env)->DeleteLocalRef(env, result);
        free(buf);
        return NULL;
    }

    (*env)->SetByteArrayRegion(env, result, 0, (jsize)actual_sz, (const jbyte*)buf);
    free(buf);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->DeleteLocalRef(env, result);
        return NULL;
    }
    return result;
}

JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeUnserializeState(JNIEnv* env, jobject thiz, jbyteArray data) {
    (void)thiz;
    if (!data) return JNI_FALSE;

    jsize len = (*env)->GetArrayLength(env, data);
    if (len <= 0 || (size_t)len > DUALDEX_MAX_REWIND_STATE_BYTES) return JNI_FALSE;

    jbyte* bytes = (*env)->GetByteArrayElements(env, data, NULL);
    if (!bytes) return JNI_FALSE;

    bool ok = libretro_host_unserialize_state_bytes((const uint8_t*)bytes, (size_t)len);
    (*env)->ReleaseByteArrayElements(env, data, bytes, JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeLoadSaveRam(JNIEnv* env, jobject thiz, jstring save_path) {
    (void)thiz;
    if (!save_path) return JNI_FALSE;
    const char* path_str = (*env)->GetStringUTFChars(env, save_path, NULL);
    bool ok = libretro_host_load_save_ram(path_str);
    (*env)->ReleaseStringUTFChars(env, save_path, path_str);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeFlushSaveRam(JNIEnv* env, jobject thiz, jstring save_path) {
    (void)thiz;
    if (!save_path) return JNI_FALSE;
    const char* path_str = (*env)->GetStringUTFChars(env, save_path, NULL);
    bool ok = libretro_host_flush_save_ram(path_str);
    (*env)->ReleaseStringUTFChars(env, save_path, path_str);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeUnloadRom(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    jni_reset_active_battler_cache();
    return libretro_host_unload_rom() ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeGetSaveRamSize(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    return (jlong)libretro_host_get_save_ram_size();
}

JNIEXPORT jlong JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeGetRtcSize(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    return (jlong)libretro_host_get_rtc_size();
}

JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeIsGbaConfirmed(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    return libretro_host_get_confirmed_system() == DUALDEX_SYSTEM_GBA ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jlong JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeGetSaveStateSize(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    return (jlong)libretro_host_get_save_state_size();
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeResetCore(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    jni_reset_active_battler_cache();
    libretro_host_reset();
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeCleanup(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    jni_reset_active_battler_cache();
    libretro_host_cleanup();
}

JNIEXPORT jdouble JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeGetTargetFps(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    return (jdouble)libretro_host_get_target_fps();
}

JNIEXPORT jdouble JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeGetAudioSampleRate(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    return (jdouble)libretro_host_get_sample_rate();
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeCheatReset(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    libretro_host_cheat_reset();
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeCheatSet(JNIEnv* env, jobject thiz, jint index, jboolean enabled, jstring j_code) {
    (void)thiz;
    if (!j_code) return;
    const char* code_str = (*env)->GetStringUTFChars(env, j_code, NULL);
    if (code_str) {
        libretro_host_cheat_set((unsigned)index, (bool)enabled, code_str);
        (*env)->ReleaseStringUTFChars(env, j_code, code_str);
    }
}

// -------------------------------------------------------------
// QuickJS Damage Calculator JNI
// -------------------------------------------------------------

JNIEXPORT jboolean JNICALL
Java_com_dualdex_calculator_DamageCalculator_nativeInit(JNIEnv* env, jobject thiz, jstring bundle_js) {
    (void)thiz;
    if (!bundle_js) return JNI_FALSE;

    const char* js_str = (*env)->GetStringUTFChars(env, bundle_js, NULL);
    bool ok = js_calc_init(js_str);
    (*env)->ReleaseStringUTFChars(env, bundle_js, js_str);

    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_dualdex_calculator_DamageCalculator_nativeCalculate(JNIEnv* env, jobject thiz, jstring input_json) {
    (void)thiz;
    if (!input_json) return NULL;

    const char* json_str = (*env)->GetStringUTFChars(env, input_json, NULL);
    char* result_str = js_calc_calculate(json_str);
    (*env)->ReleaseStringUTFChars(env, input_json, json_str);

    if (!result_str) return NULL;

    jstring j_out = (*env)->NewStringUTF(env, result_str);
    free(result_str);
    return j_out;
}

JNIEXPORT void JNICALL
Java_com_dualdex_calculator_DamageCalculator_nativeCleanup(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    js_calc_cleanup();
}

/* The Gen 4-5 bundle runs in its own ruleset context; the calls above address the default one. */
JNIEXPORT jboolean JNICALL
Java_com_dualdex_calculator_DamageCalculator_nativeInitGen45(JNIEnv* env, jobject thiz, jstring bundle_js) {
    (void)thiz;
    if (!bundle_js) return JNI_FALSE;
    const char* js_str = (*env)->GetStringUTFChars(env, bundle_js, NULL);
    if (!js_str) return JNI_FALSE;
    bool ok = js_calc_init_ruleset(JS_CALC_RULESET_GEN45, js_str);
    (*env)->ReleaseStringUTFChars(env, bundle_js, js_str);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_dualdex_calculator_DamageCalculator_nativeCalculateGen45(JNIEnv* env, jobject thiz, jstring input_json) {
    (void)thiz;
    if (!input_json) return NULL;
    const char* json_str = (*env)->GetStringUTFChars(env, input_json, NULL);
    if (!json_str) return NULL;
    char* result_str = js_calc_calculate_ruleset(JS_CALC_RULESET_GEN45, json_str);
    (*env)->ReleaseStringUTFChars(env, input_json, json_str);
    if (!result_str) return NULL;
    jstring j_out = (*env)->NewStringUTF(env, result_str);
    free(result_str);
    return j_out;
}

JNIEXPORT void JNICALL
Java_com_dualdex_calculator_DamageCalculator_nativeCleanupGen45(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    js_calc_cleanup_ruleset(JS_CALC_RULESET_GEN45);
}

/* Smart fast-forward: raw bounds-checked read of emulated GBA memory (IWRAM/EWRAM). */
JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeReadGbaMemory(JNIEnv* env, jobject thiz, jint address, jbyteArray out) {
    (void)thiz;
    if (!out) return JNI_FALSE;
    jsize len = (*env)->GetArrayLength(env, out);
    if (len <= 0 || len > 0x8000) return JNI_FALSE;
    jbyte* buf = (*env)->GetByteArrayElements(env, out, NULL);
    if (!buf) return JNI_FALSE;
    bool ok = jni_gba_read((uint32_t)address, buf, (size_t)len);
    (*env)->ReleaseByteArrayElements(env, out, buf, ok ? 0 : JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

/* Bounds-checked read of confirmed NDS main RAM; false for every other system. */
JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeReadNdsMainRam(JNIEnv* env, jobject thiz, jint address, jbyteArray out) {
    (void)thiz;
    if (!out) return JNI_FALSE;
    jsize len = (*env)->GetArrayLength(env, out);
    if (len <= 0 || (uint32_t)len > DUALDEX_NDS_MAIN_RAM_BYTES) return JNI_FALSE;
    jbyte* buf = (*env)->GetByteArrayElements(env, out, NULL);
    if (!buf) return JNI_FALSE;
    bool ok = libretro_host_read_nds_main_ram((uint32_t)address, (uint8_t*)buf, (size_t)len);
    (*env)->ReleaseByteArrayElements(env, out, buf, ok ? 0 : JNI_ABORT);
    return ok ? JNI_TRUE : JNI_FALSE;
}

/* Smart fast-forward: the verified profile's `gMain` address, or 0 when the profile has none. */
JNIEXPORT jint JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeGetMainStructAddress(JNIEnv* env, jobject thiz, jint game_id) {
    (void)env;
    (void)thiz;
    const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
    return cfg ? (jint)cfg->main_struct_gba_address : 0;
}

// RetroAchievements calls are serialized by LibretroCoreCoordinator.
static jbyteArray ra_bytes(JNIEnv* env, const char* text) {
    if (!text || (*env)->ExceptionCheck(env)) return NULL;
    jsize length = (jsize)strlen(text);
    jbyteArray bytes = (*env)->NewByteArray(env, length);
    if (!bytes || (*env)->ExceptionCheck(env)) {
        if (bytes) (*env)->DeleteLocalRef(env, bytes);
        return NULL;
    }
    if (length > 0) {
        (*env)->SetByteArrayRegion(env, bytes, 0, length, (const jbyte*)text);
        if ((*env)->ExceptionCheck(env)) {
            (*env)->DeleteLocalRef(env, bytes);
            return NULL;
        }
    }
    return bytes;
}

/* RA API text is UTF-8. JNI NewStringUTF expects modified UTF-8. */
static jstring ra_text(JNIEnv* env, const char* text) {
    if (!text || (*env)->ExceptionCheck(env)) return NULL;
    jbyteArray bytes = ra_bytes(env, text);
    if (!bytes) return NULL;
    jclass cls = (*env)->FindClass(env, "java/lang/String");
    if (!cls || (*env)->ExceptionCheck(env)) {
        if (cls) (*env)->DeleteLocalRef(env, cls);
        (*env)->DeleteLocalRef(env, bytes);
        return NULL;
    }
    jmethodID ctor = (*env)->GetMethodID(env, cls, "<init>", "([BLjava/lang/String;)V");
    if (!ctor || (*env)->ExceptionCheck(env)) {
        (*env)->DeleteLocalRef(env, cls);
        (*env)->DeleteLocalRef(env, bytes);
        return NULL;
    }
    jstring charset = (*env)->NewStringUTF(env, "UTF-8");
    if (!charset || (*env)->ExceptionCheck(env)) {
        if (charset) (*env)->DeleteLocalRef(env, charset);
        (*env)->DeleteLocalRef(env, cls);
        (*env)->DeleteLocalRef(env, bytes);
        return NULL;
    }
    jstring value = (*env)->NewObject(env, cls, ctor, bytes, charset);
    (*env)->DeleteLocalRef(env, charset);
    (*env)->DeleteLocalRef(env, cls);
    (*env)->DeleteLocalRef(env, bytes);
    if (!value || (*env)->ExceptionCheck(env)) {
        if (value) (*env)->DeleteLocalRef(env, value);
        return NULL;
    }
    return value;
}

static bool ra_set_text(JNIEnv* env, jobjectArray array, jsize index, const char* value) {
    if ((*env)->ExceptionCheck(env)) return false;
    if (!value) return true;
    jstring text = ra_text(env, value);
    if (!text || (*env)->ExceptionCheck(env)) {
        if (text) (*env)->DeleteLocalRef(env, text);
        return false;
    }
    (*env)->SetObjectArrayElement(env, array, index, text);
    (*env)->DeleteLocalRef(env, text);
    return !(*env)->ExceptionCheck(env);
}

static bool ra_set_bytes(JNIEnv* env, jobjectArray array, jsize index, const char* value) {
    if ((*env)->ExceptionCheck(env)) return false;
    if (!value) return true;
    jbyteArray bytes = ra_bytes(env, value);
    if (!bytes || (*env)->ExceptionCheck(env)) {
        if (bytes) (*env)->DeleteLocalRef(env, bytes);
        return false;
    }
    (*env)->SetObjectArrayElement(env, array, index, bytes);
    (*env)->DeleteLocalRef(env, bytes);
    return !(*env)->ExceptionCheck(env);
}

static void ra_wipe_free(char* value, size_t length) {
    if (value) {
        volatile char* secret = value;
        for (size_t i = 0; i < length; ++i) secret[i] = 0;
        free(value);
    }
}

static char* ra_copy_bytes(JNIEnv* env, jbyteArray bytes, size_t* length) {
    *length = 0;
    if (!bytes || (*env)->ExceptionCheck(env)) return NULL;
    jsize array_len = (*env)->GetArrayLength(env, bytes);
    if (array_len < 0 || (*env)->ExceptionCheck(env)) return NULL;
    *length = (size_t)array_len;
    char* copy = malloc(*length + 1);
    if (!copy) {
        *length = 0;
        return NULL;
    }
    if (array_len > 0) {
        (*env)->GetByteArrayRegion(env, bytes, 0, array_len, (jbyte*)copy);
        if ((*env)->ExceptionCheck(env)) {
            ra_wipe_free(copy, *length);
            *length = 0;
            return NULL;
        }
    }
    copy[*length] = '\0';
    return copy;
}

static jobjectArray ra_new_object_array(JNIEnv* env, jsize size, const char* class_name) {
    if ((*env)->ExceptionCheck(env)) return NULL;
    jclass cls = (*env)->FindClass(env, class_name);
    if (!cls || (*env)->ExceptionCheck(env)) {
        if (cls) (*env)->DeleteLocalRef(env, cls);
        return NULL;
    }
    jobjectArray array = (*env)->NewObjectArray(env, size, cls, NULL);
    (*env)->DeleteLocalRef(env, cls);
    if (!array || (*env)->ExceptionCheck(env)) {
        if (array) (*env)->DeleteLocalRef(env, array);
        return NULL;
    }
    return array;
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeSetRaHardcoreProtected(JNIEnv* env, jobject thiz,
                                                                    jboolean protected_session) {
    (void)env;
    (void)thiz;
    libretro_host_set_ra_hardcore_protected((bool)protected_session);
}

JNIEXPORT jboolean JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeRaLogin(JNIEnv* env, jobject thiz, jbyteArray username,
                                                    jbyteArray secret, jboolean use_token) {
    (void)thiz;
    size_t name_length = 0, secret_length = 0;
    char* name = ra_copy_bytes(env, username, &name_length);
    char* credential = (!(*env)->ExceptionCheck(env)) ? ra_copy_bytes(env, secret, &secret_length) : NULL;
    RaBridge* bridge = NULL;
    if (name && credential && !(*env)->ExceptionCheck(env) &&
        !memchr(name, 0, name_length) && !memchr(credential, 0, secret_length)) {
        bridge = libretro_host_ra_client(true);
        ra_bridge_begin_login(bridge, name, credential, use_token);
    }
    free(name);
    ra_wipe_free(credential, secret_length);
    return bridge != NULL ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeRaLogout(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    libretro_host_ra_logout();
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeRaHardcore(JNIEnv* env, jobject thiz, jboolean enabled) {
    (void)env;
    (void)thiz;
    libretro_host_ra_set_hardcore(enabled);
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeRaLoadGame(JNIEnv* env, jobject thiz, jstring md5,
                                                       jint console_id) {
    (void)thiz;
    if (!md5 || (*env)->ExceptionCheck(env)) return;
    const char* hash = (*env)->GetStringUTFChars(env, md5, NULL);
    if (!hash || (*env)->ExceptionCheck(env)) {
        if (hash) (*env)->ReleaseStringUTFChars(env, md5, hash);
        return;
    }
    libretro_host_ra_load_game(hash, (uint32_t)console_id);
    (*env)->ReleaseStringUTFChars(env, md5, hash);
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeRaIdle(JNIEnv* env, jobject thiz) {
    (void)env;
    (void)thiz;
    ra_bridge_idle(libretro_host_ra_client(false));
}

JNIEXPORT jintArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeRaStatus(JNIEnv* env, jobject thiz) {
    (void)thiz;
    RaBridge* bridge = libretro_host_ra_client(false);
    const jint values[] = {
        ra_bridge_login_status(bridge), ra_bridge_game_status(bridge),
        ra_bridge_is_hardcore(bridge), ra_bridge_is_offline(bridge), ra_bridge_take_server_error(bridge)
    };
    jintArray status = (*env)->NewIntArray(env, 5);
    if (!status || (*env)->ExceptionCheck(env)) {
        if (status) (*env)->DeleteLocalRef(env, status);
        return NULL;
    }
    (*env)->SetIntArrayRegion(env, status, 0, 5, values);
    if ((*env)->ExceptionCheck(env)) {
        (*env)->DeleteLocalRef(env, status);
        return NULL;
    }
    return status;
}

JNIEXPORT jobjectArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeRaUser(JNIEnv* env, jobject thiz) {
    (void)thiz;
    const rc_client_user_t* user = ra_bridge_user(libretro_host_ra_client(false));
    if (!user) return NULL;
    jobjectArray result = ra_new_object_array(env, 2, "[B");
    if (!result) return NULL;
    if (!ra_set_bytes(env, result, 0, user->username) ||
        !ra_set_bytes(env, result, 1, user->token)) {
        (*env)->DeleteLocalRef(env, result);
        return NULL;
    }
    return result;
}

JNIEXPORT jobjectArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeRaNextRequest(JNIEnv* env, jobject thiz) {
    (void)thiz;
    RaBridge* bridge = libretro_host_ra_client(false);
    RaServerRequest request;
    if (!ra_bridge_next_request(bridge, &request)) return NULL;
    char id[24];
    snprintf(id, sizeof(id), "%llu", (unsigned long long)request.id);
    jobjectArray result = ra_new_object_array(env, 4, "[B");
    if (!result) return NULL;
    if (!ra_set_bytes(env, result, 0, id) ||
        !ra_set_bytes(env, result, 1, request.url) ||
        !ra_set_bytes(env, result, 2, request.post_data) ||
        !ra_set_bytes(env, result, 3, request.content_type)) {
        (*env)->DeleteLocalRef(env, result);
        return NULL;
    }
    ra_bridge_mark_dispatched(bridge, request.id);
    return result;
}

JNIEXPORT void JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeRaComplete(JNIEnv* env, jobject thiz, jlong id,
                                                       jint status, jbyteArray body) {
    (void)thiz;
    size_t length = 0;
    char* response = ra_copy_bytes(env, body, &length);
    if (response) {
        ra_bridge_complete_request(libretro_host_ra_client(false), (uint64_t)id, status, response, length);
        ra_wipe_free(response, length);
    } else if (!(*env)->ExceptionCheck(env)) {
        const char failure[] = "RetroAchievements response unavailable";
        ra_bridge_complete_request(libretro_host_ra_client(false), (uint64_t)id,
            RC_API_SERVER_RESPONSE_RETRYABLE_CLIENT_ERROR, failure, sizeof(failure) - 1);
    }
}

JNIEXPORT jobjectArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeRaGame(JNIEnv* env, jobject thiz) {
    (void)thiz;
    RaBridge* bridge = libretro_host_ra_client(false);
    if (!ra_bridge_is_active(bridge)) return NULL;
    char presence[512];
    ra_bridge_rich_presence(bridge, presence, sizeof(presence));
    rc_client_leaderboard_list_t* list = ra_bridge_leaderboards(bridge);
    if (!list) return NULL;
    jsize size = 2;
    for (uint32_t i = 0; i < list->num_buckets; ++i) {
        const rc_client_leaderboard_bucket_t* bucket = &list->buckets[i];
        if (bucket->bucket_type == RC_CLIENT_LEADERBOARD_BUCKET_ACTIVE)
            size += (jsize)(2 * bucket->num_leaderboards);
    }
    jobjectArray result = ra_new_object_array(env, size, "java/lang/String");
    bool ok = result != NULL;
    if (ok) {
        ok = ra_set_text(env, result, 0, ra_bridge_game_title(bridge)) &&
             ra_set_text(env, result, 1, presence);
        jsize index = 2;
        for (uint32_t i = 0; ok && i < list->num_buckets; ++i) {
            const rc_client_leaderboard_bucket_t* bucket = &list->buckets[i];
            if (bucket->bucket_type != RC_CLIENT_LEADERBOARD_BUCKET_ACTIVE) continue;
            for (uint32_t j = 0; ok && j < bucket->num_leaderboards; ++j) {
                const rc_client_leaderboard_t* entry = bucket->leaderboards[j];
                ok = ra_set_text(env, result, index++, entry->title) &&
                     ra_set_text(env, result, index++, entry->tracker_value);
            }
        }
    }
    if (list != NULL) rc_client_destroy_leaderboard_list(list);
    if (!ok || (*env)->ExceptionCheck(env)) {
        if (result) (*env)->DeleteLocalRef(env, result);
        return NULL;
    }
    return result;
}

JNIEXPORT jobjectArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeRaAchievements(JNIEnv* env, jobject thiz) {
    (void)thiz;
    RaBridge* bridge = libretro_host_ra_client(false);
    rc_client_achievement_list_t* list = ra_bridge_achievements(bridge);
    if (!list) return NULL;
    enum { fields = 8 };
    jsize size = 0;
    for (uint32_t i = 0; i < list->num_buckets; ++i) size += (jsize)(fields * list->buckets[i].num_achievements);
    jobjectArray result = ra_new_object_array(env, size, "java/lang/String");
    bool ok = result != NULL;
    if (ok) {
        jsize index = 0;
        const uint8_t unlock = ra_bridge_is_hardcore(bridge)
            ? RC_CLIENT_ACHIEVEMENT_UNLOCKED_HARDCORE : RC_CLIENT_ACHIEVEMENT_UNLOCKED_SOFTCORE;
        for (uint32_t i = 0; ok && i < list->num_buckets; ++i) {
            const rc_client_achievement_bucket_t* bucket = &list->buckets[i];
            for (uint32_t j = 0; ok && j < bucket->num_achievements; ++j) {
                const rc_client_achievement_t* achievement = bucket->achievements[j];
                char id[12], points[12], percent[12], category[4];
                snprintf(id, sizeof(id), "%u", achievement->id);
                snprintf(points, sizeof(points), "%u", achievement->points);
                snprintf(percent, sizeof(percent), "%.2f", (double)achievement->measured_percent);
                snprintf(category, sizeof(category), "%u", achievement->category);
                ok = ra_set_text(env, result, index++, id) &&
                     ra_set_text(env, result, index++, achievement->title) &&
                     ra_set_text(env, result, index++, achievement->description) &&
                     ra_set_text(env, result, index++, points) &&
                     ra_set_text(env, result, index++, (achievement->unlocked & unlock) ? "1" : "0") &&
                     ra_set_text(env, result, index++, achievement->type == RC_CLIENT_ACHIEVEMENT_TYPE_MISSABLE ? "1" : "0") &&
                     ra_set_text(env, result, index++, achievement->measured_progress[0] ? percent : NULL) &&
                     ra_set_text(env, result, index++, category);
            }
        }
    }
    if (list != NULL) rc_client_destroy_achievement_list(list);
    if (!ok || (*env)->ExceptionCheck(env)) {
        if (result) (*env)->DeleteLocalRef(env, result);
        return NULL;
    }
    return result;
}

JNIEXPORT jobjectArray JNICALL
Java_com_dualdex_emulator_LibretroHost_nativeRaNextUnlock(JNIEnv* env, jobject thiz) {
    (void)thiz;
    RaUnlockEvent event;
    if (!ra_bridge_pop_unlock(libretro_host_ra_client(false), &event)) return NULL;
    char id[12], points[12];
    snprintf(id, sizeof(id), "%u", event.id);
    snprintf(points, sizeof(points), "%u", event.points);
    jobjectArray result = ra_new_object_array(env, 3, "java/lang/String");
    if (!result) return NULL;
    if (!ra_set_text(env, result, 0, id) ||
        !ra_set_text(env, result, 1, points) ||
        !ra_set_text(env, result, 2, event.title)) {
        (*env)->DeleteLocalRef(env, result);
        return NULL;
    }
    return result;
}

/* ---- Live Singles battler snapshot JNI bridge (CFRU, Expansion Trio, R.O.W.E.) ---- */
#define LIVE_BATTLER_SNAPSHOT_TUPLE_LEN 42

JNIEXPORT jintArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadLiveBattlerState(
    JNIEnv* env,
    jobject thiz,
    jint game_id,
    jint role
) {
    (void)thiz;
    size_t ewram_sz = 0;
    uint8_t* ewram = jni_gba_ewram(&ewram_sz);

    LiveBattlerSnapshot snap;
    memset(&snap, 0, sizeof(snap));
    snap.status = LIVE_BATTLER_UNAVAILABLE;
    snap.battler_index = -1;
    snap.party_slot = -1;

    bool ok = false;
    if (ewram && ewram_sz > 0 &&
        (role == (jint)LIVE_BATTLER_ROLE_PLAYER || role == (jint)LIVE_BATTLER_ROLE_OPPONENT)) {
        const GameMemoryConfig* cfg = pokemon_get_game_config((GbaGameId)game_id);
        if (cfg) {
            ok = pokemon_read_live_battler_state_gba(
                dualdex_jni_gba_read, NULL, ewram, ewram_sz, cfg,
                (LiveBattlerRole)role, &snap);
        }
    }
    if (!ok) {
        if (snap.status != LIVE_BATTLER_AMBIGUOUS) {
            snap.status = LIVE_BATTLER_UNAVAILABLE;
            snap.battlers_count = 0;
            snap.absent_battler_flags = 0;
        }
        snap.battler_index = -1;
        snap.party_slot = -1;
    }

    jint values[LIVE_BATTLER_SNAPSHOT_TUPLE_LEN];
    memset(values, 0, sizeof(values));
    values[0]  = (jint)snap.status;
    values[1]  = (jint)snap.battler_index;
    values[2]  = (jint)snap.party_slot;
    values[3]  = (jint)snap.battlers_count;
    values[4]  = (jint)snap.absent_battler_flags;
    values[5]  = (jint)snap.type_encoding;
    values[6]  = (jint)snap.species;
    values[7]  = (jint)snap.attack;
    values[8]  = (jint)snap.defense;
    values[9]  = (jint)snap.speed;
    values[10] = (jint)snap.sp_attack;
    values[11] = (jint)snap.sp_defense;
    values[12] = (jint)snap.hp;
    values[13] = (jint)snap.max_hp;
    values[14] = (jint)snap.level;
    values[15] = (jint)snap.item;
    values[16] = (jint)snap.ability;
    values[17] = (jint)snap.types[0];
    values[18] = (jint)snap.types[1];
    values[19] = (jint)snap.types[2];
    values[20] = (jint)snap.status1;
    for (int i = 0; i < 8; i++) {
        values[21 + i] = (jint)snap.stat_stages[i];
    }
    values[29] = (jint)snap.personality;
    values[30] = (jint)snap.ot_id;
    for (int i = 0; i < 4; i++) {
        values[31 + i] = (jint)snap.moves[i];
    }
    values[35] = snap.field_state_observed ? 1 : 0;
    values[36] = (jint)snap.battle_weather;
    values[37] = (jint)snap.field_statuses;
    values[38] = (jint)snap.side_status;
    values[39] = (jint)snap.statuses3;
    values[40] = (jint)snap.statuses4;
    values[41] = (jint)snap.extra_battle_flags;

    jintArray result = (*env)->NewIntArray(env, LIVE_BATTLER_SNAPSHOT_TUPLE_LEN);
    if (!result) return NULL;
    (*env)->SetIntArrayRegion(env, result, 0, LIVE_BATTLER_SNAPSHOT_TUPLE_LEN, values);
    return result;
}

/* ---- Game Boy Gen 1 / Gen 2 party and battle readers ----
 *
 * Little-endian byte wire, decoded by GbWireReader in PokemonBridge.kt. Any layout change must be
 * made on both sides; the decoder rejects a wire that is not consumed exactly.
 */
enum { GB_WIRE_PARTY = 1, GB_WIRE_BATTLE = 2, GB_WIRE_CAPACITY = 1024 };

typedef struct {
    uint8_t bytes[GB_WIRE_CAPACITY];
    size_t size;
    bool overflow;
} GbWire;

static void gb_wire_bytes(GbWire* w, const void* src, size_t n) {
    if (w->overflow || n > sizeof(w->bytes) - w->size) {
        w->overflow = true;
        return;
    }
    memcpy(w->bytes + w->size, src, n);
    w->size += n;
}

static void gb_wire_u8(GbWire* w, uint8_t v) { gb_wire_bytes(w, &v, 1); }

static void gb_wire_u16(GbWire* w, uint16_t v) {
    uint8_t le[2];
    write16_le_buf(le, v);
    gb_wire_bytes(w, le, sizeof(le));
}

static void gb_wire_u32(GbWire* w, uint32_t v) {
    uint8_t le[4];
    write32_le_buf(le, v);
    gb_wire_bytes(w, le, sizeof(le));
}

static jbyteArray gb_wire_to_java(JNIEnv* env, const GbWire* w) {
    if (w->overflow) return NULL;
    jbyteArray result = (*env)->NewByteArray(env, (jsize)w->size);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)w->size, (const jbyte*)w->bytes);
    return result;
}

/** Physical WRAM reader for the GB/GBC readers; false for every non-GB/GBC session. */
static bool jni_gb_memory_read_cb(void* user, uint32_t address, void* out, size_t length) {
    (void)user;
    return libretro_host_read_gb_wram(address, out, length);
}

static void gb_wire_moves(GbWire* w, const uint8_t* moves, const uint8_t* pp, const uint8_t* pp_ups) {
    gb_wire_bytes(w, moves, 4);
    gb_wire_bytes(w, pp, 4);
    gb_wire_bytes(w, pp_ups, 4);
}

static void gb_wire_dvs(GbWire* w, uint8_t atk, uint8_t def, uint8_t spd, uint8_t spc, uint8_t hp) {
    const uint8_t dvs[5] = {atk, def, spd, spc, hp};
    gb_wire_bytes(w, dvs, sizeof(dvs));
}

static void gb_wire_stat_exp(GbWire* w, const uint16_t* stat_exp) {
    for (int i = 0; i < 5; i++) gb_wire_u16(w, stat_exp[i]);
}

static void gb_wire_gen1_party_mon(GbWire* w, const GbGen1Pokemon* p) {
    gb_wire_u8(w, p->internal_species);
    gb_wire_u16(w, p->national_species);
    gb_wire_u8(w, p->level);
    gb_wire_u8(w, p->status);
    gb_wire_u8(w, p->type1);
    gb_wire_u8(w, p->type2);
    gb_wire_u8(w, p->catch_rate_or_held_item);
    gb_wire_moves(w, p->moves, p->pp, p->pp_ups);
    gb_wire_dvs(w, p->dvs.attack, p->dvs.defense, p->dvs.speed, p->dvs.special, p->dvs.hp);
    gb_wire_u16(w, p->current_hp);
    gb_wire_u16(w, p->max_hp);
    gb_wire_u16(w, p->attack);
    gb_wire_u16(w, p->defense);
    gb_wire_u16(w, p->speed);
    gb_wire_u16(w, p->special);
    gb_wire_u16(w, p->ot_id);
    gb_wire_u32(w, p->experience);
    gb_wire_stat_exp(w, p->stat_exp);
    gb_wire_bytes(w, p->nickname, sizeof(p->nickname));
    gb_wire_bytes(w, p->ot_name, sizeof(p->ot_name));
}

static void gb_wire_gen1_battle_mon(GbWire* w, const GbGen1BattleMon* p) {
    gb_wire_u8(w, p->internal_species);
    gb_wire_u16(w, p->national_species);
    gb_wire_u8(w, p->level);
    gb_wire_u8(w, p->status);
    gb_wire_u8(w, p->type1);
    gb_wire_u8(w, p->type2);
    gb_wire_u8(w, p->catch_rate);
    gb_wire_moves(w, p->moves, p->pp, p->pp_ups);
    gb_wire_dvs(w, p->dvs.attack, p->dvs.defense, p->dvs.speed, p->dvs.special, p->dvs.hp);
    gb_wire_u16(w, p->current_hp);
    gb_wire_u16(w, p->max_hp);
    gb_wire_u16(w, p->attack);
    gb_wire_u16(w, p->defense);
    gb_wire_u16(w, p->speed);
    gb_wire_u16(w, p->special);
}

static void gb_wire_gen1_stages(GbWire* w, const GbGen1StatStages* s) {
    const int8_t v[6] = {s->attack, s->defense, s->speed, s->special, s->accuracy, s->evasion};
    gb_wire_bytes(w, v, sizeof(v));
}

static void gb_wire_gen2_party_mon(GbWire* w, const GbcGen2Pokemon* p) {
    gb_wire_u8(w, p->species);
    gb_wire_u8(w, p->is_egg ? 1 : 0);
    gb_wire_u8(w, p->is_shiny ? 1 : 0);
    gb_wire_u8(w, p->held_item);
    gb_wire_u8(w, p->level);
    gb_wire_u8(w, p->status);
    gb_wire_u8(w, p->happiness);
    gb_wire_u8(w, p->pokerus);
    gb_wire_u16(w, p->caught_data);
    gb_wire_moves(w, p->moves, p->pp, p->pp_ups);
    gb_wire_dvs(w, p->dvs.attack, p->dvs.defense, p->dvs.speed, p->dvs.special, p->dvs.hp);
    gb_wire_u16(w, p->current_hp);
    gb_wire_u16(w, p->max_hp);
    gb_wire_u16(w, p->attack);
    gb_wire_u16(w, p->defense);
    gb_wire_u16(w, p->speed);
    gb_wire_u16(w, p->sp_attack);
    gb_wire_u16(w, p->sp_defense);
    gb_wire_u16(w, p->ot_id);
    gb_wire_u32(w, p->experience);
    gb_wire_stat_exp(w, p->stat_exp);
    gb_wire_bytes(w, p->nickname, sizeof(p->nickname));
    gb_wire_bytes(w, p->ot_name, sizeof(p->ot_name));
}

static void gb_wire_gen2_battle_mon(GbWire* w, const GbcGen2BattleMon* p) {
    gb_wire_u8(w, p->species);
    gb_wire_u8(w, p->is_shiny ? 1 : 0);
    gb_wire_u8(w, p->held_item);
    gb_wire_u8(w, p->level);
    gb_wire_u8(w, p->status);
    gb_wire_u8(w, p->happiness);
    gb_wire_u8(w, p->type1);
    gb_wire_u8(w, p->type2);
    gb_wire_moves(w, p->moves, p->pp, p->pp_ups);
    gb_wire_dvs(w, p->dvs.attack, p->dvs.defense, p->dvs.speed, p->dvs.special, p->dvs.hp);
    gb_wire_u16(w, p->current_hp);
    gb_wire_u16(w, p->max_hp);
    gb_wire_u16(w, p->attack);
    gb_wire_u16(w, p->defense);
    gb_wire_u16(w, p->speed);
    gb_wire_u16(w, p->sp_attack);
    gb_wire_u16(w, p->sp_defense);
}

static void gb_wire_gen2_stages(GbWire* w, const GbcGen2StatStages* s) {
    const int8_t v[7] = {s->attack, s->defense, s->speed, s->sp_attack, s->sp_defense, s->accuracy, s->evasion};
    gb_wire_bytes(w, v, sizeof(v));
}

JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadGen1Party(JNIEnv* env, jobject thiz, jint variant) {
    (void)thiz;
    GbGen1PartySnapshot snap;
    if (!gb_gen1_read_party(jni_gb_memory_read_cb, NULL, (GbGen1Variant)variant, &snap)) return NULL;

    GbWire w = {.size = 0};
    gb_wire_u8(&w, 1);
    gb_wire_u8(&w, GB_WIRE_PARTY);
    gb_wire_u8(&w, snap.badges_mask);
    gb_wire_u8(&w, snap.count);
    for (uint8_t i = 0; i < snap.count; i++) gb_wire_gen1_party_mon(&w, &snap.members[i]);
    return gb_wire_to_java(env, &w);
}

JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadGen1Battle(JNIEnv* env, jobject thiz, jint variant) {
    (void)thiz;
    GbGen1BattleSnapshot snap;
    if (!gb_gen1_read_battle(jni_gb_memory_read_cb, NULL, (GbGen1Variant)variant, &snap)) return NULL;

    GbWire w = {.size = 0};
    gb_wire_u8(&w, 1);
    gb_wire_u8(&w, GB_WIRE_BATTLE);
    gb_wire_u8(&w, snap.in_battle ? 1 : 0);
    gb_wire_u8(&w, snap.is_in_battle_raw);
    if (snap.in_battle) {
        gb_wire_u8(&w, snap.party_count);
        gb_wire_u8(&w, snap.active_party_slot);
        gb_wire_u8(&w, snap.badges_mask);
        gb_wire_gen1_battle_mon(&w, &snap.player);
        gb_wire_gen1_stages(&w, &snap.player_stages);
        gb_wire_gen1_battle_mon(&w, &snap.enemy);
        gb_wire_gen1_stages(&w, &snap.enemy_stages);
    }
    return gb_wire_to_java(env, &w);
}

JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadGen2Party(JNIEnv* env, jobject thiz, jint variant) {
    (void)thiz;
    GbcGen2PartySnapshot snap;
    if (!gbc_gen2_read_party(jni_gb_memory_read_cb, NULL, (GbcGen2Variant)variant, &snap)) return NULL;

    GbWire w = {.size = 0};
    gb_wire_u8(&w, 2);
    gb_wire_u8(&w, GB_WIRE_PARTY);
    gb_wire_u8(&w, snap.count);
    for (uint8_t i = 0; i < snap.count; i++) gb_wire_gen2_party_mon(&w, &snap.members[i]);
    return gb_wire_to_java(env, &w);
}

JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadGen2Battle(JNIEnv* env, jobject thiz, jint variant) {
    (void)thiz;
    GbcGen2BattleSnapshot snap;
    if (!gbc_gen2_read_battle(jni_gb_memory_read_cb, NULL, (GbcGen2Variant)variant, &snap)) return NULL;

    GbWire w = {.size = 0};
    gb_wire_u8(&w, 2);
    gb_wire_u8(&w, GB_WIRE_BATTLE);
    gb_wire_u8(&w, snap.in_battle ? 1 : 0);
    gb_wire_u8(&w, snap.battle_mode);
    if (snap.in_battle) {
        gb_wire_u8(&w, snap.party_count);
        gb_wire_u8(&w, snap.active_party_slot);
        gb_wire_gen2_battle_mon(&w, &snap.player);
        gb_wire_gen2_stages(&w, &snap.player_stages);
        gb_wire_gen2_battle_mon(&w, &snap.enemy);
        gb_wire_gen2_stages(&w, &snap.enemy_stages);
    }
    return gb_wire_to_java(env, &w);
}

/* ---- Nintendo DS Gen 4 / Gen 5 readers ----
 *
 * Every call returns NULL unless the loaded core is running an NDS game and exposes all 4 MiB of
 * main RAM, `variant` is a known value, and the reader validated what it found. The bytes are
 * built by nds_wire.c and decoded by NdsWireReader in NdsLiveState.kt.
 */
static bool jni_nds_memory_read_cb(void* user, uint32_t address, void* out, size_t length) {
    (void)user;
    return libretro_host_read_nds_main_ram(address, (uint8_t*)out, length);
}

static const NdsGen4Layout* nds_gen4_layout_for(jint variant) {
    if (variant < NDS_GEN4_DIAMOND_US || variant > NDS_GEN4_SACRED_GOLD_STORM_SILVER) return NULL;
    if (libretro_host_get_confirmed_system() != DUALDEX_SYSTEM_NDS) return NULL;
    return nds_gen4_layout((NdsGen4Variant)variant);
}

static const NdsGen5Layout* nds_gen5_layout_for(jint variant) {
    if (variant < NDS_GEN5_BLACK_US || variant > NDS_GEN5_VOLT_WHITE2_REDUX) return NULL;
    if (libretro_host_get_confirmed_system() != DUALDEX_SYSTEM_NDS) return NULL;
    return nds_gen5_layout((NdsGen5Variant)variant);
}

static jbyteArray nds_wire_to_java(JNIEnv* env, const NdsWire* w) {
    jbyteArray result = (*env)->NewByteArray(env, (jsize)w->size);
    if (result) (*env)->SetByteArrayRegion(env, result, 0, (jsize)w->size, (const jbyte*)w->bytes);
    return result;
}

JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadNdsGen4Party(JNIEnv* env, jobject thiz, jint variant) {
    (void)thiz;
    const NdsGen4Layout* layout = nds_gen4_layout_for(variant);
    NdsPartySnapshot snap;
    if (!layout || !nds_gen4_read_party(jni_nds_memory_read_cb, NULL, layout, &snap)) return NULL;
    NdsWire w;
    return nds_wire_party(&w, 4, &snap) ? nds_wire_to_java(env, &w) : NULL;
}

JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadNdsGen4Box(JNIEnv* env, jobject thiz, jint variant, jint box_index) {
    (void)thiz;
    const NdsGen4Layout* layout = nds_gen4_layout_for(variant);
    NdsBoxSnapshot snap;
    if (box_index < 0 || box_index >= NDS_GEN4_BOX_COUNT) return NULL;
    if (!layout || !nds_gen4_read_box(jni_nds_memory_read_cb, NULL, layout, (uint8_t)box_index, &snap)) return NULL;
    NdsWire w;
    return nds_wire_box(&w, 4, &snap) ? nds_wire_to_java(env, &w) : NULL;
}

JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadNdsGen4Progress(JNIEnv* env, jobject thiz, jint variant) {
    (void)thiz;
    const NdsGen4Layout* layout = nds_gen4_layout_for(variant);
    NdsGen4Progress snap;
    if (!layout || !nds_gen4_read_progress(jni_nds_memory_read_cb, NULL, layout, &snap)) return NULL;
    NdsWire w;
    return nds_wire_gen4_progress(&w, &snap) ? nds_wire_to_java(env, &w) : NULL;
}

JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadNdsGen4Battle(JNIEnv* env, jobject thiz, jint variant) {
    (void)thiz;
    const NdsGen4Layout* layout = nds_gen4_layout_for(variant);
    NdsBattleSnapshot snap;
    if (!layout || !nds_gen4_read_battle(jni_nds_memory_read_cb, NULL, layout, &snap)) return NULL;
    NdsWire w;
    return nds_wire_battle(&w, 4, &snap) ? nds_wire_to_java(env, &w) : NULL;
}

JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadNdsGen5Party(JNIEnv* env, jobject thiz, jint variant) {
    (void)thiz;
    const NdsGen5Layout* layout = nds_gen5_layout_for(variant);
    NdsPartySnapshot snap;
    if (!layout || !nds_gen5_read_party(jni_nds_memory_read_cb, NULL, layout, &snap)) return NULL;
    NdsWire w;
    return nds_wire_party(&w, 5, &snap) ? nds_wire_to_java(env, &w) : NULL;
}

JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadNdsGen5Box(JNIEnv* env, jobject thiz, jint variant, jint box_index) {
    (void)thiz;
    const NdsGen5Layout* layout = nds_gen5_layout_for(variant);
    NdsBoxSnapshot snap;
    if (box_index < 0 || box_index >= NDS_GEN5_BOX_COUNT) return NULL;
    if (!layout || !nds_gen5_read_box(jni_nds_memory_read_cb, NULL, layout, (uint8_t)box_index, &snap)) return NULL;
    NdsWire w;
    return nds_wire_box(&w, 5, &snap) ? nds_wire_to_java(env, &w) : NULL;
}

JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadNdsGen5Progress(JNIEnv* env, jobject thiz, jint variant) {
    (void)thiz;
    const NdsGen5Layout* layout = nds_gen5_layout_for(variant);
    NdsGen5Progress snap;
    if (!layout || !nds_gen5_read_progress(jni_nds_memory_read_cb, NULL, layout, &snap)) return NULL;
    NdsWire w;
    return nds_wire_gen5_progress(&w, &snap) ? nds_wire_to_java(env, &w) : NULL;
}

/* No stock layout describes the Gen 5 battle state (battle.available is false), so this is always NULL. */
JNIEXPORT jbyteArray JNICALL
Java_com_dualdex_pokemon_PokemonBridge_nativeReadNdsGen5Battle(JNIEnv* env, jobject thiz, jint variant) {
    (void)thiz;
    const NdsGen5Layout* layout = nds_gen5_layout_for(variant);
    NdsBattleSnapshot snap;
    if (!layout || !nds_gen5_read_battle(jni_nds_memory_read_cb, NULL, layout, &snap)) return NULL;
    NdsWire w;
    return nds_wire_battle(&w, 5, &snap) ? nds_wire_to_java(env, &w) : NULL;
}
