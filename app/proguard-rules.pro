# Keep AIDL, daemon, and UserService entrypoints
-keep class com.syp.hotspottiles.HotspotDaemon { *; }
-keep class com.syp.hotspottiles.HotspotUserService { *; }
-keep class com.syp.hotspottiles.IHotspotService** { *; }

