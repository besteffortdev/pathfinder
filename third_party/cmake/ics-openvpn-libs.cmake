# Reuses the library build scripts of the ics-openvpn submodule (lzo.cmake, lz4.cmake,
# openssl/openssl.cmake) unchanged, from any CMakeLists.txt in this repository.
#
#   set(ICS_LIBS lzo lz4 openssl)   # what to define: targets lzo, lz4, crypto + ssl
#   include(<repo>/third_party/cmake/ics-openvpn-libs.cmake)
#
# Never include ics-openvpn's own CMakeLists.txt: it also builds OpenVPN 3 (AGPLv3).

get_filename_component(ICS "${CMAKE_CURRENT_LIST_DIR}/../ics-openvpn/main/src/main/cpp" ABSOLUTE)
if(NOT EXISTS "${ICS}/openssl/openssl.cmake")
    message(FATAL_ERROR "ics-openvpn sources missing. Run:\n"
        "  git submodule update --init --depth 1 third_party/ics-openvpn\n"
        "  git -C third_party/ics-openvpn submodule update --init --depth 1 main/src/main/cpp/openvpn main/src/main/cpp/openssl main/src/main/cpp/lz4")
endif()

# The scripts name sources relative to their own directory (through PREPEND) and include
# directories through CMAKE_CURRENT_SOURCE_DIR: make both point into the submodule.
function(PREPEND var prefix)
    set(listVar "")
    foreach(f ${ARGN})
        list(APPEND listVar "${ICS}/${prefix}/${f}")
    endforeach()
    set(${var} "${listVar}" PARENT_SCOPE)
endfunction()

set(SSLLIBTYPE STATIC)
set(OPENSSL_PATH "openssl")
set(ICS_OWN_SOURCE_DIR "${CMAKE_CURRENT_SOURCE_DIR}")
set(CMAKE_CURRENT_SOURCE_DIR "${ICS}")
if("lzo" IN_LIST ICS_LIBS)
    include("${ICS}/lzo.cmake")
endif()
if("lz4" IN_LIST ICS_LIBS)
    include("${ICS}/lz4.cmake")
endif()
if("openssl" IN_LIST ICS_LIBS)
    include("${ICS}/openssl/openssl.cmake")
endif()
set(CMAKE_CURRENT_SOURCE_DIR "${ICS_OWN_SOURCE_DIR}")
