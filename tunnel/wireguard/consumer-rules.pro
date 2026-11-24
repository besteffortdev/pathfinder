# libgojni.so binds to these by name (tunnel/golib/src/main/go/wireguard_jni.c).
-keepclasseswithmembernames class com.pathfinder.vpn.tunnel.wireguard.WgNative {
    native <methods>;
}
