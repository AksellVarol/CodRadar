/*
 * CodRadar - host-side tests for the native DNS parser and flow table.
 * Build & run (CI does this): cc -I app/src/main/cpp app/src/test/native/native_test.c \
 *   app/src/main/cpp/cr_dns.c app/src/main/cpp/cr_flows.c -o native_test && ./native_test
 * Copyright (C) 2026 Ali Feyzi. GPL-3.0-or-later.
 */
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <arpa/inet.h>
#include "cr_dns.h"
#include "cr_flows.h"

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
  CHECK(strstr(buf, "F\t1\t17\t10.215.173.1\t40000\t98.98.97.26\t7920\t300\t240\t3\t2\t1000\t1550\t1000\t1050\t1550\t500\t0\tmatch.example\n") != NULL);
  CHECK(strstr(buf, "G\t1\t1550\t500\n") != NULL);
  CHECK(strstr(buf, "D\t98.98.97.26\tmatch.example\n") != NULL);
  CHECK(strstr(buf, "S\t5\t1\t0\t0\n") != NULL);

  /* not dirty -> not repeated */
  cr_flows_dump(t, buf, 65536, 2100);
  CHECK(strstr(buf, "F\t") == NULL);

  cr_flow_close(f, 3000);
  cr_flows_dump(t, buf, 65536, 3100);
  CHECK(strstr(buf, "\t3000\tmatch.example\n") != NULL);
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

  /* first payload of a UDP 7500 flow is reported once, in hex; later payloads and other ports are not */
  cr_flow_t *p = cr_flow_new(t, 17, inet_addr("10.215.173.1"), 50117, inet_addr("128.1.253.198"), 7500, 2000);
  uint8_t pl[12] = {0x01,0x02,0x03,0x04,0xaa,0xbb,0xcc,0xdd,0,0,0,9};
  cr_flow_payload(t, p, pl, 12, 2000);
  cr_flow_payload(t, p, pl, 12, 2001);
  cr_flow_t *g = cr_flow_new(t, 17, inet_addr("10.215.173.1"), 50118, inet_addr("128.1.253.198"), 7920, 2000);
  cr_flow_payload(t, g, pl, 12, 2002);
  cr_flows_dump(t, buf, 65536, 2100);
  CHECK(strstr(buf, "P\t128.1.253.198\t7500\t01020304aabbccdd00000009\t2000\n") != NULL);
  char *first = strstr(buf, "P\t");
  CHECK(first && strstr(first + 1, "P\t") == NULL);
  cr_flows_dump(t, buf, 65536, 2200);
  CHECK(strstr(buf, "P\t") == NULL);
  free(buf); free(t);
}

int main(void) {
  test_dns();
  test_flows();
  test_v6_and_probes();
  printf("native tests: %d passed, %d failed\n", passes, fails);
  return fails ? 1 : 0;
}
