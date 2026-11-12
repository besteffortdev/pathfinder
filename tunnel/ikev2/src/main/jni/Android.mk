# strongSwan's charon for Android (libandroidbridge + libcharon + libipsec + libstrongswan),
# from the release in third_party/strongswan (fetched by the prepareStrongswan Gradle task).
# Adapted from strongSwan 6.1.0 src/frontends/android/app/src/main/jni/Android.mk:
# no BYOD/TNC, OpenSSL's libcrypto built from the ics-openvpn submodule, and our own
# libandroidbridge makefile (it adds pre-shared keys).
LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)

strongswan_CHARON_PLUGINS := android-log socket-default openssl nonce \
	pkcs1 pem x509 xcbc kdf revocation \
	eap-identity eap-mschapv2 eap-md5 eap-gtc eap-tls

strongswan_PLUGINS := $(strongswan_CHARON_PLUGINS)

# absolute paths keep object paths under Windows' 260-character limit
repo_PATH := $(abspath $(LOCAL_PATH)/../../../../..)
strongswan_PATH := $(repo_PATH)/third_party/strongswan
openssl_PATH := $(repo_PATH)/third_party/ics-openvpn/main/src/main/cpp/openssl/include

ifeq ($(wildcard $(strongswan_PATH)/Android.common.mk),)
$(error strongSwan sources missing: run ./gradlew :tunnel:ikev2:prepareStrongswan)
endif

include $(strongswan_PATH)/Android.common.mk

# CFLAGS as upstream, plus HAVE_SIGWAITINFO (bionic has it from API 23)
strongswan_CFLAGS := \
	-Wall \
	-Wextra \
	-Wno-format \
	-Wno-pointer-sign \
	-Wno-pointer-arith \
	-Wno-sign-compare \
	-Wno-strict-aliasing \
	-Wno-unused-parameter \
	-Wno-missing-field-initializers \
	-Wno-self-assign \
	-DHAVE___BOOL \
	-DHAVE_STDBOOL_H \
	-DHAVE_ALLOCA_H \
	-DHAVE_ALLOCA \
	-DHAVE_CLOCK_GETTIME \
	-DHAVE_SIGWAITINFO \
	-DHAVE_DLADDR \
	-DHAVE_PRCTL \
	-DHAVE_LINUX_UDP_H \
	-DHAVE_STRUCT_SADB_X_POLICY_SADB_X_POLICY_PRIORITY \
	-DHAVE_IPSEC_MODE_BEET \
	-DHAVE_IPSEC_DIR_FWD \
	-DHAVE_IN6ADDR_ANY \
	-DHAVE_IN6_PKTINFO \
	-DHAVE_NETINET_IP6_H \
	-DCONFIG_H_INCLUDED \
	-DMONOLITHIC \
	-DUSE_IKEV1 \
	-DUSE_IKEV2 \
	-DUSE_BUILTIN_PRINTF \
	-DDEBUG \
	-DCHARON_UDP_PORT=0 \
	-DCHARON_NATT_PORT=0 \
	-DVERSION=\"$(strongswan_VERSION)\" \
	-DDEV_RANDOM=\"/dev/random\" \
	-DDEV_URANDOM=\"/dev/urandom\"

include $(LOCAL_PATH)/openssl/Android.mk $(LOCAL_PATH)/libandroidbridge/Android.mk \
	$(addprefix $(strongswan_PATH)/src/,$(addsuffix /Android.mk, \
		libipsec libcharon libstrongswan))
