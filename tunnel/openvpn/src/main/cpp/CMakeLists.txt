# OpenVPN 2.x for Android, built from the ics-openvpn submodule (third_party/ics-openvpn).
#
# ics-openvpn's own CMakeLists also builds OpenVPN 3 (AGPLv3, not compatible with GPLv2-only
# code, and it needs SWIG), so it is not used as is. Its library scripts and its OpenVPN source
# list are reused unchanged; only the executable is defined here: one self-contained
# libovpnexec.so with OpenSSL, LZO and LZ4 linked statically.
cmake_minimum_required(VERSION 3.22)
project(pathfinder_openvpn C)

# Reproducible builds, as upstream.
add_link_options("LINKER:--build-id=none")

set(ICS_LIBS lzo lz4 openssl)
include("${CMAKE_CURRENT_SOURCE_DIR}/../../../../../third_party/cmake/ics-openvpn-libs.cmake")

include("${ICS}/GetGitRevisionDescription.cmake")
git_describe(OPENVPN2_GIT "${ICS}/openvpn" "--tags" "--always" "--long")
message(STATUS "OpenVPN 2.x version ${OPENVPN2_GIT}")

# OpenVPN's sources: the `set(openvpn_srcs ...)` list of the upstream CMakeLists.
file(READ "${ICS}/CMakeLists.txt" ICS_LISTS)
string(REGEX MATCH "set\\(openvpn_srcs([^)]*)\\)" OPENVPN_SRCS_BLOCK "${ICS_LISTS}")
if(NOT CMAKE_MATCH_1)
    message(FATAL_ERROR "openvpn_srcs not found in ${ICS}/CMakeLists.txt: the submodule layout changed")
endif()
string(REGEX REPLACE "[ \t\r\n]+" ";" openvpn_srcs "${CMAKE_MATCH_1}")
list(FILTER openvpn_srcs INCLUDE REGEX "\\.c$")
list(TRANSFORM openvpn_srcs PREPEND "${ICS}/openvpn/")

# OpenVPN's main() is in openvpn.c; upstream's minivpn.c is empty.
add_executable(libovpnexec.so ${openvpn_srcs})
target_include_directories(libovpnexec.so PRIVATE
    "${ICS}/openvpn-config"
    "${ICS}/openvpn/src/compat"
    "${ICS}/openvpn/include"
    "${ICS}/lzo/include"
    "${ICS}/openvpn")
target_compile_definitions(libovpnexec.so PRIVATE
    -DHAVE_CONFIG_H
    -DCONFIGURE_GIT_REVISION=\"${OPENVPN2_GIT}\"
    -DCONFIGURE_GIT_FLAGS=\"\"
    -DTARGET_ABI=\"${ANDROID_ABI}\"
    -DOPENSSL_API_COMPAT=0x11000000L
    -DDEFAULT_DNS_UPDOWN=\"/not/supported/on/android\"
    -DENABLE_CRYPTO_OPENSSL=1)
target_compile_options(libovpnexec.so PRIVATE -fPIE)
target_link_libraries(libovpnexec.so PRIVATE ssl crypto lzo lz4 log -fPIE -pie)
