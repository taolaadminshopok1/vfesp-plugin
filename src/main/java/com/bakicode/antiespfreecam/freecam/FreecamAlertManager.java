package com.bakicode.antiespfreecam.freecam;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.config.MessageService;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/**
 * Manages Anti-Freecam violation levels (VL), time decay, throttled staff alerts,
 * and optional VL-threshold kicking.
 */
public final class FreecamAlertManager {

    public interface AlertDispatcher {
        void dispatchAlert(String language, String playerName, String checkName, String detail, int vl);
        void dispatchKick(UUID playerId, String language, String checkName);
    }

    public record FlagResult(int currentVl, boolean alerted, boolean kicked) { }

    private final AtomicReference<CheatConfig> configRef;
    private final AlertDispatcher dispatcher;
    private final LongSupplier clockMillis;
    private final ConcurrentHashMap<UUID, ViolationState> states = new ConcurrentHashMap<>();

    public FreecamAlertManager(Plugin plugin, AtomicReference<CheatConfig> configRef) {
        this(configRef, createBukkitDispatcher(plugin), System::currentTimeMillis);
    }

    /** Visible for testing with custom dispatcher and deterministic clock. */
    public FreecamAlertManager(AtomicReference<CheatConfig> configRef,
                               AlertDispatcher dispatcher,
                               LongSupplier clockMillis) {
        this.configRef = configRef;
        this.dispatcher = dispatcher;
        this.clockMillis = clockMillis;
    }

    public FlagResult recordViolation(UUID playerId, String playerName, String checkName, String detail, CheatConfig cfg) {
        if (playerId == null || cfg == null || !cfg.isFlagOnViolation()) {
            return new FlagResult(0, false, false);
        }
        long now = clockMillis.getAsLong();
        long decayMillis = cfg.getViolationDecaySeconds() * 1000L;
        long cooldownMillis = cfg.getAlertCooldownMillis();

        ViolationState state = states.computeIfAbsent(playerId, ignored -> new ViolationState(now));
        int vl;
        boolean shouldAlert = false;
        boolean shouldKick = false;

        synchronized (state) {
            if (now - state.lastViolationMillis >= decayMillis) {
                state.vl = 0;
            }
            state.lastViolationMillis = now;
            state.vl++;
            vl = state.vl;

            if (cfg.isAlertStaff()
                    && vl >= cfg.getViolationThreshold()
                    && (now - state.lastAlertMillis >= cooldownMillis)) {
                state.lastAlertMillis = now;
                shouldAlert = true;
            }

            if (cfg.isKickEnabled() && vl >= cfg.getKickVlThreshold()) {
                state.vl = 0;
                shouldKick = true;
            }
        }

        String lang = cfg.getLanguage();
        if (shouldAlert && dispatcher != null) {
            dispatcher.dispatchAlert(lang, playerName, checkName, detail, vl);
        }
        if (shouldKick && dispatcher != null) {
            dispatcher.dispatchKick(playerId, lang, checkName);
        }
        return new FlagResult(vl, shouldAlert, shouldKick);
    }

    public int getViolationCount(UUID playerId) {
        ViolationState state = states.get(playerId);
        if (state == null) {
            return 0;
        }
        synchronized (state) {
            return state.vl;
        }
    }

    public void clear(UUID playerId) {
        if (playerId != null) {
            states.remove(playerId);
        }
    }

    public void pruneStale() {
        long cutoff = clockMillis.getAsLong() - (configRef.get().getViolationDecaySeconds() * 2000L);
        states.entrySet().removeIf(entry -> {
            synchronized (entry.getValue()) {
                return entry.getValue().lastViolationMillis < cutoff;
            }
        });
    }

    private static AlertDispatcher createBukkitDispatcher(Plugin plugin) {
        return new AlertDispatcher() {
            @Override
            public void dispatchAlert(String language, String playerName, String checkName, String detail, int vl) {
                Component msg = MessageService.component(language, "freecam_alert",
                        "player", playerName,
                        "check", checkName,
                        "detail", detail,
                        "vl", vl);
                String plain = MessageService.plain(language, "freecam_alert",
                        "player", playerName,
                        "check", checkName,
                        "detail", detail,
                        "vl", vl);
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    for (Player staff : plugin.getServer().getOnlinePlayers()) {
                        if (staff.hasPermission("vfesp.alerts") || staff.hasPermission("antiespfreecam.alerts")) {
                            staff.sendMessage(msg);
                        }
                    }
                    plugin.getLogger().warning(plain);
                });
            }

            @Override
            public void dispatchKick(UUID playerId, String language, String checkName) {
                Component reason = MessageService.component(language, "freecam_kick", "check", checkName);
                plugin.getServer().getScheduler().runTask(plugin, () -> {
                    Player target = Bukkit.getPlayer(playerId);
                    if (target != null && target.isOnline()) {
                        target.kick(reason);
                    }
                });
            }
        };
    }

    private static final class ViolationState {
        int vl;
        long lastViolationMillis;
        long lastAlertMillis;

        ViolationState(long now) {
            this.lastViolationMillis = now;
            this.lastAlertMillis = Long.MIN_VALUE / 2L;
        }
    }
}
