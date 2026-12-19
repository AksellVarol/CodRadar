/*
 * CodRadar - per-flow statistics table and the text dump read by Kotlin.
 * Written for CodRadar (own code). Copyright (C) 2026 Ali Feyzi.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version. See NOTICE in the repository root.
 */
#ifndef CR_FLOWS_H
#define CR_FLOWS_H

#include <stdint.h>
#include "cr_dns.h"
#include "cr_sig.h"

#define CR_MAX_FLOWS 2048
#define CR_MAX_GAPS 512
#define CR_MAX_NEWDNS 256
/* An inbound silence of at least this long, while the app kept sending, is a "gap" event. */
#define CR_GAP_MIN_MS 300
/* UDP port of the game's region/QoS probes; the first payload of each such flow is reported (P line). */
#define CR_PROBE_PORT 7500
#define CR_PROBE_MAX_PAYLOAD 64
#define CR_MAX_PROBES 64

typedef struct {
  uint64_t id;            /* 0 = slot free */
  uint8_t proto;          /* 6 TCP, 17 UDP, 1 ICMP */
  uint8_t ipver;          /* 4 or 6 (v0.1.2) */
  uint8_t probe_seen;     /* first probe payload already reported */
  uint8_t sig;            /* CR_SIG_* bits seen (nDPI CoD Mobile signatures, v0.1.3) */
  uint8_t sig_pkts;       /* UDP payload packets inspected so far (nDPI: first CR_SIG_MAX_PKTS) */
  uint32_t src_ip, dst_ip;/* IPv4, network byte order (0 for IPv6 flows) */
  uint8_t src6[16], dst6[16]; /* IPv6 addresses (ipver 6) */
  uint16_t sport, dport;  /* host byte order */
  uint64_t bytes_out, bytes_in;
  uint32_t pkts_out, pkts_in;
  int64_t first_ms, last_ms;
  int64_t first_out_ms, first_in_ms;
  int64_t last_out_ms, last_in_ms;
  int64_t max_gap_ms;
  int64_t closed_ms;      /* 0 while open */
  uint8_t dirty;          /* changed since last dump */
  char host[CR_HOST_MAX];
} cr_flow_t;

typedef struct { uint64_t flow_id; int64_t ts_ms; int64_t gap_ms; } cr_gap_t;
typedef struct { uint32_t ip_be; char name[CR_HOST_MAX]; } cr_newdns_t;
typedef struct {
  uint8_t ipver; uint32_t dst_ip; uint8_t dst6[16]; uint16_t dport;
  uint8_t len; uint8_t data[CR_PROBE_MAX_PAYLOAD]; int64_t ts_ms;
} cr_probe_t;

typedef struct {
  cr_flow_t flows[CR_MAX_FLOWS];
  uint64_t next_id;
  cr_gap_t gaps[CR_MAX_GAPS];
  int num_gaps;
  uint32_t gaps_dropped;
  cr_newdns_t newdns[CR_MAX_NEWDNS];
  int num_newdns;
  cr_dns_cache_t dns;
  cr_probe_t probes[CR_MAX_PROBES];
  int num_probes;
  uint64_t total_pkts, dropped_flows;
} cr_flows_t;

void cr_flows_init(cr_flows_t *t);
/* Returns a new flow or NULL when the table is full of open/unreported flows. */
cr_flow_t *cr_flow_new(cr_flows_t *t, uint8_t proto, uint32_t src_ip, uint16_t sport,
                       uint32_t dst_ip, uint16_t dport, int64_t now_ms);
/* IPv6 flow (addresses are 16 bytes each). */
cr_flow_t *cr_flow_new6(cr_flows_t *t, uint8_t proto, const uint8_t *src6, uint16_t sport,
                        const uint8_t *dst6, uint16_t dport, int64_t now_ms);
/* UDP payload of a flow, either direction (v0.1.3). The first CR_SIG_MAX_PKTS payloads are checked
 * against the CoD Mobile signatures (cr_sig.h). The first outbound payload of a CR_PROBE_PORT flow is
 * queued for the dump only when it matches the nDPI probe signature (12 bytes, "ping" at 8). */
void cr_flow_payload(cr_flows_t *t, cr_flow_t *f, int outbound, const uint8_t *data, int len, int64_t now_ms);
void cr_flow_account(cr_flows_t *t, cr_flow_t *f, int outbound, uint32_t len, int64_t now_ms);
void cr_flow_close(cr_flow_t *f, int64_t now_ms);
void cr_flows_dns_answer(cr_flows_t *t, uint32_t ip_be, const char *name);

/* Writes every open/dirty flow (F lines), gap events (G), new DNS names (D) and a
 * stats line (S) into buf. Closed flows are released after being reported once.
 * Returns the number of bytes written (always NUL terminated). Format, tab separated:
 * F id proto src sport dst dport bytes_out bytes_in pkts_out pkts_in first last
 *   first_out first_in last_in max_gap closed_ms host sig      (sig = CR_SIG_* bits, v0.1.3)
 * G flow_id ts_ms gap_ms
 * D ip name
 * P dst_ip dport payload_hex ts_ms   (first payload of a UDP CR_PROBE_PORT flow, probe signature only)
 * S total_pkts open_flows dropped_flows gaps_dropped */
int cr_flows_dump(cr_flows_t *t, char *buf, int buflen, int64_t now_ms);

#endif
