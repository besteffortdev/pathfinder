// SPDX-License-Identifier: GPL-2.0-or-later
//
// JNI entry points of WgNative.kt (static methods of the Kotlin object), forwarding to wireguard.go.

#include <jni.h>
#include <stdlib.h>
#include <string.h>

struct go_string { const char *str; ptrdiff_t n; };

extern int wgTurnOn(int fd, int mtu, struct go_string settings);
extern void wgTurnOff(int handle);
extern int wgGetSocketV4(int handle);
extern int wgGetSocketV6(int handle);
extern char *wgGetConfig(int handle);
extern char *wgGeneratePrivateKey(void);
extern char *wgPublicKey(struct go_string private_key);

static jstring take_string(JNIEnv *env, char *value)
{
	if (!value)
		return NULL;
	jstring result = (*env)->NewStringUTF(env, value);
	// The configuration and keys are secret: wipe them before freeing.
	memset(value, 0, strlen(value));
	free(value);
	return result;
}

JNIEXPORT jint JNICALL Java_com_pathfinder_vpn_tunnel_wireguard_WgNative_wgTurnOn(JNIEnv *env, jclass c, jint fd, jint mtu, jstring settings)
{
	const char *chars = (*env)->GetStringUTFChars(env, settings, 0);
	if (!chars)
		return -1; // OutOfMemoryError pending
	size_t length = (size_t)(*env)->GetStringUTFLength(env, settings);
	int handle = wgTurnOn(fd, mtu, (struct go_string){ .str = chars, .n = length });
	(*env)->ReleaseStringUTFChars(env, settings, chars);
	return handle;
}

JNIEXPORT void JNICALL Java_com_pathfinder_vpn_tunnel_wireguard_WgNative_wgTurnOff(JNIEnv *env, jclass c, jint handle)
{
	wgTurnOff(handle);
}

JNIEXPORT jint JNICALL Java_com_pathfinder_vpn_tunnel_wireguard_WgNative_wgGetSocketV4(JNIEnv *env, jclass c, jint handle)
{
	return wgGetSocketV4(handle);
}

JNIEXPORT jint JNICALL Java_com_pathfinder_vpn_tunnel_wireguard_WgNative_wgGetSocketV6(JNIEnv *env, jclass c, jint handle)
{
	return wgGetSocketV6(handle);
}

JNIEXPORT jstring JNICALL Java_com_pathfinder_vpn_tunnel_wireguard_WgNative_wgGetConfig(JNIEnv *env, jclass c, jint handle)
{
	return take_string(env, wgGetConfig(handle));
}

JNIEXPORT jstring JNICALL Java_com_pathfinder_vpn_tunnel_wireguard_WgNative_wgGeneratePrivateKey(JNIEnv *env, jclass c)
{
	return take_string(env, wgGeneratePrivateKey());
}

JNIEXPORT jstring JNICALL Java_com_pathfinder_vpn_tunnel_wireguard_WgNative_wgPublicKey(JNIEnv *env, jclass c, jstring private_key)
{
	const char *chars = (*env)->GetStringUTFChars(env, private_key, 0);
	if (!chars)
		return NULL;
	size_t length = (size_t)(*env)->GetStringUTFLength(env, private_key);
	jstring result = take_string(env, wgPublicKey((struct go_string){ .str = chars, .n = length }));
	(*env)->ReleaseStringUTFChars(env, private_key, chars);
	return result;
}
