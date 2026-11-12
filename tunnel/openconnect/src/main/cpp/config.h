/*
 * OpenConnect's config.h for Android (bionic, NDK clang, OpenSSL 4 from ics-openvpn), written by
 * hand in place of the autotools output (config.h.in). Each define is what OpenConnect's
 * configure finds on Android; see CMakeLists.txt.
 */
#ifndef PATHFINDER_OPENCONNECT_CONFIG_H
#define PATHFINDER_OPENCONNECT_CONFIG_H

#define PACKAGE "openconnect"
#define PACKAGE_NAME "openconnect"
#define PACKAGE_TARNAME "openconnect"
#define PACKAGE_VERSION OPENCONNECT_VERSION
#define PACKAGE_STRING "openconnect " OPENCONNECT_VERSION
#define PACKAGE_BUGREPORT ""
#define PACKAGE_URL ""
#define VERSION OPENCONNECT_VERSION

#ifndef _GNU_SOURCE
#define _GNU_SOURCE 1
#endif

/* Not used: the app sets up the tun itself (no vpnc-script). */
#define DEFAULT_VPNCSCRIPT "/etc/vpnc/vpnc-script"
#define DEFAULT_PRIO "NORMAL:-VERS-SSL3.0:%COMPAT"

/* TLS: ics-openvpn's OpenSSL (no engines), with DTLS turned back on by openssl-config/. */
#define OPENCONNECT_OPENSSL 1
#define OPENSSL_SUPPRESS_DEPRECATED 1
#define HAVE_DTLS 1
#define HAVE_DTLS12 1
#define HAVE_SSL_CTX_PROTOVER 1
#define HAVE_BIO_METH_FREE 1
#define HAVE_SSL_CIPHER_FIND 1
#define HAVE_ESP 1
#define HAVE_HPKE_SUPPORT 1

#define HAVE_JSON 1
#define HAVE_LZ4 1
#define HAVE_LZ4_COMPRESS_DEFAULT 1
#define HAVE_LIBLOG 1

/* bionic */
#define STDC_HEADERS 1
#define HAVE_STDIO_H 1
#define HAVE_STDLIB_H 1
#define HAVE_STRING_H 1
#define HAVE_STRINGS_H 1
#define HAVE_INTTYPES_H 1
#define HAVE_STDINT_H 1
#define HAVE_SYS_STAT_H 1
#define HAVE_SYS_TYPES_H 1
#define HAVE_UNISTD_H 1
#define HAVE_ALLOCA_H 1
#define HAVE_DLFCN_H 1
#define HAVE_ASPRINTF 1
#define HAVE_VASPRINTF 1
#define HAVE_GETLINE 1
#define HAVE_STRNDUP 1
#define HAVE_STRCASESTR 1
#define HAVE_STRCHRNUL 1
#define HAVE_EPOLL 1
#define HAVE_POSIX_SPAWN 1
#define HAVE_LOCALTIME_R 1
#define HAVE_INET_ATON 1
#define HAVE_VA_COPY 1
#define HAVE___VA_COPY 1
#define HAVE_IPV6_PATHMTU 1
#define HAVE_STATFS 1
#define HAVE_BUILTIN_CLZ 1
#define IF_TUN_HDR "linux/if_tun.h"
#define ENDIAN_HDR "endian.h"

#endif
