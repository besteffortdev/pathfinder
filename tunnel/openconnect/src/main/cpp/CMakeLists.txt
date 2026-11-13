# libopenconnect (LGPL-2.1) for Android with its JNI binding, built from the release sources in
# third_party/openconnect (fetched by :tunnel:openconnect:prepareOpenconnect).
#
# Upstream's android/Makefile needs autotools and a Unix host, so the build is described here:
# the library source list of Makefile.am for OpenSSL + POSIX + built-in JSON + JNI, and a
# hand-written config.h. OpenSSL and LZ4 come from the ics-openvpn submodule (shared helper),
# libxml2 from its own CMake build, zlib from the NDK. Everything is linked into one
# libopenconnect.so; only OpenConnect's own symbols are exported.
cmake_minimum_required(VERSION 3.22)
project(pathfinder_openconnect C)

add_link_options("LINKER:--build-id=none")
set(CMAKE_POSITION_INDEPENDENT_CODE ON)

get_filename_component(THIRD_PARTY "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../third_party" ABSOLUTE)
set(OC "${THIRD_PARTY}/openconnect")
set(XML2 "${THIRD_PARTY}/libxml2")
if(NOT EXISTS "${OC}/version.c" OR NOT EXISTS "${XML2}/CMakeLists.txt")
    message(FATAL_ERROR "OpenConnect or libxml2 sources missing: run ./gradlew :tunnel:openconnect:prepareOpenconnect :tunnel:openconnect:prepareLibxml2")
endif()

set(ICS_LIBS lz4 openssl)
include("${THIRD_PARTY}/cmake/ics-openvpn-libs.cmake")
# DTLS back on for this OpenSSL build (see openssl-config/openssl/configuration.h).
set(OPENSSL_CONFIG_OVERRIDE "${CMAKE_CURRENT_SOURCE_DIR}/openssl-config")
target_include_directories(crypto BEFORE PUBLIC "${OPENSSL_CONFIG_OVERRIDE}")
target_include_directories(ssl BEFORE PUBLIC "${OPENSSL_CONFIG_OVERRIDE}")
# OpenSSL 4's DTLS sources that ics-openvpn's no-dtls list leaves out.
target_sources(ssl PRIVATE
    "${ICS}/openssl/ssl/dtls_conn_lookup.c"
    "${ICS}/openssl/ssl/dtls_record_rx.c"
    "${ICS}/openssl/ssl/rio/poll_immediate.c")

# libxml2: XML and HTML parsing and serialisation only, as upstream's Android build.
set(BUILD_SHARED_LIBS OFF)
foreach(opt CATALOG DEBUG HTTP ICONV ICU ISO8859X LEGACY MODULES PATTERN PROGRAMS PUSH PYTHON
        READLINE REGEXPS SAX1 TESTS THREADS TLS VALID XINCLUDE XPATH ZLIB)
    set(LIBXML2_WITH_${opt} OFF CACHE BOOL "" FORCE)
endforeach()
set(LIBXML2_WITH_HTML ON CACHE BOOL "" FORCE)
set(LIBXML2_WITH_OUTPUT ON CACHE BOOL "" FORCE)
add_subdirectory("${XML2}" libxml2 EXCLUDE_FROM_ALL)

file(READ "${OC}/version.c" OC_VERSION_C)
string(REGEX MATCH "\"v([^\"]+)\"" _ "${OC_VERSION_C}")
set(OC_VERSION "${CMAKE_MATCH_1}")
message(STATUS "OpenConnect ${OC_VERSION}")

set(oc_srcs
    version.c
    # library_srcs
    ssl.c http.c textbuf.c http-auth.c auth-common.c auth-html.c library.c compat.c lzs.c
    mainloop.c script.c ntlm.c digest.c mtucalc.c
    # Cisco with DTLS, Juniper with ESP, and the other protocols
    auth.c cstp.c hpke.c multicert.c dtls.c openssl-dtls.c
    oncp.c lzo.c auth-juniper.c esp.c esp-seqno.c openssl-esp.c
    pulse.c gpst.c auth-globalprotect.c array.c oath.c oidc.c ppp.c nullppp.c f5.c fortinet.c
    jsondump.c json/json.c
    # OpenSSL, POSIX tun, JNI (--enable-jni-standalone)
    openssl.c openssl-pkcs11.c tun.c)
list(TRANSFORM oc_srcs PREPEND "${OC}/")
# jni.c comes in through jni_sso.c, which adds the web sign-in (SSO) callbacks to it.
list(APPEND oc_srcs "${CMAKE_CURRENT_SOURCE_DIR}/jni_sso.c")

add_library(openconnect SHARED ${oc_srcs})
target_include_directories(openconnect PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}" "${OC}" "${OC}/json")
target_compile_definitions(openconnect PRIVATE
    HAVE_CONFIG_H
    OPENCONNECT_VERSION="${OC_VERSION}")
target_compile_options(openconnect PRIVATE
    -fvisibility=default
    -Wno-unused-parameter -Wno-sign-compare -Wno-missing-field-initializers -Wno-pointer-sign
    -Wno-deprecated-declarations)
target_link_libraries(openconnect PRIVATE ssl crypto lz4 LibXml2 z log m)
# The static libraries' symbols stay private to this library (strongSwan has its own OpenSSL).
target_link_options(openconnect PRIVATE "LINKER:--exclude-libs,ALL")
