# OpenSSL libcrypto for strongSwan (its "libcrypto_static" ndk-build module), from the same
# ics-openvpn OpenSSL scripts the OpenVPN build uses. Configured and built per ABI by the
# buildStrongswanOpenSsl Gradle task (build-logic StrongswanTasks.kt).
cmake_minimum_required(VERSION 3.22)
project(strongswan_openssl C)

set(ICS_LIBS openssl)
include("${CMAKE_CURRENT_SOURCE_DIR}/../../../../../third_party/cmake/ics-openvpn-libs.cmake")

# libstrongswan is a shared library: the static libcrypto linked into it must be PIC.
set_target_properties(crypto PROPERTIES POSITION_INDEPENDENT_CODE ON)

# Sources upstream OpenSSL builds into libcrypto that ics-openvpn's list leaves out (OpenVPN
# never reaches them; strongSwan's PKCS#7/CMS code does), or builds only into its libssl.
target_sources(crypto PRIVATE
    "${ICS}/openssl/crypto/cms/cms_rsa.c"
    "${ICS}/openssl/crypto/cms/cms_dh.c"
    "${ICS}/openssl/crypto/cms/cms_ec.c"
    "${ICS}/openssl/ssl/record/methods/tls_pad.c"
    "${ICS}/openssl/ssl/record/methods/ssl3_cbc.c")
