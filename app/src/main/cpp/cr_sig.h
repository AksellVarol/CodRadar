/*
 * CodRadar - Call of Duty: Mobile payload signatures.
 *
 * The two byte patterns and their exact conditions are taken from nDPI's CoD Mobile dissector,
 * src/lib/protocols/cod_mobile.c (NDPI_PROTOCOL_COD_MOBILE):
 *
 *   Copyright (C) 2024 - ntop.org
 *   Copyright (C) 2024 - V.G <v.gavrilov@securitycode.ru>
 *   https://github.com/ntop/nDPI - GNU Lesser General Public License v3 or later
 *
 * Re-implemented for CodRadar (no nDPI code or library is linked). Copyright (C) 2026 Ali Feyzi.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version. See NOTICE in the repository root.
 */
#ifndef CR_SIG_H
#define CR_SIG_H

#include <stdint.h>

/* nDPI: a UDP payload of exactly 12 bytes, source or destination port 7500, "ping" at offset 8. */
#define CR_SIG_PROBE_PORT 7500
#define CR_SIG_PROBE_LEN 12
/* nDPI: a UDP payload longer than 350 bytes, first byte 0xCE, containing "LOC_PREFAB_LOADOUTNAME_1". */
#define CR_SIG_MATCH_MIN_LEN 351
#define CR_SIG_MATCH_FIRST 0xCE
#define CR_SIG_MATCH_TEXT "LOC_PREFAB_LOADOUTNAME_1"
/* nDPI gives up on a flow after its 4th packet (packet_counter >= 4): only the first 4 UDP
 * payload packets of a flow (both directions) are inspected. */
#define CR_SIG_MAX_PKTS 4

/* Per-flow signature bits (reported in the dump's F line, column 20). */
#define CR_SIG_PROBE_OUT 0x01   /* a 7500 "ping" probe sent by the game */
#define CR_SIG_PROBE_IN  0x02   /* a 7500 "ping" reply from the server */
#define CR_SIG_MATCH     0x04   /* 0xCE loadout packet (match traffic) */

/* 1 if (payload, ports) is a CoD Mobile QoS probe or its reply, else 0. */
int cr_sig_is_probe(const uint8_t *p, int len, uint16_t sport, uint16_t dport);
/* 1 if payload is CoD Mobile match traffic (0xCE + loadout name, > 350 bytes), else 0. */
int cr_sig_is_match(const uint8_t *p, int len);
/* Signature bits for one packet (outbound = sent by the game). */
uint8_t cr_sig_packet(const uint8_t *p, int len, uint16_t sport, uint16_t dport, int outbound);

#endif
