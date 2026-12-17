/*
 * CodRadar - per-flow statistics table and the text dump read by Kotlin.
 * Written for CodRadar (own code). Copyright (C) 2026 Ali Feyzi.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version. See NOTICE in the repository root.
 */
#include "cr_flows.h"
#include <stdio.h>
#include <string.h>
#include <arpa/inet.h>

void cr_flows_init(cr_flows_t *t) {
  memset(t, 0, sizeof(*t));
  t->next_id = 1;
}

cr_flow_t *cr_flow_new(cr_flows_t *t, uint8_t proto, uint32_t src_ip, uint16_t sport,
                       uint32_t dst_ip, uint16_t dport, int64_t now_ms) {
  cr_flow_t *f = NULL;

  for(int i = 0; i < CR_MAX_FLOWS; i++) {
    if(t->flows[i].id == 0) { f = &t->flows[i]; break; }
  }
  if(!f) { t->dropped_flows++; return NULL; }

  memset(f, 0, sizeof(*f));
  f->id = t->next_id++;
  f->proto = proto;
  f->src_ip = src_ip; f->dst_ip = dst_ip;
  f->sport = sport; f->dport = dport;
  f->first_ms = f->last_ms = now_ms;
  f->dirty = 1;

  const char *h = cr_dns_cache_get(&t->dns, dst_ip);
  if(h) cr_sanitize(f->host, h, sizeof(f->host));
  return f;
}

void cr_flow_account(cr_flows_t *t, cr_flow_t *f, int outbound, uint32_t len, int64_t now_ms) {
  t->total_pkts++;
  if(!f) return;

  if(outbound) {
    f->bytes_out += len; f->pkts_out++;
    if(!f->first_out_ms) f->first_out_ms = now_ms;
    f->last_out_ms = now_ms;
  } else {
    if(f->last_in_ms) {
      int64_t gap = now_ms - f->last_in_ms;
      if(gap > f->max_gap_ms) f->max_gap_ms = gap;
      /* gap event only if the app kept sending while nothing came back */
      if(gap >= CR_GAP_MIN_MS && f->last_out_ms > f->last_in_ms && f->proto == 17) {
        if(t->num_gaps < CR_MAX_GAPS) {
          cr_gap_t *g = &t->gaps[t->num_gaps++];
          g->flow_id = f->id; g->ts_ms = now_ms; g->gap_ms = gap;
        } else
          t->gaps_dropped++;
      }
    }
    f->bytes_in += len; f->pkts_in++;
    if(!f->first_in_ms) f->first_in_ms = now_ms;
    f->last_in_ms = now_ms;
  }
  f->last_ms = now_ms;
  f->dirty = 1;
}

void cr_flow_close(cr_flow_t *f, int64_t now_ms) {
  if(!f || f->closed_ms) return;
  f->closed_ms = now_ms;
  f->dirty = 1;
}

void cr_flows_dns_answer(cr_flows_t *t, uint32_t ip_be, const char *name) {
  const char *old = cr_dns_cache_get(&t->dns, ip_be);
  char clean[CR_HOST_MAX];
  cr_sanitize(clean, name, sizeof(clean));
  if(!clean[0]) return;
  if(old && strcmp(old, clean) == 0) return;

  cr_dns_cache_put(&t->dns, ip_be, clean);
  if(t->num_newdns < CR_MAX_NEWDNS) {
    cr_newdns_t *d = &t->newdns[t->num_newdns++];
    d->ip_be = ip_be;
    strcpy(d->name, clean);
  }
  /* late answers (rare): name open flows to that ip that have none yet */
  for(int i = 0; i < CR_MAX_FLOWS; i++) {
    cr_flow_t *f = &t->flows[i];
    if(f->id && !f->closed_ms && f->dst_ip == ip_be && !f->host[0]) {
      strcpy(f->host, clean);
      f->dirty = 1;
    }
  }
}

static void ip2str(uint32_t ip_be, char *out) {
  const uint8_t *b = (const uint8_t *) &ip_be;
  sprintf(out, "%u.%u.%u.%u", b[0], b[1], b[2], b[3]);
}

int cr_flows_dump(cr_flows_t *t, char *buf, int buflen, int64_t now_ms) {
  int o = 0, open = 0;
  char s[16], d[16];
  (void) now_ms;

  if(buflen < 2) return 0;
  buf[0] = '\0';
#define ROOM (buflen - o)
#define ADD(...) do { int n = snprintf(buf + o, ROOM, __VA_ARGS__); \
    if(n < 0 || n >= ROOM) { buf[o] = '\0'; goto full; } o += n; } while(0)

  for(int i = 0; i < CR_MAX_FLOWS; i++) {
    cr_flow_t *f = &t->flows[i];
    if(!f->id) continue;
    if(!f->closed_ms) open++;
    if(!f->dirty) continue;

    ip2str(f->src_ip, s); ip2str(f->dst_ip, d);
    ADD("F\t%llu\t%u\t%s\t%u\t%s\t%u\t%llu\t%llu\t%u\t%u\t%lld\t%lld\t%lld\t%lld\t%lld\t%lld\t%lld\t%s\n",
        (unsigned long long) f->id, f->proto, s, f->sport, d, f->dport,
        (unsigned long long) f->bytes_out, (unsigned long long) f->bytes_in,
        f->pkts_out, f->pkts_in,
        (long long) f->first_ms, (long long) f->last_ms,
        (long long) f->first_out_ms, (long long) f->first_in_ms, (long long) f->last_in_ms,
        (long long) f->max_gap_ms, (long long) f->closed_ms, f->host[0] ? f->host : "-");
    f->dirty = 0;
    if(f->closed_ms) f->id = 0; /* reported once after close: release */
  }

  for(int i = 0; i < t->num_gaps; i++) {
    ADD("G\t%llu\t%lld\t%lld\n", (unsigned long long) t->gaps[i].flow_id,
        (long long) t->gaps[i].ts_ms, (long long) t->gaps[i].gap_ms);
  }
  t->num_gaps = 0;

  for(int i = 0; i < t->num_newdns; i++) {
    ip2str(t->newdns[i].ip_be, d);
    ADD("D\t%s\t%s\n", d, t->newdns[i].name);
  }
  t->num_newdns = 0;

  ADD("S\t%llu\t%d\t%llu\t%u\n", (unsigned long long) t->total_pkts, open,
      (unsigned long long) t->dropped_flows, t->gaps_dropped);
  return o;

full:
  /* buffer too small: remaining dirty flows are reported next time */
  return o;
#undef ADD
#undef ROOM
}
