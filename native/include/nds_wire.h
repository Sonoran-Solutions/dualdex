#ifndef DUALDEX_NDS_WIRE_H
#define DUALDEX_NDS_WIRE_H

#include "nds_gen4_reader.h"
#include "nds_gen5_reader.h"

#ifdef __cplusplus
extern "C" {
#endif

/* Little-endian byte form of the NDS snapshots, handed to Kotlin and decoded by
 * NdsWireReader in NdsLiveState.kt. Each wire starts with a generation byte
 * (4 or 5) and a kind byte. Any layout change must be made on both sides: the
 * decoder rejects a wire that is not consumed exactly, and
 * test_nds_readers.c and NdsLiveReaderAdapterTest.kt assert the same bytes. */

enum {
    NDS_WIRE_PARTY = 1,
    NDS_WIRE_BOX = 2,
    NDS_WIRE_PROGRESS = 3,
    NDS_WIRE_BATTLE = 4,
    NDS_WIRE_CAPACITY = 8192 /* a full box is under 5 KiB */
};

typedef struct {
    uint8_t bytes[NDS_WIRE_CAPACITY];
    size_t size;
    bool overflow; /* set once something did not fit; the wire is then unusable */
} NdsWire;

/* Each replaces the contents of `w` and returns !w->overflow. */
bool nds_wire_party(NdsWire* w, uint8_t generation, const NdsPartySnapshot* party);
bool nds_wire_box(NdsWire* w, uint8_t generation, const NdsBoxSnapshot* box);
bool nds_wire_battle(NdsWire* w, uint8_t generation, const NdsBattleSnapshot* battle);
bool nds_wire_gen4_progress(NdsWire* w, const NdsGen4Progress* progress);
bool nds_wire_gen5_progress(NdsWire* w, const NdsGen5Progress* progress);

#ifdef __cplusplus
}
#endif

#endif /* DUALDEX_NDS_WIRE_H */
