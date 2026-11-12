/*
 * ics-openvpn configures OpenSSL with no-dtls (OpenVPN does not use it). OpenConnect needs DTLS
 * for the Cisco UDP channel (DTLS 1.2 and the pre-standard DTLS 1.0 of older ASAs), and the DTLS
 * sources are compiled in anyway, so this build (only this one: libssl/libcrypto inside
 * libopenconnect.so) turns it back on. Placed ahead of ics-openvpn's include directory.
 */
#include_next <openssl/configuration.h>
#undef OPENSSL_NO_DTLS
#undef OPENSSL_NO_DTLS1
#undef OPENSSL_NO_DTLS1_2
