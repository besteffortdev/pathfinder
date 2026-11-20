# The ZeroTier One core (MPL-2.0) and our JNI glue, from the release sources in third_party/zerotier
# (fetched by :tunnel:zerotier:prepareZerotier).
#
# Only the core is built: node/ (CORE_OBJS in objects.mk) and osdep/OSUtils, plus the header-only
# prometheus-cpp-lite (MIT) its metrics use. Not the service (service/, osdep taps, port mapping),
# the controller or anything in nonfree/. ZeroTier's own java/ binding is GPL-3.0 and not used:
# zerotier_jni.cpp is ours. The app does the sockets, the tun and the Ethernet emulation.
cmake_minimum_required(VERSION 3.22)
project(pathfinder_zerotier CXX)

add_link_options("LINKER:--build-id=none")
set(CMAKE_POSITION_INDEPENDENT_CODE ON)
set(CMAKE_CXX_STANDARD 17)
set(CMAKE_CXX_STANDARD_REQUIRED ON)

get_filename_component(THIRD_PARTY "${CMAKE_CURRENT_SOURCE_DIR}/../../../../../third_party" ABSOLUTE)
set(ZT "${THIRD_PARTY}/zerotier")
if(NOT EXISTS "${ZT}/objects.mk" OR NOT EXISTS "${ZT}/include/ZeroTierOne.h")
    message(FATAL_ERROR "ZeroTier sources missing: run ./gradlew :tunnel:zerotier:prepareZerotier")
endif()

# CORE_OBJS from objects.mk, so a new release's file list is followed without editing this file.
file(READ "${ZT}/objects.mk" OBJECTS_MK)
string(FIND "${OBJECTS_MK}" "CORE_OBJS=" core_start)
string(FIND "${OBJECTS_MK}" "ONE_OBJS=" core_end)
math(EXPR core_length "${core_end} - ${core_start}")
string(SUBSTRING "${OBJECTS_MK}" ${core_start} ${core_length} CORE_BLOCK)
string(REGEX MATCHALL "[A-Za-z0-9_/]+\\.o" CORE_OBJS "${CORE_BLOCK}")
set(zt_srcs "")
foreach(obj ${CORE_OBJS})
    string(REGEX REPLACE "\\.o$" ".cpp" src "${obj}")
    list(APPEND zt_srcs "${ZT}/${src}")
endforeach()
list(LENGTH zt_srcs zt_count)
if(zt_count LESS 20)
    message(FATAL_ERROR "Could not read CORE_OBJS from ${ZT}/objects.mk")
endif()

# node/Metrics.cpp defines a global prometheus SaveToFile, whose thread wakes every 10 ms for as
# long as the library is loaded (the service exports metrics to a file; we never do). Build a
# copy without it: nothing in the core refers to it.
file(READ "${ZT}/node/Metrics.cpp" METRICS_CPP)
string(FIND "${METRICS_CPP}" "SaveToFile saver;" saver_at)
if(saver_at LESS 0)
    message(FATAL_ERROR "node/Metrics.cpp changed: check the SaveToFile workaround")
endif()
string(REPLACE "SaveToFile saver;" "" METRICS_CPP "${METRICS_CPP}")
file(WRITE "${CMAKE_CURRENT_BINARY_DIR}/Metrics.cpp" "${METRICS_CPP}")
list(REMOVE_ITEM zt_srcs "${ZT}/node/Metrics.cpp")
list(APPEND zt_srcs "${CMAKE_CURRENT_BINARY_DIR}/Metrics.cpp")

add_library(zerotier SHARED ${zt_srcs} zerotier_jni.cpp)
target_include_directories(zerotier PRIVATE
    "${ZT}/include" "${ZT}/node" "${ZT}/osdep"
    "${ZT}/ext/prometheus-cpp-lite-1.0/core/include"
    "${ZT}/ext/prometheus-cpp-lite-1.0/simpleapi/include")
# OMIT_JSON_SUPPORT: OSUtils without nlohmann/json (only the service uses it).
target_compile_definitions(zerotier PRIVATE OMIT_JSON_SUPPORT NDEBUG ZT_NO_TYPE_PUNNING)
target_compile_options(zerotier PRIVATE -O2 -fexceptions -frtti -Wno-deprecated -Wno-unused-parameter)
if(ANDROID_ABI STREQUAL "arm64-v8a")
    # As upstream's aarch64 build: AES and PMULL intrinsics, used only when the CPU has them.
    target_compile_options(zerotier PRIVATE -march=armv8-a+crypto)
endif()
target_link_libraries(zerotier PRIVATE log)
# Only the JNI entry points are exported.
target_link_options(zerotier PRIVATE "LINKER:--exclude-libs,ALL" "LINKER:--version-script=${CMAKE_CURRENT_SOURCE_DIR}/exports.map")
