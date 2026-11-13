# jni.c finds the binding classes and their members by name.
-keep class org.infradead.libopenconnect.** { *; }
# jni_sso.c calls the SSO callback by name and finds its natives by class name.
-keepclassmembers class * extends org.infradead.libopenconnect.LibOpenConnect {
    int onOpenWebview(java.lang.String, boolean);
}
-keep class com.example.pathfinder_vpn.tunnel.openconnect.SsoBridge { native <methods>; }
