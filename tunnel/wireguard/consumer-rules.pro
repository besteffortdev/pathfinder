# libwg-go.so binds to these by name (src/main/go/jni.c).
-keepclasseswithmembernames class com.example.pathfinder_vpn.tunnel.wireguard.WgNative {
    native <methods>;
}
