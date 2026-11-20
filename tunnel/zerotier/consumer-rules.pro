# zerotier_jni.cpp calls these by name.
-keep class com.example.pathfinder_vpn.tunnel.zerotier.ZerotierNative { *; }
-keep interface com.example.pathfinder_vpn.tunnel.zerotier.ZerotierNative$Callbacks { *; }
-keep class * implements com.example.pathfinder_vpn.tunnel.zerotier.ZerotierNative$Callbacks { *; }
