# libandroidbridge: strongSwan's JNI glue (src/frontends/android/.../jni/libandroidbridge),
# built from the upstream sources except backend/android_service.c, our modified copy
# (pre-shared keys, EAP method). BYOD sources are left out.
#
# Each part is built from its own directory: ndk-build mirrors source paths relative to
# LOCAL_PATH under the object directory, and longer ones exceed Windows' 260-character limit.
bridge_PATH := $(strongswan_PATH)/src/frontends/android/app/src/main/jni/libandroidbridge
bridge_INCLUDES := \
	$(bridge_PATH) \
	$(bridge_PATH)/backend \
	$(strongswan_PATH)/src/libipsec \
	$(strongswan_PATH)/src/libcharon \
	$(strongswan_PATH)/src/libstrongswan
bridge_CFLAGS := $(strongswan_CFLAGS) \
	-DPLUGINS='"$(strongswan_CHARON_PLUGINS)"'

# our android_service.c
LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_SRC_FILES := backend/android_service.c
LOCAL_C_INCLUDES := $(bridge_INCLUDES)
LOCAL_CFLAGS := $(bridge_CFLAGS)
LOCAL_MODULE := androidbridge_service
LOCAL_ARM_MODE := arm
include $(BUILD_STATIC_LIBRARY)

# the upstream sources
LOCAL_PATH := $(bridge_PATH)
include $(CLEAR_VARS)
LOCAL_SRC_FILES := \
	android_jni.c \
	backend/android_attr.c \
	backend/android_creds.c \
	backend/android_fetcher.c \
	backend/android_dns_proxy.c \
	backend/android_private_key.c \
	backend/android_scheduler.c \
	charonservice.c \
	kernel/android_ipsec.c \
	kernel/android_net.c \
	kernel/network_manager.c \
	vpnservice_builder.c
LOCAL_C_INCLUDES := $(bridge_INCLUDES)
LOCAL_CFLAGS := $(bridge_CFLAGS)
LOCAL_MODULE := libandroidbridge
LOCAL_ARM_MODE := arm
LOCAL_LDLIBS := -llog
LOCAL_WHOLE_STATIC_LIBRARIES := androidbridge_service
LOCAL_SHARED_LIBRARIES := libstrongswan libipsec libcharon
include $(BUILD_SHARED_LIBRARY)
