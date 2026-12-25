package com.bakicode.antiespfreecam.command;

import com.bakicode.antiespfreecam.AntiESPFreecam;
import com.bakicode.antiespfreecam.bridge.PacketEventsGuard;
import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.config.MessageService;
import com.bakicode.antiespfreecam.esp.AdaptiveMsptThrottle;
import com.bakicode.antiespfreecam.esp.OcclusionEngine;
import com.bakicode.antiespfreecam.esp.VisibilityTracker;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.plugin.PluginManager;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Administration and diagnostics command handler for {@code /vfesp}.
 *
 * <p>Supports {@code /vfesp status | doctor | stats | reload | toggle <world>} with full
 * tab-completion and bilingual ({@code en}/{@code vi}) {@code &#RRGGBB} messages.</p>
 */
public final class VfespCommand implements CommandExecutor, TabCompleter {

    private static final List<String> SUBCOMMANDS = List.of("status", "doctor", "stats", "reload", "toggle");

    private final AntiESPFreecam plugin;

    public VfespCommand(AntiESPFreecam plugin) {
        this.plugin = plugin;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        CheatConfig cfg = plugin.getCheatConfig();
        String lang = cfg.getLanguage();

        if (!sender.hasPermission("vfesp.admin") && !sender.hasPermission("antiespfreecam.admin")) {
            sender.sendMessage(MessageService.component(lang, "no_permission"));
            return true;
        }

        if (args.length == 0) {
            sendStatus(sender, cfg);
            return true;
        }

        String sub = args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "status" -> sendStatus(sender, cfg);
            case "stats" -> sendStats(sender, cfg);
            case "doctor" -> sendDoctor(sender, cfg);
            case "reload" -> handleReload(sender);
            case "toggle" -> handleToggle(sender, args, cfg);
            default -> sender.sendMessage(MessageService.component(lang, "usage"));
        }
        return true;
    }

    private void sendStatus(CommandSender sender, CheatConfig cfg) {
        String lang = cfg.getLanguage();
        VisibilityTracker tracker = plugin.getTracker();
        OcclusionEngine occlusion = tracker.getOcclusion();
        AdaptiveMsptThrottle throttle = tracker.getMsptThrottle();
        PacketEventsGuard pe = plugin.getPacketEventsGuard();

        int hiddenCount = Math.max(tracker.getHiddenEntityPairCount(), plugin.getRehydrationHandler().getTotalHiddenCount());
        String version = plugin.getPluginMeta().getVersion();

        sender.sendMessage(MessageService.component(lang, "status_header", "version", version));
        sender.sendMessage(MessageService.component(lang, "status_engines",
                "esp", formatToggle(cfg.isEspEnabled()),
                "freecam", formatToggle(cfg.isFreecamEnabled()),
                "spoof", formatToggle(cfg.isMetadataSpoofEnabled())));
        sender.sendMessage(MessageService.component(lang, "status_pe",
                "pe_state", pe.isReady() ? "&#4ADE80READY" : "&#F87171UNAVAILABLE",
                "pe_version", pe.getVersionString(),
                "pe_server", pe.getServerVersionName(),
                "listeners", pe.getRegisteredListenerCount()));
        sender.sendMessage(MessageService.component(lang, "status_culling",
                "hidden", hiddenCount,
                "observers", tracker.getObserverCount(),
                "tracked", tracker.getTrackedEntityCount()));
        sender.sendMessage(MessageService.component(lang, "status_perf",
                "raycasts_sec", formatDecimal(occlusion.getRaycastsPerSecond(), 1),
                "avg_us", formatDecimal(occlusion.getAverageScanLatencyMicros(), 1),
                "throttle", formatThrottleState(throttle.getState()),
                "interval", throttle.getCurrentIntervalTicks(),
                "mspt", formatDecimal(throttle.getLastObservedMspt(), 1)));
    }

    private void sendStats(CommandSender sender, CheatConfig cfg) {
        String lang = cfg.getLanguage();
        VisibilityTracker tracker = plugin.getTracker();
        OcclusionEngine occlusion = tracker.getOcclusion();
        AdaptiveMsptThrottle throttle = tracker.getMsptThrottle();
        int hiddenCount = Math.max(tracker.getHiddenEntityPairCount(), plugin.getRehydrationHandler().getTotalHiddenCount());
        int activeCombat = tracker.getCombatTracker().getActiveCount(
                tracker.getCurrentServerTick(), cfg.getCombatGraceTicks());

        sender.sendMessage(MessageService.component(lang, "stats_header"));
        sender.sendMessage(MessageService.component(lang, "stats_cache",
                "chunks", occlusion.getCachedChunkCount(),
                "sections", occlusion.getCachedSectionCount(),
                "dirty", occlusion.getDirtySectionCount()));
        sender.sendMessage(MessageService.component(lang, "stats_rays",
                "total_rays", occlusion.getTotalRaycasts(),
                "raycasts_sec", formatDecimal(occlusion.getRaycastsPerSecond(), 1),
                "avg_us", formatDecimal(occlusion.getAverageScanLatencyMicros(), 1),
                "total_scans", occlusion.getTotalScans()));
        sender.sendMessage(MessageService.component(lang, "stats_cull",
                "hidden", hiddenCount,
                "combat", activeCombat,
                "min_dist", formatDecimal(cfg.getMinHideDistance(), 1)));
        sender.sendMessage(MessageService.component(lang, "stats_throttle",
                "throttle", formatThrottleState(throttle.getState()),
                "interval", throttle.getCurrentIntervalTicks(),
                "mspt", formatDecimal(throttle.getLastObservedMspt(), 1),
                "priority", throttle.isPlayerPriorityMode() ? "PLAYERS_ONLY" : "ALL"));
    }

    private void sendDoctor(CommandSender sender, CheatConfig cfg) {
        String lang = cfg.getLanguage();
        PacketEventsGuard pe = plugin.getPacketEventsGuard();
        PluginManager pm = Bukkit.getPluginManager();
        Set<String> blocked = cfg.getBlockedWorlds();
        String worldsText = blocked.isEmpty() ? "none" : String.join(", ", blocked);

        sender.sendMessage(MessageService.component(lang, "doctor_header"));
        sender.sendMessage(MessageService.component(lang, "doctor_pe",
                "status", pe.isReady() ? "&#4ADE80OK" : "&#F87171NOT_INITIALIZED",
                "pe_version", pe.getVersionString(),
                "listeners", pe.getRegisteredListenerCount()));
        sender.sendMessage(MessageService.component(lang, "doctor_hooks",
                "vniac", pluginState(pm, "VNIAC"),
                "antixag", pluginState(pm, "AntiXag"),
                "floodgate", pluginState(pm, "floodgate"),
                "viaversion", pluginState(pm, "ViaVersion")));
        sender.sendMessage(MessageService.component(lang, "doctor_safety",
                "min_dist", formatDecimal(cfg.getMinHideDistance(), 1),
                "grace", cfg.getCombatGraceTicks(),
                "peek", cfg.getPeekLeadMs()));
        sender.sendMessage(MessageService.component(lang, "doctor_worlds",
                "worlds", worldsText));
    }

    private void handleReload(CommandSender sender) {
        CheatConfig updated = plugin.reload();
        sender.sendMessage(MessageService.component(updated.getLanguage(), "reloaded",
                "esp", updated.isEspEnabled(),
                "freecam", updated.isFreecamEnabled(),
                "spoof", updated.isMetadataSpoofEnabled(),
                "lang", updated.getLanguage()));
    }

    private void handleToggle(CommandSender sender, String[] args, CheatConfig cfg) {
        String lang = cfg.getLanguage();
        if (args.length < 2) {
            sender.sendMessage(MessageService.component(lang, "usage"));
            return;
        }
        String worldName = args[1];
        World world = Bukkit.getWorld(worldName);
        if (world == null) {
            sender.sendMessage(MessageService.component(lang, "world_not_found", "world", worldName));
            return;
        }
        boolean nowDisabled = plugin.toggleWorld(world.getName());
        if (nowDisabled) {
            sender.sendMessage(MessageService.component(lang, "world_disabled", "world", world.getName()));
        } else {
            sender.sendMessage(MessageService.component(lang, "world_enabled", "world", world.getName()));
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (!sender.hasPermission("vfesp.admin") && !sender.hasPermission("antiespfreecam.admin")) {
            return List.of();
        }
        if (args.length == 1) {
            String prefix = args[0].toLowerCase(Locale.ROOT);
            List<String> matches = new ArrayList<>();
            for (String sub : SUBCOMMANDS) {
                if (sub.startsWith(prefix)) {
                    matches.add(sub);
                }
            }
            return matches;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("toggle")) {
            String prefix = args[1].toLowerCase(Locale.ROOT);
            List<String> worlds = new ArrayList<>();
            for (World world : Bukkit.getWorlds()) {
                if (world.getName().toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    worlds.add(world.getName());
                }
            }
            return worlds;
        }
        return List.of();
    }

    private static String pluginState(PluginManager pm, String name) {
        return pm.isPluginEnabled(name) ? "ACTIVE" : "absent";
    }

    private static String formatToggle(boolean enabled) {
        return enabled ? "&#4ADE80ON" : "&#F87171OFF";
    }

    private static String formatThrottleState(AdaptiveMsptThrottle.State state) {
        return switch (state) {
            case NORMAL -> "&#4ADE80NORMAL";
            case ELEVATED -> "&#FBBF24ELEVATED";
            case CRITICAL -> "&#F87171CRITICAL";
        };
    }

    private static String formatDecimal(double value, int decimals) {
        return String.format(Locale.ROOT, "%." + decimals + "f", value);
    }
}
