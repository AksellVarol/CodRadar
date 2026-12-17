/*
 * CodRadar - DNS reply parser and IPv4 -> hostname cache.
 * Written for CodRadar (own code). Copyright (C) 2026 Ali Feyzi.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version. See NOTICE in the repository root.
 */
#include "cr_dns.h"
#include <string.h>

static int rd16(const uint8_t *p) { return (p[0] << 8) | p[1]; }

/* Reads a (possibly compressed) name at *off into out (dotted). Advances *off past
 * the name in the original position. Returns 0 on success, -1 on malformed input. */
static int read_name(const uint8_t *buf, int len, int *off, char *out, int outlen) {
  int pos = *off, jumped = 0, hops = 0, o = 0;

  if(out && outlen > 0) out[0] = '\0';

  while(1) {
    if(pos >= len) return -1;
    uint8_t l = buf[pos];

    if(l == 0) {
      if(!jumped) *off = pos + 1;
      break;
    } else if((l & 0xC0) == 0xC0) {
      if(pos + 1 >= len) return -1;
      int ptr = ((l & 0x3F) << 8) | buf[pos + 1];
      if(!jumped) *off = pos + 2;
      jumped = 1;
      if(++hops > 16 || ptr >= len) return -1;
      pos = ptr;
    } else if((l & 0xC0) == 0) {
      if(pos + 1 + l > len) return -1;
      if(out && outlen > 0) {
        for(int i = 0; i < l; i++) {
          if(o && i == 0) { if(o < outlen - 1) out[o++] = '.'; }
          if(o < outlen - 1) out[o++] = (char) buf[pos + 1 + i];
        }
        out[o] = '\0';
      }
      pos += 1 + l;
    } else
      return -1; /* 0x40 / 0x80 label types are not used */
  }
  return 0;
}

int cr_dns_is_query(const uint8_t *buf, int len) {
  if(len < 12) return 0;
  return ((buf[2] & 0x80) == 0) && (rd16(buf + 4) > 0);
}

int cr_dns_parse_reply(const uint8_t *buf, int len, cr_dns_cb cb, void *userdata) {
  char qname[CR_HOST_MAX];
  int off = 12, found = 0;

  if(len < 12) return -1;
  if((buf[2] & 0x80) == 0) return -1;          /* not a response */

  int qd = rd16(buf + 4), an = rd16(buf + 6);
  qname[0] = '\0';

  for(int i = 0; i < qd; i++) {
    if(read_name(buf, len, &off, i == 0 ? qname : NULL, sizeof(qname)) < 0) return -1;
    off += 4;                                     /* qtype + qclass */
    if(off > len) return -1;
  }

  for(int i = 0; i < an; i++) {
    if(read_name(buf, len, &off, NULL, 0) < 0) return -1;
    if(off + 10 > len) return -1;
    int type = rd16(buf + off), klass = rd16(buf + off + 2), rdlen = rd16(buf + off + 8);
    off += 10;
    if(off + rdlen > len) return -1;

    if(type == 1 && klass == 1 && rdlen == 4 && qname[0]) {
      uint32_t ip;
      memcpy(&ip, buf + off, 4);
      if(cb) cb(ip, qname, userdata);
      found++;
    }
    off += rdlen;
  }
  return found;
}

/* ------------------------------------------------------------------------- */

static unsigned slot_of(uint32_t ip) {
  uint32_t h = ip * 2654435761u;
  return (h >> 16) % CR_DNS_CACHE_SIZE;
}

void cr_sanitize(char *dst, const char *src, int dstlen) {
  int o = 0;
  for(int i = 0; src[i] && o < dstlen - 1; i++) {
    char ch = src[i];
    if(ch > 32 && ch < 127 && ch != '\t') dst[o++] = ch;
  }
  dst[o] = '\0';
}

void cr_dns_cache_put(cr_dns_cache_t *c, uint32_t ip_be, const char *name) {
  unsigned s = slot_of(ip_be);
  /* linear probe 4 slots for same ip or empty, else overwrite home slot */
  for(int i = 0; i < 4; i++) {
    cr_dns_entry_t *e = &c->e[(s + i) % CR_DNS_CACHE_SIZE];
    if(e->ip_be == ip_be || e->ip_be == 0) {
      e->ip_be = ip_be;
      cr_sanitize(e->name, name, sizeof(e->name));
      return;
    }
  }
  c->e[s].ip_be = ip_be;
  cr_sanitize(c->e[s].name, name, sizeof(c->e[s].name));
}

const char *cr_dns_cache_get(const cr_dns_cache_t *c, uint32_t ip_be) {
  unsigned s = slot_of(ip_be);
  for(int i = 0; i < 4; i++) {
    const cr_dns_entry_t *e = &c->e[(s + i) % CR_DNS_CACHE_SIZE];
    if(e->ip_be == ip_be && ip_be != 0) return e->name;
    if(e->ip_be == 0) return NULL;
  }
  return NULL;
}
