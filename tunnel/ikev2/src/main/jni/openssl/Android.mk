# OpenSSL's libcrypto, built per ABI by the buildStrongswanOpenSsl Gradle task
# (tunnel/ikev2/src/main/openssl) into tunnel/ikev2/build/strongswan-openssl.
LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)

LOCAL_MODULE := libcrypto_static
LOCAL_SRC_FILES := ../../../../build/strongswan-openssl/$(TARGET_ARCH_ABI)/libcrypto.a
LOCAL_EXPORT_C_INCLUDES := $(openssl_PATH)

include $(PREBUILT_STATIC_LIBRARY)
