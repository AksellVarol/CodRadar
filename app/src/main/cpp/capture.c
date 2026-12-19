/*
 * CodRadar - native VPN packet loop.
 *
 * The packet loop structure (select over the tun fd plus the zdtun sockets,
 * VpnService.protect() callback for every socket, DNAT of DNS queries sent to
 * the in-tunnel virtual DNS server, periodic zdtun purge) is adapted from
 * PCAPdroid app/src/main/jni/core/capture_vpn.c:
 *
 *   Copyright 2020-26 - Emanuele Faranda (PCAPdroid)
 *   https://github.com/emanuele-f/PCAPdroid
 *
 * Changes for CodRadar (2026, Ali Feyzi): no nDPI library/PCAP/blocking/proxy (v0.1.3 re-implements
 * nDPI's two CoD Mobile payload signatures in cr_sig.c); own
 * flow-statistics table (cr_flows.c) and DNS reply parser (cr_dns.c); a text
 * dump polled by Kotlin once per second instead of Java object batches.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */
#include <jni.h>
#include <pthread.h>
#include <stdlib.h>
#include <string.h>
#include <errno.h>
#include <fcntl.h>
#include <time.h>
#include <unistd.h>
#include <sys/select.h>
#include <netinet/in.h>
#include <arpa/inet.h>

#include "zdtun.h"
#include "third_party/net_headers.h"
#include "cr_flows.h"
#include "cr_dns.h"

#ifdef ANDROID
#include <android/log.h>
#define cr_log(...) __android_log_print(ANDROID_LOG_INFO, "CodRadar", __VA_ARGS__)
#define cr_err(...) __android_log_print(ANDROID_LOG_ERROR, "CodRadar", __VA_ARGS__)
#else
#define cr_log(...) do { printf(__VA_ARGS__); putchar('\n'); } while(0)
#define cr_err(...) do { fprintf(stderr, __VA_ARGS__); fputc('\n', stderr); } while(0)
#endif

#define CR_VPN_BUFSIZE 32768
#define CR_SELECT_TIMEOUT_MS 250
#define CR_PURGE_EVERY_MS 5000
#define CR_DUMP_BUFSIZE (1024 * 1024)

typedef struct {
  int tunfd;
  uint32_t vpn_dns;      /* in-tunnel virtual DNS ip (network order) */
  JNIEnv *env;
  jobject service;
  jmethodID mid_protect;
  zdtun_t *zdt;
} cr_ctx_t;

static volatile int g_running = 0;
static volatile uint32_t g_dns_server = 0;   /* real DNS (network order), may change */
static pthread_mutex_t g_lock = PTHREAD_MUTEX_INITIALIZER;
static cr_flows_t *g_flows = NULL;           /* guarded by g_lock */
static char *g_dump_buf = NULL;

static int64_t now_ms(void) {
  struct timespec ts;
  clock_gettime(CLOCK_REALTIME, &ts);
  return (int64_t) ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

/* ------------------------------------------------------------------------- */

static void protect_cb(zdtun_t *zdt, socket_t sock) {
  cr_ctx_t *ctx = (cr_ctx_t *) zdtun_userdata(zdt);
  JNIEnv *env = ctx->env;

  jboolean ok = (*env)->CallBooleanMethod(env, ctx->service, ctx->mid_protect, (jint) sock);
  if((*env)->ExceptionCheck(env)) {
    (*env)->ExceptionDescribe(env);
    (*env)->ExceptionClear(env);
    ok = JNI_FALSE;
  }
  if(!ok) cr_err("VpnService.protect(%d) failed", sock);
}

static void dns_cb(uint32_t ip_be, const char *name, void *ud) {
  cr_flows_dns_answer((cr_flows_t *) ud, ip_be, name);
}

/* Packet from the remote side (via zdtun) to the app: write it into the tun. */
static int remote2vpn(zdtun_t *zdt, zdtun_pkt_t *pkt, const zdtun_conn_t *conn) {
  cr_ctx_t *ctx = (cr_ctx_t *) zdtun_userdata(zdt);
  if(!g_running) return 0;

  const zdtun_5tuple_t *t = zdtun_conn_get_5tuple(conn);
  if(t->ipproto == IPPROTO_UDP && ntohs(t->dst_port) == 53 && pkt->l7_len > 0) {
    pthread_mutex_lock(&g_lock);
    cr_dns_parse_reply((const uint8_t *) pkt->l7, pkt->l7_len, dns_cb, g_flows);
    pthread_mutex_unlock(&g_lock);
  }

  if(write(ctx->tunfd, pkt->buf, pkt->len) < 0) {
    cr_err("tun write failed [%d]: %s", errno, strerror(errno));
    /* ENOBUFS: drop this packet but keep the connection (UDP game traffic tolerates loss) */
    if(errno == ENOBUFS && t->ipproto != IPPROTO_TCP) return 0;
    return -1;
  }
  return 0;
}

static void account_cb(zdtun_t *zdt, const zdtun_pkt_t *pkt, uint8_t to_zdtun, const zdtun_conn_t *conn) {
  (void) zdt;
  cr_flow_t *f = (cr_flow_t *) zdtun_conn_get_userdata(conn);
  int64_t now = now_ms();
  pthread_mutex_lock(&g_lock);
  cr_flow_account(g_flows, f, to_zdtun ? 1 : 0, pkt->len, now);
  if(pkt->tuple.ipproto == IPPROTO_UDP && pkt->l7_len > 0)
    cr_flow_payload(g_flows, f, to_zdtun ? 1 : 0, (const uint8_t *) pkt->l7, pkt->l7_len, now);
  pthread_mutex_unlock(&g_lock);
}

static int conn_open_cb(zdtun_t *zdt, zdtun_conn_t *conn) {
  (void) zdt;
  const zdtun_5tuple_t *t = zdtun_conn_get_5tuple(conn);
  cr_flow_t *f;

  pthread_mutex_lock(&g_lock);
  if(t->ipver == 6)
    f = cr_flow_new6(g_flows, t->ipproto, t->src_ip.ip6.s6_addr, ntohs(t->src_port),
                     t->dst_ip.ip6.s6_addr, ntohs(t->dst_port), now_ms());
  else
    f = cr_flow_new(g_flows, t->ipproto, t->src_ip.ip4, ntohs(t->src_port),
                    t->dst_ip.ip4, ntohs(t->dst_port), now_ms());
  pthread_mutex_unlock(&g_lock);
  zdtun_conn_set_userdata(conn, f);
  return 0; /* never block */
}

static void conn_close_cb(zdtun_t *zdt, const zdtun_conn_t *conn) {
  (void) zdt;
  cr_flow_t *f = (cr_flow_t *) zdtun_conn_get_userdata(conn);
  pthread_mutex_lock(&g_lock);
  cr_flow_close(f, now_ms());
  pthread_mutex_unlock(&g_lock);
  zdtun_conn_set_userdata((zdtun_conn_t *) conn, NULL);
}

/* ------------------------------------------------------------------------- */

static int run_loop(cr_ctx_t *ctx) {
  char *buffer = malloc(CR_VPN_BUFSIZE);
  int64_t next_purge = now_ms() + CR_PURGE_EVERY_MS;

  int flags = fcntl(ctx->tunfd, F_GETFL, 0);
  if(flags < 0 || fcntl(ctx->tunfd, F_SETFL, flags & ~O_NONBLOCK) < 0) {
    cr_err("fcntl ~O_NONBLOCK failed [%d]", errno);
    free(buffer);
    return -1;
  }

  while(g_running) {
    int max_fd;
    fd_set rd, wr;
    struct timeval tv = { .tv_sec = 0, .tv_usec = CR_SELECT_TIMEOUT_MS * 1000 };

    zdtun_fds(ctx->zdt, &max_fd, &rd, &wr);
    FD_SET(ctx->tunfd, &rd);
    if(ctx->tunfd > max_fd) max_fd = ctx->tunfd;

    if(select(max_fd + 1, &rd, &wr, NULL, &tv) < 0 && errno != EINTR) {
      cr_err("select failed [%d]: %s", errno, strerror(errno));
      break;
    }
    if(!g_running) break;

    if(FD_ISSET(ctx->tunfd, &rd)) {
      int size = read(ctx->tunfd, buffer, CR_VPN_BUFSIZE);
      if(size > 0) {
        zdtun_pkt_t pkt;

        if(zdtun_parse_pkt(ctx->zdt, buffer, size, &pkt) != 0) goto housekeeping;
        if(pkt.flags & ZDTUN_PKT_IS_FRAGMENT) goto housekeeping;
        if(pkt.tuple.ipver != 4 && pkt.tuple.ipver != 6) goto housekeeping;

        /* the virtual DNS is IPv4 only; IPv6 packets are forwarded as they are (v0.1.2) */
        int to_vdns = (pkt.tuple.ipver == 4) && (pkt.tuple.dst_ip.ip4 == ctx->vpn_dns);
        /* Only plain DNS over UDP is served by the virtual DNS (drops DoT 853 spam, TCP DNS) */
        if(to_vdns && !(pkt.tuple.ipproto == IPPROTO_UDP && ntohs(pkt.tuple.dst_port) == 53))
          goto housekeeping;

        int tcp_established = (pkt.tuple.ipproto == IPPROTO_TCP) &&
                              (!(pkt.tcp->th_flags & TH_SYN) || (pkt.tcp->th_flags & TH_ACK));

        zdtun_conn_t *conn = zdtun_lookup(ctx->zdt, &pkt.tuple, !tcp_established);
        if(!conn) goto housekeeping;

        if(to_vdns && zdtun_conn_get_status(conn) == CONN_STATUS_NEW) {
          uint32_t dns = g_dns_server;
          if(dns) {
            zdtun_ip_t ip;
            memset(&ip, 0, sizeof(ip));
            ip.ip4 = dns;
            zdtun_conn_dnat(conn, &ip, htons(53), 4);
          }
        }

        if(zdtun_forward(ctx->zdt, &pkt, conn) != 0) {
          zdtun_conn_close(ctx->zdt, conn, CONN_STATUS_ERROR);
          goto housekeeping;
        }
      } else if(size < 0 && errno != EINTR && errno != EAGAIN) {
        cr_err("tun read failed [%d]: %s", errno, strerror(errno));
        if(errno == EBADF) break;
      }
    } else
      zdtun_handle_fd(ctx->zdt, &rd, &wr);

housekeeping:
    if(now_ms() >= next_purge) {
      zdtun_purge_expired(ctx->zdt);
      next_purge = now_ms() + CR_PURGE_EVERY_MS;
    }
  }

  free(buffer);
  return 0;
}

/* ------------------------------------------------------------------------- */
/* JNI: com.aksell.codradar.capture.NativeCapture                             */

static uint32_t parse_ip(JNIEnv *env, jstring s) {
  if(!s) return 0;
  const char *c = (*env)->GetStringUTFChars(env, s, NULL);
  struct in_addr a;
  uint32_t ip = (c && inet_pton(AF_INET, c, &a) == 1) ? a.s_addr : 0;
  if(c) (*env)->ReleaseStringUTFChars(env, s, c);
  return ip;
}

JNIEXPORT jint JNICALL
Java_com_aksell_codradar_capture_NativeCapture_nativeRun(JNIEnv *env, jclass clazz, jobject service,
    jint tunfd, jstring vpnDns, jstring dnsServer, jint mtu) {
  (void) clazz;
  cr_ctx_t ctx;
  memset(&ctx, 0, sizeof(ctx));
  ctx.tunfd = tunfd;
  ctx.env = env;
  ctx.service = service;
  ctx.vpn_dns = parse_ip(env, vpnDns);
  g_dns_server = parse_ip(env, dnsServer);

  jclass cls = (*env)->GetObjectClass(env, service);
  ctx.mid_protect = (*env)->GetMethodID(env, cls, "protect", "(I)Z");
  if(!ctx.mid_protect) { cr_err("protect(int) not found"); return -1; }

  pthread_mutex_lock(&g_lock);
  if(!g_flows) g_flows = malloc(sizeof(cr_flows_t));
  cr_flows_init(g_flows);
  pthread_mutex_unlock(&g_lock);

  zdtun_callbacks_t cb;
  memset(&cb, 0, sizeof(cb));
  cb.send_client = remote2vpn;
  cb.account_packet = account_cb;
  cb.on_socket_open = protect_cb;
  cb.on_connection_open = conn_open_cb;
  cb.on_connection_close = conn_close_cb;

  ctx.zdt = zdtun_init(&cb, &ctx);
  if(!ctx.zdt) { cr_err("zdtun_init failed"); return -2; }
  if(mtu > 0) zdtun_set_mtu(ctx.zdt, mtu);

  g_running = 1;
  cr_log("packet loop started (fd=%d mtu=%d)", tunfd, mtu);
  int rv = run_loop(&ctx);
  g_running = 0;

  zdtun_finalize(ctx.zdt); /* fires conn_close_cb for every open connection */
  cr_log("packet loop stopped");
  return rv;
}

JNIEXPORT void JNICALL
Java_com_aksell_codradar_capture_NativeCapture_nativeStop(JNIEnv *env, jclass clazz) {
  (void) env; (void) clazz;
  g_running = 0;
}

JNIEXPORT void JNICALL
Java_com_aksell_codradar_capture_NativeCapture_nativeSetDnsServer(JNIEnv *env, jclass clazz, jstring dns) {
  (void) clazz;
  uint32_t ip = parse_ip(env, dns);
  if(ip) g_dns_server = ip;
}

JNIEXPORT jstring JNICALL
Java_com_aksell_codradar_capture_NativeCapture_nativeDump(JNIEnv *env, jclass clazz) {
  (void) clazz;
  pthread_mutex_lock(&g_lock);
  if(!g_flows) { pthread_mutex_unlock(&g_lock); return (*env)->NewStringUTF(env, ""); }
  if(!g_dump_buf) g_dump_buf = malloc(CR_DUMP_BUFSIZE);
  cr_flows_dump(g_flows, g_dump_buf, CR_DUMP_BUFSIZE, now_ms());
  jstring s = (*env)->NewStringUTF(env, g_dump_buf);
  pthread_mutex_unlock(&g_lock);
  return s;
}
