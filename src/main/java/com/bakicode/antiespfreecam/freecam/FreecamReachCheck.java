package com.bakicode.antiespfreecam.freecam;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.esp.VisibilityTracker;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * [FIX / THREAD-SAFETY] Kiểm tra tầm tương tác Freecam hoàn toàn trên Netty thread mà KHÔNG
 * gọi bất kỳ Bukkit API nào.
 *
 * <p>Cải tiến so với bản gốc:</p>
 * <ul>
 *   <li>Đo khoảng cách ngắn nhất tới <b>AABB của block</b> {@code [x, x+1] x [y, y+1] x [z, z+1]}
 *       thay vì tâm block (loại bỏ false positive khi đứng sát góc/cạnh block).</li>
 *   <li>Dùng {@code blockReach / entityReach} đã đọc sẵn từ Attribute 1.20.5+/1.21 +
 *       {@code reachTolerance} bù lag nhẹ.</li>
 *   <li>Giảm vi phạm theo thời gian ({@code violationDecaySeconds}) và gửi cảnh báo staff trên
 *       Main Thread thay vì gọi {@code staff.sendMessage()} từ Netty.</li>
 * </ul>
 */
public final class FreecamReachCheck {

    private final Plugin plugin;
    private final AtomicReference<CheatConfig> configRef;
    private final ConcurrentHashMap<UUID, ViolationBucket> violations = new ConcurrentHashMap<>();

    public FreecamReachCheck(Plugin plugin, AtomicReference<CheatConfig> configRef) {
        this.plugin = plugin;
        this.configRef = configRef;
    }

    public boolean checkBlock(VisibilityTracker.ObserverState observer, int blockX, int blockY, int blockZ) {
        CheatConfig cfg = configRef.get();
        if (!cfg.isFreecamEnabled() || observer == null || observer.exempt) {
            return true;
        }

        // [FIX] Khoảng cách ngắn nhất từ mắt server tới hộp 1x1x1 của block.
        double distance = distanceToAabb(
                observer.eyeX, observer.eyeY, observer.eyeZ,
                blockX, blockY, blockZ,
                blockX + 1.0D, blockY + 1.0D, blockZ + 1.0D);
        double maxReach = observer.blockReach + cfg.getReachTolerance();

        if (distance <= maxReach) {
            return true;
        }
        flag(observer.uuid, observer.name, "Freecam Reach (block)", distance, maxReach, cfg);
        return !cfg.isCancelOutOfReach();
    }

    public boolean checkEntity(VisibilityTracker.ObserverState observer, VisibilityTracker.EntityState target) {
        CheatConfig cfg = configRef.get();
        if (!cfg.isFreecamEnabled() || observer == null || target == null || observer.exempt) {
            return true;
        }
        if (!observer.worldId.equals(target.worldId)) {
            flag(observer.uuid, observer.name, "Freecam Reach (cross-world)", Double.POSITIVE_INFINITY, 0.0D, cfg);
            return !cfg.isCancelOutOfReach();
        }

        double distance = distanceToAabb(
                observer.eyeX, observer.eyeY, observer.eyeZ,
                target.minX, target.minY, target.minZ,
                target.maxX, target.maxY, target.maxZ);
        double maxReach = observer.entityReach + cfg.getReachTolerance();

        if (distance <= maxReach) {
            return true;
        }
        flag(observer.uuid, observer.name, "Freecam Reach (entity)", distance, maxReach, cfg);
        return !cfg.isCancelOutOfReach();
    }

    public static double distanceToAabb(double x, double y, double z,
                                        double minX, double minY, double minZ,
                                        double maxX, double maxY, double maxZ) {
        double dx = Math.max(Math.max(minX - x, 0.0D), x - maxX);
        double dy = Math.max(Math.max(minY - y, 0.0D), y - maxY);
        double dz = Math.max(Math.max(minZ - z, 0.0D), z - maxZ);
        return Math.sqrt((dx * dx) + (dy * dy) + (dz * dz));
    }

    public void flag(UUID uuid, String playerName, String type,
                     double distance, double maxReach, CheatConfig cfg) {
        if (!cfg.isFlagOnViolation()) {
            return;
        }
        long now = System.currentTimeMillis();
        long decayMillis = cfg.getViolationDecaySeconds() * 1000L;
        ViolationBucket bucket = violations.computeIfAbsent(uuid, ignored -> new ViolationBucket(now));

        int count;
        synchronized (bucket) {
            if (now - bucket.lastViolationMillis >= decayMillis) {
                bucket.count = 0;
            }
            bucket.lastViolationMillis = now;
            bucket.count++;
            count = bucket.count;
            if (count >= cfg.getViolationThreshold()) {
                bucket.count = 0;
            } else {
                return;
            }
        }

        if (cfg.isAlertStaff()) {
            String message = String.format(
                    "[AntiESPFreecam] %s triggered %s (distance %.2f > max %.2f, x%d)",
                    playerName, type, distance, maxReach, count);
            // [THREAD-SAFETY] Luôn chuyển tác vụ sendMessage() về Main Thread.
            plugin.getServer().getScheduler().runTask(plugin, () -> {
                for (Player staff : plugin.getServer().getOnlinePlayers()) {
                    if (staff.hasPermission("antiespfreecam.alerts")) {
                        staff.sendMessage(message);
                    }
                }
                plugin.getLogger().warning(message);
            });
        }
    }

    public int getViolationCount(UUID uuid) {
        ViolationBucket bucket = violations.get(uuid);
        if (bucket == null) {
            return 0;
        }
        synchronized (bucket) {
            return bucket.count;
        }
    }

    public void clearViolations(UUID uuid) {
        violations.remove(uuid);
    }

    public void pruneStale() {
        long cutoff = System.currentTimeMillis() - (configRef.get().getViolationDecaySeconds() * 2000L);
        violations.entrySet().removeIf(e -> {
            synchronized (e.getValue()) {
                return e.getValue().lastViolationMillis < cutoff;
            }
        });
    }

    private static final class ViolationBucket {
        int count;
        long lastViolationMillis;

        ViolationBucket(long now) {
            this.lastViolationMillis = now;
        }
    }
}
