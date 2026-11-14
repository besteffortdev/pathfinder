# libgojni.so finds the gobind classes by name (go.Seq, the generated bindings and the
# interfaces the app implements for Go).
-keep class go.** { *; }
-keep class com.example.pathfinder_vpn.tunnel.golib.** { *; }
