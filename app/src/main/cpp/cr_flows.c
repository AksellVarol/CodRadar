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
  f->ipver = 4;
  f->src_ip = src_ip; f->dst_ip = dst_ip;
  f->sport = sport; f->dport = dport;
  f->first_ms = f->last_ms = now_ms;
  f->dirty = 1;

  const char *h = cr_dns_cache_get(&t->dns, dst_ip);
  if(h) cr_sanitize(f->host, h, sizeof(f->host));
  return f;
}

cr_flow_t *cr_flow_new6(cr_flows_t *t, uint8_t proto, const uint8_t *src6, uint16_t sport,
                        const uint8_t *dst6, uint16_t dport, int64_t now_ms) {
  cr_flow_t *f = cr_flow_new(t, proto, 0, sport, 0, dport, now_ms);
  if(!f) return NULL;
  f->ipver = 6;
  memcpy(f->src6, src6, 16);
  memcpy(f->dst6, dst6, 16);
  f->host[0] = '\0'; /* the DNS cache is IPv4 only */
  return f;
}

void cr_flow_payload(cr_flows_t *t, cr_flow_t *f, int outbound, const uint8_t *data, int len, int64_t now_ms) {
  if(!f || f->proto != 17 || !data || len <= 0) return;

  /* nDPI cod_mobile.c inspects only the first packets of a flow */
  int is_probe = 0;
  if(f->sig_pkts < CR_SIG_MAX_PKTS) {
    f->sig_pkts++;
    uint8_t b = cr_sig_packet(data, len, f->sport, f->dport, outbound);
    is_probe = (b & CR_SIG_PROBE_OUT) != 0;
    if(b & ~f->sig) { f->sig |= b; f->dirty = 1; }
  }

  if(!outbound || f->probe_seen || f->dport != CR_PROBE_PORT) return;
  f->probe_seen = 1;
  /* only a packet that is a real CoD QoS probe may become the replay template */
  if(!is_probe || len > CR_PROBE_MAX_PAYLOAD || t->num_probes >= CR_MAX_PROBES) return;
  cr_probe_t *p = &t->probes[t->num_probes++];
  p->ipver = f->ipver; p->dst_ip = f->dst_ip; memcpy(p->dst6, f->dst6, 16);
  p->dport = f->dport; p->len = (uint8_t) len; memcpy(p->data, data, len); p->ts_ms = now_ms;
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

/* IPv4 or IPv6 text form (out must hold INET6_ADDRSTRLEN = 46). */
static void addr2str(uint8_t ipver, uint32_t ip4, const uint8_t *ip6, char *out) {
  if(ipver == 6) {
    if(!inet_ntop(AF_INET6, ip6, out, 46)) strcpy(out, "::");
  } else
    ip2str(ip4, out);
}

int cr_flows_dump(cr_flows_t *t, char *buf, int buflen, int64_t now_ms) {
  int o = 0, open = 0;
  char s[46], d[46];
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

    addr2str(f->ipver, f->src_ip, f->src6, s); addr2str(f->ipver, f->dst_ip, f->dst6, d);
    ADD("F\t%llu\t%u\t%s\t%u\t%s\t%u\t%llu\t%llu\t%u\t%u\t%lld\t%lld\t%lld\t%lld\t%lld\t%lld\t%lld\t%s\t%u\n",
        (unsigned long long) f->id, f->proto, s, f->sport, d, f->dport,
        (unsigned long long) f->bytes_out, (unsigned long long) f->bytes_in,
        f->pkts_out, f->pkts_in,
        (long long) f->first_ms, (long long) f->last_ms,
        (long long) f->first_out_ms, (long long) f->first_in_ms, (long long) f->last_in_ms,
        (long long) f->max_gap_ms, (long long) f->closed_ms, f->host[0] ? f->host : "-", f->sig);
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

  for(int i = 0; i < t->num_probes; i++) {
    cr_probe_t *p = &t->probes[i];
    char hex[CR_PROBE_MAX_PAYLOAD * 2 + 1];
    for(int k = 0; k < p->len; k++) sprintf(hex + 2 * k, "%02x", p->data[k]);
    hex[p->len * 2] = '\0';
    addr2str(p->ipver, p->dst_ip, p->dst6, d);
    ADD("P\t%s\t%u\t%s\t%lld\n", d, p->dport, hex, (long long) p->ts_ms);
  }
  t->num_probes = 0;

  ADD("S\t%llu\t%d\t%llu\t%u\n", (unsigned long long) t->total_pkts, open,
      (unsigned long long) t->dropped_flows, t->gaps_dropped);
  return o;

full:
  /* buffer too small: remaining dirty flows are reported next time */
  return o;
#undef ADD
#undef ROOM
}
