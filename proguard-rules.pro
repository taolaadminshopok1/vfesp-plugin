# ProGuard rules for AntiESPFreecam v2.0.0 (Paper/Purpur 1.21.x + PacketEvents 2.x, Java 21)

-dontoptimize
-dontpreverify
-keepattributes Signature,InnerClasses,EnclosingMethod,Exceptions,LineNumberTable,SourceFile,*Annotation*

# Preserve main Bukkit plugin entrypoint
-keep public class com.bakicode.antiespfreecam.AntiESPFreecam {
    public <init>();
    public void onEnable();
    public void onDisable();
    public *;
}

# Preserve Bukkit/Paper @EventHandler methods
-keepclassmembers class com.bakicode.antiespfreecam.** {
    @org.bukkit.event.EventHandler <methods>;
}

# Preserve CommandExecutor and TabCompleter implementations
-keep class com.bakicode.antiespfreecam.command.** {
    public *;
}

# Preserve PacketEvents 2.x PacketListener implementations
-keep class * implements com.github.retrooper.packetevents.event.PacketListener {
    public *;
}

# Preserve fields looked up reflectively via MethodHandles.Lookup.findVarHandle
-keepclassmembers class com.bakicode.antiespfreecam.esp.WorldBlockCache$BlockSection {
    private byte[] blocks;
    private byte uniformOpacity;
    private long lastAccessMillis;
}
-keepclassmembers class com.bakicode.antiespfreecam.esp.WorldBlockCache$WorldTable {
    private com.bakicode.antiespfreecam.esp.WorldBlockCache$ChunkTable table;
}

# Preserve enums used in config, state machines, and diagnostics
-keepclassmembers enum com.bakicode.antiespfreecam.** {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}

# Do not warn on provided server/protocol library dependencies
-dontwarn org.bukkit.**
-dontwarn io.papermc.**
-dontwarn com.destroystokyo.paper.**
-dontwarn net.kyori.**
-dontwarn com.github.retrooper.packetevents.**
-dontwarn io.github.retrooper.packetevents.**
-dontwarn org.jetbrains.annotations.**
-dontwarn org.jspecify.**
