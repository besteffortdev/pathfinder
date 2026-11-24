# zerotier_jni.cpp calls these by name.
-keep class com.pathfinder.vpn.tunnel.zerotier.ZerotierNative { *; }
-keep interface com.pathfinder.vpn.tunnel.zerotier.ZerotierNative$Callbacks { *; }
-keep class * implements com.pathfinder.vpn.tunnel.zerotier.ZerotierNative$Callbacks { *; }
