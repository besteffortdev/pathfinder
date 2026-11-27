// SPDX-License-Identifier: GPL-2.0-or-later
//
// JNI glue between ZerotierNative (Kotlin) and the ZeroTier core's C API (include/ZeroTierOne.h).
//
// The core has no threads of its own: it calls back only from inside an API call, on the calling
// thread. Every call therefore passes that thread's JNIEnv as the core's "thread pointer" (tptr),
// and the callbacks use it. The user pointer (uptr) holds the Kotlin callbacks object.
//
// Callbacks still look the env up themselves (envOf): the core passes a null tptr from
// destructors, and Switch.cpp hands frames to detached std::threads of its own (NDP emulation,
// frames to our own MAC) with the caller's tptr, an env that is invalid there. Such a thread is
// attached and detached when it ends (an attached thread that exits aborts the process on Android).

#include <jni.h>
#include <android/log.h>
#include <arpa/inet.h>
#include <netinet/in.h>
#include <pthread.h>
#include <sys/socket.h>
#include <cstring>
#include <string>

#include "ZeroTierOne.h"

#define TAG "ZeroTier"

namespace {

struct Callbacks {
    jobject target = nullptr; // global ref to ZerotierNative.Callbacks
    jmethodID stateGet = nullptr;
    jmethodID statePut = nullptr;
    jmethodID wireSend = nullptr;
    jmethodID frame = nullptr;
    jmethodID networkConfig = nullptr;
    jmethodID event = nullptr;
};

struct Handle {
    ZT_Node* node = nullptr;
    Callbacks callbacks;
};

JavaVM* g_vm = nullptr;
pthread_key_t g_detach;

// The current thread's env, attaching the core's own threads (why not the tptr: file header).
JNIEnv* envOf(void*) {
    JNIEnv* env = nullptr;
    if (g_vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) == JNI_OK) return env;
    if (g_vm->AttachCurrentThreadAsDaemon(&env, nullptr) != JNI_OK) return nullptr;
    pthread_setspecific(g_detach, env);
    return env;
}
inline Callbacks* callbacksOf(void* uptr) { return &static_cast<Handle*>(uptr)->callbacks; }
inline Handle* handleOf(jlong h) { return reinterpret_cast<Handle*>(h); }

// A Kotlin exception must not stay pending across the core's code: log it and go on.
bool failed(JNIEnv* env, const char* where) {
    if (!env->ExceptionCheck()) return false;
    jthrowable e = env->ExceptionOccurred();
    env->ExceptionClear();
    jclass objectClass = env->FindClass("java/lang/Object");
    jmethodID toString = env->GetMethodID(objectClass, "toString", "()Ljava/lang/String;");
    auto text = static_cast<jstring>(env->CallObjectMethod(e, toString));
    if (env->ExceptionCheck()) env->ExceptionClear();
    const char* chars = text ? env->GetStringUTFChars(text, nullptr) : nullptr;
    __android_log_print(ANDROID_LOG_WARN, TAG, "%s: %s", where, chars ? chars : "exception");
    if (chars) env->ReleaseStringUTFChars(text, chars);
    // Attached core threads never return to Java, so their local refs are only freed here.
    if (text) env->DeleteLocalRef(text);
    env->DeleteLocalRef(objectClass);
    env->DeleteLocalRef(e);
    return true;
}

jbyteArray bytes(JNIEnv* env, const void* data, int length) {
    jbyteArray array = env->NewByteArray(length);
    if (array && length > 0) env->SetByteArrayRegion(array, 0, length, static_cast<const jbyte*>(data));
    return array;
}

// sockaddr <-> (address bytes, port). 4 or 16 bytes; nothing else is used.
jbyteArray addressBytes(JNIEnv* env, const sockaddr_storage* sa, int* port) {
    if (sa->ss_family == AF_INET) {
        auto in = reinterpret_cast<const sockaddr_in*>(sa);
        *port = ntohs(in->sin_port);
        return bytes(env, &in->sin_addr, 4);
    }
    if (sa->ss_family == AF_INET6) {
        auto in6 = reinterpret_cast<const sockaddr_in6*>(sa);
        *port = ntohs(in6->sin6_port);
        return bytes(env, &in6->sin6_addr, 16);
    }
    return nullptr;
}

bool toSockaddr(JNIEnv* env, jbyteArray address, jint port, sockaddr_storage* out) {
    std::memset(out, 0, sizeof(*out));
    jsize length = env->GetArrayLength(address);
    if (length == 4) {
        auto in = reinterpret_cast<sockaddr_in*>(out);
        in->sin_family = AF_INET;
        in->sin_port = htons(static_cast<uint16_t>(port));
        env->GetByteArrayRegion(address, 0, 4, reinterpret_cast<jbyte*>(&in->sin_addr));
        return true;
    }
    if (length == 16) {
        auto in6 = reinterpret_cast<sockaddr_in6*>(out);
        in6->sin6_family = AF_INET6;
        in6->sin6_port = htons(static_cast<uint16_t>(port));
        env->GetByteArrayRegion(address, 0, 16, reinterpret_cast<jbyte*>(&in6->sin6_addr));
        return true;
    }
    return false;
}

// "ip" for a sockaddr, and "ip/bits" when the port holds the netmask bits (assigned addresses, routes).
std::string ipText(const sockaddr_storage* sa, bool withBits) {
    char text[INET6_ADDRSTRLEN] = {0};
    int bits = 0;
    if (sa->ss_family == AF_INET) {
        auto in = reinterpret_cast<const sockaddr_in*>(sa);
        inet_ntop(AF_INET, &in->sin_addr, text, sizeof(text));
        bits = ntohs(in->sin_port);
    } else if (sa->ss_family == AF_INET6) {
        auto in6 = reinterpret_cast<const sockaddr_in6*>(sa);
        inet_ntop(AF_INET6, &in6->sin6_addr, text, sizeof(text));
        bits = ntohs(in6->sin6_port);
    } else {
        return "";
    }
    std::string out(text);
    if (withBits) out += "/" + std::to_string(bits);
    return out;
}

std::string oneLine(const char* text, size_t max) {
    std::string out(text, strnlen(text, max));
    for (char& c : out) if (c == '\n' || c == '\r') c = ' ';
    return out;
}

// The network configuration as "key=value" lines, parsed by ZerotierConfig.parse.
std::string configText(const ZT_VirtualNetworkConfig* c) {
    char hex[32];
    std::string out;
    snprintf(hex, sizeof(hex), "%016llx", static_cast<unsigned long long>(c->nwid));
    out += "nwid=" + std::string(hex) + "\n";
    snprintf(hex, sizeof(hex), "%012llx", static_cast<unsigned long long>(c->mac));
    out += "mac=" + std::string(hex) + "\n";
    out += "name=" + oneLine(c->name, sizeof(c->name)) + "\n";
    out += "status=" + std::to_string(c->status) + "\n";
    out += "type=" + std::to_string(c->type) + "\n";
    out += "mtu=" + std::to_string(c->mtu) + "\n";
    out += "broadcast=" + std::to_string(c->broadcastEnabled ? 1 : 0) + "\n";
    out += "revision=" + std::to_string(c->netconfRevision) + "\n";
    for (unsigned int i = 0; i < c->assignedAddressCount && i < ZT_MAX_ZT_ASSIGNED_ADDRESSES; i++) {
        std::string a = ipText(&c->assignedAddresses[i], true);
        if (!a.empty()) out += "addr=" + a + "\n";
    }
    for (unsigned int i = 0; i < c->routeCount && i < ZT_MAX_NETWORK_ROUTES; i++) {
        const ZT_VirtualNetworkRoute& r = c->routes[i];
        std::string target = ipText(&r.target, true);
        if (target.empty()) continue;
        out += "route=" + target + "," + ipText(&r.via, false) + "," + std::to_string(r.flags) + "," + std::to_string(r.metric) + "\n";
    }
    std::string domain = oneLine(c->dns.domain, sizeof(c->dns.domain));
    if (!domain.empty()) out += "dns.domain=" + domain + "\n";
    for (int i = 0; i < ZT_MAX_DNS_SERVERS; i++) {
        std::string s = ipText(&c->dns.server_addr[i], false);
        if (!s.empty() && s != "0.0.0.0" && s != "::") out += "dns.server=" + s + "\n";
    }
    out += "sso=" + std::to_string(c->ssoEnabled ? 1 : 0) + "\n";
    std::string url = oneLine(c->authenticationURL, sizeof(c->authenticationURL));
    if (!url.empty()) out += "authUrl=" + url + "\n";
    return out;
}

// --- Core callbacks ------------------------------------------------------------------------

void statePut(ZT_Node*, void* uptr, void* tptr, enum ZT_StateObjectType type, const uint64_t id[2], const void* data, int length) {
    JNIEnv* env = envOf(tptr);
    if (!env) return;
    Callbacks* cb = callbacksOf(uptr);
    jbyteArray array = length >= 0 ? bytes(env, data, length) : nullptr;
    env->CallVoidMethod(cb->target, cb->statePut, static_cast<jint>(type), static_cast<jlong>(id[0]), static_cast<jlong>(id[1]), array);
    failed(env, "statePut");
    if (array) env->DeleteLocalRef(array);
}

int stateGet(ZT_Node*, void* uptr, void* tptr, enum ZT_StateObjectType type, const uint64_t id[2], void* buffer, unsigned int capacity) {
    JNIEnv* env = envOf(tptr);
    if (!env) return -1;
    Callbacks* cb = callbacksOf(uptr);
    auto array = static_cast<jbyteArray>(env->CallObjectMethod(cb->target, cb->stateGet, static_cast<jint>(type), static_cast<jlong>(id[0]), static_cast<jlong>(id[1])));
    if (failed(env, "stateGet") || !array) return -1;
    jsize length = env->GetArrayLength(array);
    int result = -1;
    if (static_cast<unsigned int>(length) <= capacity) {
        env->GetByteArrayRegion(array, 0, length, static_cast<jbyte*>(buffer));
        result = length;
    }
    env->DeleteLocalRef(array);
    return result;
}

int wireSend(ZT_Node*, void* uptr, void* tptr, int64_t, const struct sockaddr_storage* address, const void* data, unsigned int length, unsigned int ttl) {
    JNIEnv* env = envOf(tptr);
    if (!env) return -1;
    Callbacks* cb = callbacksOf(uptr);
    int port = 0;
    jbyteArray where = addressBytes(env, address, &port);
    if (!where) return -1;
    jbyteArray packet = bytes(env, data, static_cast<int>(length));
    jboolean sent = env->CallBooleanMethod(cb->target, cb->wireSend, where, port, packet, static_cast<jint>(ttl));
    bool error = failed(env, "wireSend");
    env->DeleteLocalRef(where);
    env->DeleteLocalRef(packet);
    return (!error && sent) ? 0 : -1;
}

void frame(ZT_Node*, void* uptr, void* tptr, uint64_t nwid, void**, uint64_t sourceMac, uint64_t destMac, unsigned int etherType, unsigned int, const void* data, unsigned int length) {
    JNIEnv* env = envOf(tptr);
    if (!env) return;
    Callbacks* cb = callbacksOf(uptr);
    jbyteArray payload = bytes(env, data, static_cast<int>(length));
    env->CallVoidMethod(cb->target, cb->frame, static_cast<jlong>(nwid), static_cast<jlong>(sourceMac), static_cast<jlong>(destMac), static_cast<jint>(etherType), payload);
    failed(env, "frame");
    env->DeleteLocalRef(payload);
}

int networkConfig(ZT_Node*, void* uptr, void* tptr, uint64_t nwid, void**, enum ZT_VirtualNetworkConfigOperation op, const ZT_VirtualNetworkConfig* config) {
    JNIEnv* env = envOf(tptr);
    if (!env) return -1;
    Callbacks* cb = callbacksOf(uptr);
    jstring text = config ? env->NewStringUTF(configText(config).c_str()) : nullptr;
    jint result = env->CallIntMethod(cb->target, cb->networkConfig, static_cast<jlong>(nwid), static_cast<jint>(op), text);
    bool error = failed(env, "networkConfig");
    if (text) env->DeleteLocalRef(text);
    return error ? -1 : result;
}

void event(ZT_Node*, void* uptr, void* tptr, enum ZT_Event event, const void* meta) {
    JNIEnv* env = envOf(tptr);
    if (!env) return;
    Callbacks* cb = callbacksOf(uptr);
    jstring message = nullptr;
    if (event == ZT_EVENT_TRACE && meta) message = env->NewStringUTF(oneLine(static_cast<const char*>(meta), 1024).c_str());
    env->CallVoidMethod(cb->target, cb->event, static_cast<jint>(event), message);
    failed(env, "event");
    if (message) env->DeleteLocalRef(message);
}

// Next deadline, or the negative result code when the core failed for good.
jlong deadlineOr(ZT_ResultCode rc, int64_t deadline) {
    if (rc >= ZT_RESULT_FATAL_ERROR_OUT_OF_MEMORY && rc < ZT_RESULT_ERROR_NETWORK_NOT_FOUND) return -static_cast<jlong>(rc);
    return static_cast<jlong>(deadline);
}

} // namespace

extern "C" {

JNIEXPORT jint JNICALL JNI_OnLoad(JavaVM* vm, void*) {
    g_vm = vm;
    pthread_key_create(&g_detach, [](void*) { g_vm->DetachCurrentThread(); });
    return JNI_VERSION_1_6;
}

JNIEXPORT jlong JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_create(JNIEnv* env, jclass, jobject target, jlong now) {
    auto* handle = new Handle();
    Callbacks& cb = handle->callbacks;
    jclass type = env->GetObjectClass(target);
    cb.stateGet = env->GetMethodID(type, "stateGet", "(IJJ)[B");
    cb.statePut = env->GetMethodID(type, "statePut", "(IJJ[B)V");
    cb.wireSend = env->GetMethodID(type, "wireSend", "([BI[BI)Z");
    cb.frame = env->GetMethodID(type, "frame", "(JJJI[B)V");
    cb.networkConfig = env->GetMethodID(type, "networkConfig", "(JILjava/lang/String;)I");
    cb.event = env->GetMethodID(type, "event", "(ILjava/lang/String;)V");
    if (env->ExceptionCheck()) {
        delete handle;
        return 0; // NoSuchMethodError stays pending for the caller
    }
    cb.target = env->NewGlobalRef(target);

    ZT_Node_Callbacks callbacks = {};
    callbacks.version = 0;
    callbacks.statePutFunction = statePut;
    callbacks.stateGetFunction = stateGet;
    callbacks.wirePacketSendFunction = wireSend;
    callbacks.virtualNetworkFrameFunction = frame;
    callbacks.virtualNetworkConfigFunction = networkConfig;
    callbacks.eventCallback = event;
    ZT_Node_Config config = {};
    ZT_ResultCode rc = ZT_Node_new(&handle->node, &config, handle, env, &callbacks, now);
    if (rc != ZT_RESULT_OK || !handle->node) {
        env->DeleteGlobalRef(cb.target);
        delete handle;
        if (!env->ExceptionCheck()) {
            std::string message = "ZeroTier could not start (result " + std::to_string(rc) + ")";
            env->ThrowNew(env->FindClass("java/lang/IllegalStateException"), message.c_str());
        }
        return 0;
    }
    return reinterpret_cast<jlong>(handle);
}

JNIEXPORT void JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_delete(JNIEnv* env, jclass, jlong h) {
    Handle* handle = handleOf(h);
    if (!handle) return;
    ZT_Node_delete(handle->node);
    env->DeleteGlobalRef(handle->callbacks.target);
    delete handle;
}

JNIEXPORT jlong JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_address(JNIEnv*, jclass, jlong h) {
    return static_cast<jlong>(ZT_Node_address(handleOf(h)->node));
}

JNIEXPORT jint JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_join(JNIEnv* env, jclass, jlong h, jlong nwid) {
    return ZT_Node_join(handleOf(h)->node, static_cast<uint64_t>(nwid), nullptr, env);
}

JNIEXPORT jint JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_leave(JNIEnv* env, jclass, jlong h, jlong nwid) {
    return ZT_Node_leave(handleOf(h)->node, static_cast<uint64_t>(nwid), nullptr, env);
}

JNIEXPORT jint JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_orbit(JNIEnv* env, jclass, jlong h, jlong worldId, jlong seed) {
    return ZT_Node_orbit(handleOf(h)->node, env, static_cast<uint64_t>(worldId), static_cast<uint64_t>(seed));
}

JNIEXPORT jlong JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_processWirePacket(
        JNIEnv* env, jclass, jlong h, jlong now, jbyteArray address, jint port, jbyteArray data, jint length) {
    sockaddr_storage from;
    if (!toSockaddr(env, address, port, &from)) return 0;
    if (length < 0 || length > env->GetArrayLength(data)) return 0;
    jbyte* packet = env->GetByteArrayElements(data, nullptr);
    if (!packet) return 0; // OutOfMemoryError pending for the caller
    volatile int64_t deadline = 0;
    ZT_ResultCode rc = ZT_Node_processWirePacket(handleOf(h)->node, env, now, -1, &from, packet, static_cast<unsigned int>(length), &deadline);
    env->ReleaseByteArrayElements(data, packet, JNI_ABORT);
    return deadlineOr(rc, deadline);
}

JNIEXPORT jlong JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_processFrame(
        JNIEnv* env, jclass, jlong h, jlong now, jlong nwid, jlong sourceMac, jlong destMac, jint etherType,
        jbyteArray data, jint offset, jint length) {
    if (offset < 0 || length < 0 || length > env->GetArrayLength(data) - offset) return 0;
    jbyte* frame = env->GetByteArrayElements(data, nullptr);
    if (!frame) return 0; // OutOfMemoryError pending for the caller
    volatile int64_t deadline = 0;
    ZT_ResultCode rc = ZT_Node_processVirtualNetworkFrame(
            handleOf(h)->node, env, now, static_cast<uint64_t>(nwid), static_cast<uint64_t>(sourceMac), static_cast<uint64_t>(destMac),
            static_cast<unsigned int>(etherType), 0, frame + offset, static_cast<unsigned int>(length), &deadline);
    env->ReleaseByteArrayElements(data, frame, JNI_ABORT);
    return deadlineOr(rc, deadline);
}

JNIEXPORT jlong JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_backgroundTasks(JNIEnv* env, jclass, jlong h, jlong now) {
    volatile int64_t deadline = 0;
    ZT_ResultCode rc = ZT_Node_processBackgroundTasks(handleOf(h)->node, env, now, &deadline);
    return deadlineOr(rc, deadline);
}

JNIEXPORT jint JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_subscribe(JNIEnv* env, jclass, jlong h, jlong nwid, jlong mac, jlong adi) {
    return ZT_Node_multicastSubscribe(handleOf(h)->node, env, static_cast<uint64_t>(nwid), static_cast<uint64_t>(mac), static_cast<unsigned long>(adi));
}

JNIEXPORT jint JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_unsubscribe(JNIEnv*, jclass, jlong h, jlong nwid, jlong mac, jlong adi) {
    return ZT_Node_multicastUnsubscribe(handleOf(h)->node, static_cast<uint64_t>(nwid), static_cast<uint64_t>(mac), static_cast<unsigned long>(adi));
}

JNIEXPORT void JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_addLocalAddress(JNIEnv* env, jclass, jlong h, jbyteArray address, jint port) {
    sockaddr_storage local;
    if (toSockaddr(env, address, port, &local)) ZT_Node_addLocalInterfaceAddress(handleOf(h)->node, &local);
}

JNIEXPORT void JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_clearLocalAddresses(JNIEnv*, jclass, jlong h) {
    ZT_Node_clearLocalInterfaceAddresses(handleOf(h)->node);
}

JNIEXPORT jboolean JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_online(JNIEnv*, jclass, jlong h) {
    ZT_NodeStatus status = {};
    ZT_Node_status(handleOf(h)->node, &status);
    return status.online ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT jstring JNICALL
Java_com_pathfinder_vpn_tunnel_zerotier_ZerotierNative_version(JNIEnv* env, jclass) {
    int major = 0, minor = 0, revision = 0;
    ZT_version(&major, &minor, &revision);
    std::string text = std::to_string(major) + "." + std::to_string(minor) + "." + std::to_string(revision);
    return env->NewStringUTF(text.c_str());
}

} // extern "C"
