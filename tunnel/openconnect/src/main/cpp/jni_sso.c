/*
 * Pathfinder VPN: OpenConnect's JNI binding plus web sign-in (SSO).
 *
 * The upstream binding (jni.c, compiled unchanged through this include) has no SSO callbacks.
 * These additions let SslVpnEngine show the sign-in page in a WebView (AnyConnect SAML,
 * GlobalProtect SAML) or an external browser (AnyConnect "external browser" mode), and hand each
 * loaded page back to the library. Everything runs on the session thread that owns the context,
 * like the rest of the binding.
 *
 * SPDX-License-Identifier: LGPL-2.1-only (as jni.c)
 */
#include "jni.c"

/* Java_<class>_<method> for com.example.pathfinder_vpn.tunnel.openconnect.SsoBridge */
#define SSO_JNI(name) Java_com_example_pathfinder_1vpn_tunnel_openconnect_SsoBridge_##name

/* Calls Client.onOpenWebview(uri, external) on the object that owns the context. */
static int open_page_cb(struct openconnect_info *vpninfo, const char *uri, void *privdata, jboolean external)
{
	struct libctx *ctx = privdata;
	jstring juri;
	jmethodID mid;
	int ret = -EINVAL;

	if ((*ctx->jenv)->PushLocalFrame(ctx->jenv, 16) < 0)
		return -ENOMEM;

	juri = dup_to_jstring(ctx->jenv, uri);
	if (uri && !juri)
		goto out;

	mid = get_obj_mid(ctx, ctx->jobj, "onOpenWebview", "(Ljava/lang/String;Z)I");
	if (mid)
		ret = (*ctx->jenv)->CallIntMethod(ctx->jenv, ctx->jobj, mid, juri, external);
	if ((*ctx->jenv)->ExceptionCheck(ctx->jenv)) {
		(*ctx->jenv)->ExceptionClear(ctx->jenv);
		ret = -EIO;
	}
out:
	(*ctx->jenv)->PopLocalFrame(ctx->jenv, NULL);
	return ret;
}

static int open_webview_cb(struct openconnect_info *vpninfo, const char *uri, void *privdata)
{
	return open_page_cb(vpninfo, uri, privdata, JNI_FALSE);
}

static int open_browser_cb(struct openconnect_info *vpninfo, const char *uri, void *privdata)
{
	return open_page_cb(vpninfo, uri, privdata, JNI_TRUE);
}

JNIEXPORT void JNICALL SSO_JNI(enable)(JNIEnv *jenv, jclass jcls, jobject jlib)
{
	struct libctx *ctx = getctx(jenv, jlib);

	if (!ctx)
		return;
	openconnect_set_webview_callback(ctx->vpninfo, open_webview_cb);
	openconnect_set_external_browser_callback(ctx->vpninfo, open_browser_cb);
}

/*
 * A flat Java array of name, value, name, value... as the NULL-terminated C array OpenConnect
 * wants. [raw] keeps what GetStringUTFChars returned, so exactly that is released.
 */
struct pairs {
	const char **out;
	const char **raw;
	jstring *jstrs;
	int len;
};

static int pairs_from(JNIEnv *jenv, jobjectArray jarr, struct pairs *p)
{
	int len = jarr ? (*jenv)->GetArrayLength(jenv, jarr) : 0;
	int i;

	p->len = 0;
	p->out = calloc(len + 1, sizeof(char *));
	p->raw = calloc(len + 1, sizeof(char *));
	p->jstrs = calloc(len + 1, sizeof(jstring));
	if (!p->out || !p->raw || !p->jstrs)
		return -ENOMEM;
	for (i = 0; i < len; i++) {
		p->jstrs[i] = (*jenv)->GetObjectArrayElement(jenv, jarr, i);
		p->len = i + 1;
		if (get_cstring(jenv, p->jstrs[i], &p->raw[i]))
			return -ENOMEM;
		p->out[i] = p->raw[i] ? p->raw[i] : "";
	}
	return 0;
}

static void release_pairs(JNIEnv *jenv, struct pairs *p)
{
	int i;

	for (i = 0; i < p->len; i++) {
		release_cstring(jenv, p->jstrs[i], p->raw[i]);
		if (p->jstrs[i])
			(*jenv)->DeleteLocalRef(jenv, p->jstrs[i]);
	}
	free(p->out);
	free(p->raw);
	free(p->jstrs);
}

/*
 * One page of the sign-in loaded. Returns 0 when OpenConnect has what it needs, -EAGAIN to keep
 * going, another negative errno when the sign-in failed.
 */
JNIEXPORT jint JNICALL SSO_JNI(loadChanged)(JNIEnv *jenv, jclass jcls, jobject jlib, jstring juri,
					   jobjectArray jcookies, jobjectArray jheaders)
{
	struct libctx *ctx = getctx(jenv, jlib);
	struct oc_webview_result result;
	struct pairs cookies = { 0 }, headers = { 0 };
	const char *uri = NULL;
	int ret;

	if (!ctx)
		return -EINVAL;
	if (get_cstring(jenv, juri, &uri))
		return -ENOMEM;

	if (pairs_from(jenv, jcookies, &cookies) || pairs_from(jenv, jheaders, &headers)) {
		ret = -ENOMEM;
	} else {
		result.uri = uri;
		result.cookies = cookies.out;
		result.headers = headers.out;
		ret = openconnect_webview_load_changed(ctx->vpninfo, &result);
	}

	release_pairs(jenv, &cookies);
	release_pairs(jenv, &headers);
	release_cstring(jenv, juri, uri);
	return ret;
}
