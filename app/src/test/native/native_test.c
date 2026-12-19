/*
 * CodRadar - host-side tests for the native DNS parser and flow table.
 * Build & run (CI does this): cc -I app/src/main/cpp app/src/test/native/native_test.c \
 *   app/src/main/cpp/cr_dns.c app/src/main/cpp/cr_flows.c app/src/main/cpp/cr_sig.c -o native_test && ./native_test
 * Copyright (C) 2026 Ali Feyzi. GPL-3.0-or-later.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <arpa/inet.h>
#include "cr_dns.h"
#include "cr_flows.h"
#include "cr_sig.h"

static int fails = 0, passes = 0;
#define CHECK(c) do { if(c) passes++; else { fails++; printf("FAIL %s:%d %s\n", __FILE__, __LINE__, #c); } } while(0)

static char last_name[128]; static uint32_t last_ip; static int ncb;
static void cb(uint32_t ip, const char *name, void *ud) { (void) ud; last_ip = ip; strcpy(last_name, name); ncb++; }

/* response for lobby.codm.example A? -> CNAME c.example -> A 1.2.3.4, with compression */
static const uint8_t reply[] = {
  0x12,0x34, 0x81,0x80, 0x00,0x01, 0x00,0x02, 0x00,0x00, 0x00,0x00,
  5,'l','o','b','b','y', 4,'c','o','d','m', 7,'e','x','a','m','p','l','e', 0,
  0x00,0x01, 0x00,0x01,
  /* answer 1: CNAME, name ptr to 12 */
  0xC0,0x0C, 0x00,0x05, 0x00,0x01, 0,0,0,60, 0x00,0x04, 1,'c', 0xC0,0x1D,
  /* answer 2: A 1.2.3.4, name ptr */
  0xC0,0x0C, 0x00,0x01, 0x00,0x01, 0,0,0,60, 0x00,0x04, 1,2,3,4
};

static void test_dns(void) {
  ncb = 0;
  int n = cr_dns_parse_reply(reply, sizeof(reply), cb, NULL);
  CHECK(n == 1);
  CHECK(ncb == 1);
  CHECK(strcmp(last_name, "lobby.codm.example") == 0);
  CHECK(last_ip == inet_addr("1.2.3.4"));

  /* a query is not a reply */
  uint8_t q[sizeof(reply)];
  memcpy(q, reply, sizeof(reply)); q[2] = 0x01;
  CHECK(cr_dns_parse_reply(q, sizeof(q), cb, NULL) == -1);
  CHECK(cr_dns_is_query(q, sizeof(q)) == 1);

  /* truncated buffers never crash and report error */
  for(int l = 0; l < (int) sizeof(reply) - 4; l++) {
    int r = cr_dns_parse_reply(reply, l, cb, NULL);
    CHECK(r <= 0);
  }

  /* pointer loop */
  uint8_t loop[] = {0,0,0x81,0x80,0,1,0,0,0,0,0,0, 0xC0,0x0C, 0,1,0,1};
  CHECK(cr_dns_parse_reply(loop, sizeof(loop), cb, NULL) == -1);

  cr_dns_cache_t *c = calloc(1, sizeof(*c));
  cr_dns_cache_put(c, inet_addr("9.9.9.9"), "a.example");
  cr_dns_cache_put(c, inet_addr("9.9.9.9"), "b.example");
  CHECK(strcmp(cr_dns_cache_get(c, inet_addr("9.9.9.9")), "b.example") == 0);
  CHECK(cr_dns_cache_get(c, inet_addr("8.8.8.8")) == NULL);
  char s[16]; cr_sanitize(s, "ab\tc\x01" "defghijklmnopqrstuvwxyz", sizeof(s));
  CHECK(strcmp(s, "abcdefghijklmno") == 0);
  free(c);
}

static void test_flows(void) {
  cr_flows_t *t = malloc(sizeof(*t));
  cr_flows_init(t);
  cr_flows_dns_answer(t, inet_addr("98.98.97.26"), "match.example");

  cr_flow_t *f = cr_flow_new(t, 17, inet_addr("10.215.173.1"), 40000, inet_addr("98.98.97.26"), 7920, 1000);
  CHECK(f != NULL);
  CHECK(strcmp(f->host, "match.example") == 0);
  cr_flow_account(t, f, 1, 100, 1000);
  cr_flow_account(t, f, 0, 120, 1050);
  cr_flow_account(t, f, 1, 100, 1100);
  cr_flow_account(t, f, 1, 100, 1300);
  cr_flow_account(t, f, 0, 120, 1550);   /* 500 ms inbound gap while sending -> event */
  CHECK(f->pkts_out == 3 && f->pkts_in == 2);
  CHECK(f->bytes_out == 300 && f->bytes_in == 240);
  CHECK(f->max_gap_ms == 500);
  CHECK(f->first_out_ms == 1000 && f->first_in_ms == 1050);

  char *buf = malloc(65536);
  int n = cr_flows_dump(t, buf, 65536, 2000);
  CHECK(n > 0);
  CHECK(strstr(buf, "F\t1\t17\t10.215.173.1\t40000\t98.98.97.26\t7920\t300\t240\t3\t2\t1000\t1550\t1000\t1050\t1550\t500\t0\tmatch.example\t0\n") != NULL);
  CHECK(strstr(buf, "G\t1\t1550\t500\n") != NULL);
  CHECK(strstr(buf, "D\t98.98.97.26\tmatch.example\n") != NULL);
  CHECK(strstr(buf, "S\t5\t1\t0\t0\n") != NULL);

  /* not dirty -> not repeated */
  cr_flows_dump(t, buf, 65536, 2100);
  CHECK(strstr(buf, "F\t") == NULL);

  cr_flow_close(f, 3000);
  cr_flows_dump(t, buf, 65536, 3100);
  CHECK(strstr(buf, "\t3000\tmatch.example\t0\n") != NULL);
  CHECK(f->id == 0); /* released */

  /* small buffer: no overflow, still terminated */
  cr_flow_t *g = cr_flow_new(t, 6, inet_addr("10.215.173.1"), 1, inet_addr("1.1.1.1"), 65010, 5000);
  CHECK(g != NULL);
  n = cr_flows_dump(t, buf, 20, 5000);
  CHECK(n < 20 && strlen(buf) == (size_t) n);
  free(buf); free(t);
}

/* v0.1.2: IPv6 flows and the probe payload (P) line */
static void test_v6_and_probes(void) {
  cr_flows_t *t = malloc(sizeof(*t));
  cr_flows_init(t);
  uint8_t src6[16], dst6[16];
  inet_pton(AF_INET6, "fd00:2:fd00:1:fd00:1:fd00:1", src6);
  inet_pton(AF_INET6, "2402:4e00:1::7", dst6);
  cr_flow_t *f = cr_flow_new6(t, 17, src6, 40001, dst6, 7920, 1000);
  CHECK(f != NULL && f->ipver == 6);
  cr_flow_account(t, f, 1, 300, 1000);
  cr_flow_account(t, f, 0, 400, 1040);
  char *buf = malloc(65536);
  cr_flows_dump(t, buf, 65536, 1100);
  CHECK(strstr(buf, "F\t1\t17\tfd00:2:fd00:1:fd00:1:fd00:1\t40001\t2402:4e00:1::7\t7920\t300\t400\t1\t1\t") != NULL);

  /* first payload of a UDP 7500 flow is reported once, in hex, when it is a CoD probe ("ping" at 8);
   * later payloads and other ports are not */
  cr_flow_t *p = cr_flow_new(t, 17, inet_addr("10.215.173.1"), 50117, inet_addr("128.1.253.198"), 7500, 2000);
  uint8_t pl[12] = {0x01,0x02,0x03,0x04,0xaa,0xbb,0xcc,0xdd,'p','i','n','g'};
  cr_flow_payload(t, p, 1, pl, 12, 2000);
  cr_flow_payload(t, p, 1, pl, 12, 2001);
  cr_flow_t *g = cr_flow_new(t, 17, inet_addr("10.215.173.1"), 50118, inet_addr("128.1.253.198"), 7920, 2000);
  cr_flow_payload(t, g, 1, pl, 12, 2002);
  cr_flows_dump(t, buf, 65536, 2100);
  CHECK(strstr(buf, "P\t128.1.253.198\t7500\t01020304aabbccdd70696e67\t2000\n") != NULL);
  char *first = strstr(buf, "P\t");
  CHECK(first && strstr(first + 1, "P\t") == NULL);
  cr_flows_dump(t, buf, 65536, 2200);
  CHECK(strstr(buf, "P\t") == NULL);
  free(buf); free(t);
}

/* v0.1.3: nDPI CoD Mobile signatures (nDPI src/lib/protocols/cod_mobile.c) */
static void make_match(uint8_t *b, int len, uint8_t first, const char *text, int at) {
  memset(b, 0x41, len);
  b[0] = first;
  if(text) memcpy(b + at, text, strlen(text));
}

static void test_signatures(void) {
  uint8_t probe[12] = {0x00,0x00,0x00,0x01, 0x12,0x34,0x56,0x78, 'p','i','n','g'};
  /* probe: 12 bytes, "ping" at 8, port 7500 on either side */
  CHECK(cr_sig_is_probe(probe, 12, 50117, 7500) == 1);
  CHECK(cr_sig_is_probe(probe, 12, 7500, 50117) == 1);          /* the reply */
  CHECK(cr_sig_is_probe(probe, 12, 50117, 7920) == 0);          /* wrong port */
  CHECK(cr_sig_is_probe(probe, 11, 50117, 7500) == 0);          /* wrong length */
  uint8_t p13[13]; memcpy(p13, probe, 12); p13[12] = 0;
  CHECK(cr_sig_is_probe(p13, 13, 50117, 7500) == 0);
  uint8_t bad[12]; memcpy(bad, probe, 12); bad[11] = 'G';
  CHECK(cr_sig_is_probe(bad, 12, 50117, 7500) == 0);            /* "pinG" */
  uint8_t shifted[12] = {'p','i','n','g',0,0,0,0,0,0,0,0};
  CHECK(cr_sig_is_probe(shifted, 12, 50117, 7500) == 0);        /* "ping" not at offset 8 */
  CHECK(cr_sig_is_probe(NULL, 12, 50117, 7500) == 0);
  CHECK(cr_sig_packet(probe, 12, 50117, 7500, 1) == CR_SIG_PROBE_OUT);
  CHECK(cr_sig_packet(probe, 12, 50117, 7500, 0) == CR_SIG_PROBE_IN);

  /* match: > 350 bytes, first byte 0xCE, "LOC_PREFAB_LOADOUTNAME_1" anywhere */
  uint8_t m[600];
  make_match(m, 351, 0xCE, "LOC_PREFAB_LOADOUTNAME_1", 100);
  CHECK(cr_sig_is_match(m, 351) == 1);
  make_match(m, 600, 0xCE, "LOC_PREFAB_LOADOUTNAME_1", 600 - 24);   /* at the very end */
  CHECK(cr_sig_is_match(m, 600) == 1);
  make_match(m, 350, 0xCE, "LOC_PREFAB_LOADOUTNAME_1", 100);         /* 350 is not > 350 */
  CHECK(cr_sig_is_match(m, 350) == 0);
  make_match(m, 400, 0xCF, "LOC_PREFAB_LOADOUTNAME_1", 100);         /* wrong first byte */
  CHECK(cr_sig_is_match(m, 400) == 0);
  make_match(m, 400, 0xCE, NULL, 0);                                 /* 0xCE alone is not enough */
  CHECK(cr_sig_is_match(m, 400) == 0);
  make_match(m, 400, 0xCE, "LOC_PREFAB_LOADOUTNAME_2", 100);
  CHECK(cr_sig_is_match(m, 400) == 0);
  make_match(m, 400, 0xCE, "LOC_PREFAB_LOADOUTNAME_", 400 - 23);     /* truncated at the end */
  CHECK(cr_sig_is_match(m, 400) == 0);
  make_match(m, 400, 0xCE, "LOC_PREFAB_LOADOUTNAME_1", 100);
  CHECK(cr_sig_packet(m, 400, 40000, 7920, 0) == CR_SIG_MATCH);
  CHECK(cr_sig_packet(m, 400, 40000, 7920, 1) == CR_SIG_MATCH);

  /* flow table: sig bits in the F line (column 20); only the first 4 payloads are inspected */
  cr_flows_t *t = malloc(sizeof(*t));
  cr_flows_init(t);
  char *buf = malloc(65536);
  cr_flow_t *f = cr_flow_new(t, 17, inet_addr("10.215.173.1"), 40000, inet_addr("43.131.16.59"), 7913, 1000);
  uint8_t small[40]; memset(small, 0, sizeof(small));
  cr_flow_payload(t, f, 1, small, 40, 1000);
  cr_flow_payload(t, f, 0, m, 400, 1010);
  CHECK(f->sig == CR_SIG_MATCH);
  cr_flows_dump(t, buf, 65536, 1100);
  CHECK(strstr(buf, "\t7913\t") != NULL && strstr(buf, "\t-\t4\n") != NULL);

  cr_flow_t *late = cr_flow_new(t, 17, inet_addr("10.215.173.1"), 40001, inet_addr("43.131.16.59"), 7914, 1000);
  for(int i = 0; i < 4; i++) cr_flow_payload(t, late, 1, small, 40, 1000 + i);
  cr_flow_payload(t, late, 0, m, 400, 1010);   /* 5th packet: outside nDPI's window */
  CHECK(late->sig == 0);

  /* TCP never matches */
  cr_flow_t *tcp = cr_flow_new(t, 6, inet_addr("10.215.173.1"), 40002, inet_addr("43.131.16.59"), 7915, 1000);
  cr_flow_payload(t, tcp, 0, m, 400, 1010);
  CHECK(tcp->sig == 0);

  /* probe flow: request + reply bits; a non-"ping" first payload is never a replay template */
  cr_flow_t *pr = cr_flow_new(t, 17, inet_addr("10.215.173.1"), 50117, inet_addr("98.98.97.26"), 7500, 2000);
  cr_flow_payload(t, pr, 1, probe, 12, 2000);
  cr_flow_payload(t, pr, 0, probe, 12, 2040);
  CHECK(pr->sig == (CR_SIG_PROBE_OUT | CR_SIG_PROBE_IN));
  cr_flow_t *np = cr_flow_new(t, 17, inet_addr("10.215.173.1"), 50118, inet_addr("98.98.97.30"), 7500, 2000);
  cr_flow_payload(t, np, 1, bad, 12, 2000);
  cr_flow_payload(t, np, 1, probe, 12, 2001);   /* not the first outbound payload: never a template */
  CHECK(np->sig == CR_SIG_PROBE_OUT);
  cr_flows_dump(t, buf, 65536, 2100);
  CHECK(strstr(buf, "P\t98.98.97.26\t7500\t") != NULL);
  CHECK(strstr(buf, "P\t98.98.97.30\t") == NULL);
  CHECK(strstr(buf, "\t50117\t98.98.97.26\t7500\t") != NULL && strstr(buf, "\t-\t3\n") != NULL);
  free(buf); free(t);
}

int main(void) {
  test_dns();
  test_flows();
  test_v6_and_probes();
  test_signatures();
  printf("native tests: %d passed, %d failed\n", passes, fails);
  return fails ? 1 : 0;
}
