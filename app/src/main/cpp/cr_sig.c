/*
 * CodRadar - Call of Duty: Mobile payload signatures (conditions from nDPI cod_mobile.c,
 * LGPL-3.0-or-later, ntop.org / V.G; see cr_sig.h). Copyright (C) 2026 Ali Feyzi. GPL-3.0-or-later.
 */
#include "cr_sig.h"
#include <string.h>

int cr_sig_is_probe(const uint8_t *p, int len, uint16_t sport, uint16_t dport) {
  if(!p || len != CR_SIG_PROBE_LEN) return 0;
  if(sport != CR_SIG_PROBE_PORT && dport != CR_SIG_PROBE_PORT) return 0;
  return memcmp(p + 8, "ping", 4) == 0;
}

/* plain memmem (not every libc in the build matrix declares it) */
static int contains(const uint8_t *h, int hlen, const char *n, int nlen) {
  if(nlen <= 0 || hlen < nlen) return 0;
  for(int i = 0; i <= hlen - nlen; i++)
    if(h[i] == (uint8_t) n[0] && memcmp(h + i, n, nlen) == 0) return 1;
  return 0;
}

int cr_sig_is_match(const uint8_t *p, int len) {
  if(!p || len < CR_SIG_MATCH_MIN_LEN || p[0] != CR_SIG_MATCH_FIRST) return 0;
  return contains(p, len, CR_SIG_MATCH_TEXT, (int) sizeof(CR_SIG_MATCH_TEXT) - 1);
}

uint8_t cr_sig_packet(const uint8_t *p, int len, uint16_t sport, uint16_t dport, int outbound) {
  if(cr_sig_is_probe(p, len, sport, dport)) return outbound ? CR_SIG_PROBE_OUT : CR_SIG_PROBE_IN;
  if(cr_sig_is_match(p, len)) return CR_SIG_MATCH;
  return 0;
}
