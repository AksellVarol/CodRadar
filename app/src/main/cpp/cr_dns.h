/*
 * CodRadar - DNS reply parser and IPv4 -> hostname cache.
 * Written for CodRadar (own code). Copyright (C) 2026 Ali Feyzi.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version. See NOTICE in the repository root.
 */
#ifndef CR_DNS_H
#define CR_DNS_H

#include <stdint.h>

#define CR_HOST_MAX 64

/* Called for every IPv4 A record in a DNS reply.
 * ip_be: address in network byte order. name: the query name (NUL terminated). */
typedef void (*cr_dns_cb)(uint32_t ip_be, const char *name, void *userdata);

/* Parses a DNS response message (UDP payload). Returns the number of A
 * records reported, 0 if none, -1 if the buffer is not a valid response. */
int cr_dns_parse_reply(const uint8_t *buf, int len, cr_dns_cb cb, void *userdata);

/* Returns 1 if the payload looks like a DNS query (QR bit clear, qdcount>0). */
int cr_dns_is_query(const uint8_t *buf, int len);

/* ---- fixed size IPv4 -> hostname cache (open addressing, overwrite on collision) ---- */
#define CR_DNS_CACHE_SIZE 1024

typedef struct {
  uint32_t ip_be;
  char name[CR_HOST_MAX];
} cr_dns_entry_t;

typedef struct {
  cr_dns_entry_t e[CR_DNS_CACHE_SIZE];
} cr_dns_cache_t;

void cr_dns_cache_put(cr_dns_cache_t *c, uint32_t ip_be, const char *name);
/* Returns the cached name or NULL. */
const char *cr_dns_cache_get(const cr_dns_cache_t *c, uint32_t ip_be);

/* Copies src into dst keeping only printable ASCII (safe for JNI NewStringUTF and TSV). */
void cr_sanitize(char *dst, const char *src, int dstlen);

#endif
