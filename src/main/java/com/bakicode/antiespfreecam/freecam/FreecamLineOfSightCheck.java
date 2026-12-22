package com.bakicode.antiespfreecam.freecam;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.esp.OcclusionEngine;
import com.bakicode.antiespfreecam.esp.VisibilityTracker;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * [FIX / THREAD-SAFETY] Kiểm tra Freecam Ghost-Phasing hoàn toàn an toàn trên Netty thread.
 *
 * <p>Các lỗi nghiêm trọng đã vá so với bản gốc:</p>
 * <ul>
 *   <li><b>Xóa bỏ {@code world.getBlockAt()} trên Netty thread</b> (gây AsyncCatcher crash và lag
 *       chết server): chuyển sang đọc chung snapshot section bất biến của {@link OcclusionEngine}.</li>
 *   <li><b>Sửa race condition {@code HashMap<UUID, AtomicInteger>}</b> thành
 *       {@link ConcurrentHashMap} có cơ chế decay theo thời gian.</li>
 *   <li>Thống nhất quy tắc khối đặc với {@link OcclusionEngine} (sửa lỗi GLASS, IRON_BARS, BARRIER).</li>
 *   <li>Kiểm tra đa điểm trên entity/block để người chơi hợp lệ đánh vào mép hitbox ló khỏi góc
 *       hoặc mở rương cạnh cầu thang không bị chặn nhầm.</li>
 *   <li>Gửi cảnh báo staff về Main Thread.</li>
 * </ul>
 */
public final class FreecamLineOfSightCheck {

    private final Plugin plugin;
    private final AtomicReference<CheatConfig> configRef;
    private final OcclusionEngine occlusion;
    private final ConcurrentHashMap<UUID, ViolationBucket> violations = new ConcurrentHashMap<>();

    public FreecamLineOfSightCheck(Plugin plugin, AtomicReference<CheatConfig> configRef,
                                   OcclusionEngine occlusion) {
        this.plugin = plugin;
        this.configRef = configRef;
        this.occlusion = occlusion;
    }

    public boolean checkBlock(VisibilityTracker.ObserverState observer, int blockX, int blockY, int blockZ) {
        CheatConfig cfg = configRef.get();
        if (!cfg.isFreecamEnabled() || !cfg.isCancelThroughWalls() || observer == null || observer.exempt) {
            return true;
        }
        if (occlusion.isBlockVisible(observer.worldId, observer.eyeX, observer.eyeY, observer.eyeZ,
                blockX, blockY, blockZ)) {
            return true;
        }
        flag(observer.uuid, observer.name, "Freecam Phase (block)", cfg);
        return false;
    }

    public boolean checkEntity(VisibilityTracker.ObserverState observer, VisibilityTracker.EntityState target) {
        CheatConfig cfg = configRef.get();
        if (!cfg.isFreecamEnabled() || !cfg.isCancelThroughWalls()
                || observer == null || target == null || observer.exempt) {
            return true;
        }
        if (!observer.worldId.equals(target.worldId)) {
            flag(observer.uuid, observer.name, "Freecam Phase (cross-world)", cfg);
            return false;
        }

        double ex = observer.eyeX;
        double ey = observer.eyeY;
        double ez = observer.eyeZ;
        double cx = target.centerX();
        double cy = target.centerY();
        double cz = target.centerZ();

        // [FIX] Kiểm tra đa điểm (tâm, đầu, chân, điểm gần mắt nhất trên AABB) chống false positive.
        double nearX = clamp(ex, target.minX, target.maxX);
        double nearY = clamp(ey, target.minY, target.maxY);
        double nearZ = clamp(ez, target.minZ, target.maxZ);

        if (rayClear(observer.worldId, ex, ey, ez, nearX, nearY, nearZ)
                || rayClear(observer.worldId, ex, ey, ez, cx, cy, cz)
                || rayClear(observer.worldId, ex, ey, ez, cx, target.headY, cz)
                || rayClear(observer.worldId, ex, ey, ez, cx, target.minY + 0.1D, cz)) {
            return true;
        }

        flag(observer.uuid, observer.name, "Freecam Phase (entity)", cfg);
        return false;
    }

    private boolean rayClear(UUID worldId, double fx, double fy, double fz,
                             double tx, double ty, double tz) {
        return occlusion.isRayClear(worldId, fx, fy, fz, tx, ty, tz,
                floor(tx), floor(ty), floor(tz), true);
    }

    private static double clamp(double val, double min, double max) {
        return val < min ? min : Math.min(val, max);
    }

    private static int floor(double value) {
        int casted = (int) value;
        return (value < casted) ? casted - 1 : casted;
    }

    public void flag(UUID uuid, String playerName, String type, CheatConfig cfg) {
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
            String message = "[AntiESPFreecam] " + playerName + " triggered " + type + " (x" + count + ")";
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
