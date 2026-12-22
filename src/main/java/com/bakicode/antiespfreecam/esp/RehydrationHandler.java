package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.config.CheatConfig;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * [FIX / DESYNC-PROOF] Áp dụng chuyển đổi ẩn/hiện entity trên Main Thread bằng cặp API gốc
 * {@link Player#hideEntity(Plugin, Entity)} và {@link Player#showEntity(Plugin, Entity)}.
 *
 * <p>Các lỗi nghiêm trọng đã vá so với bản gốc:</p>
 * <ul>
 *   <li><b>Xóa bỏ hoàn toàn {@code sendSpawn()} thủ công lỗi</b>: bản cũ không ghi {@code EntityType},
 *       ghi ngược {@code yaw/pitch}, thiếu {@code headYaw}, {@code velocity}, {@code metadata} (skin,
 *       tư thế, glowing), {@code equipment} (giáp/vũ khí), {@code effects} và {@code attributes}.</li>
 *   <li>Khi cần hiện lại entity từng bị {@code FILTERED} (chưa gọi {@code hideEntity}), plugin gọi
 *       cặp {@code hideEntity → showEntity} để ép Paper phát ra đầy đủ {@code ClientboundBundlePacket}
 *       chính xác 100% theo chuẩn vanilla 1.20.2 – 1.21.4 (không mất giáp, mất skin, sai góc nhìn).</li>
 *   <li>Tra cứu entity {@code O(1)} qua {@link VisibilityTracker#getLiveEntity(int)} thay cho vòng
 *       lặp tuyến tính {@code O(N * K^2)}.</li>
 *   <li>Theo dõi chính xác {@code nativelyHidden} (UUID entity do plugin này ẩn) để {@link #restoreAll}
 *       phục hồi 100% kể cả entity đã đi ra khỏi phạm vi gần (và không phá vanish của plugin khác).</li>
 * </ul>
 */
public final class RehydrationHandler {

    private final Plugin plugin;
    private final AtomicReference<CheatConfig> configRef;
    private final VisibilityTracker tracker;

    /**
     * Observer UUID -> Tập UUID các entity ĐÃ bị chính plugin này gọi hideEntity().
     */
    private final ConcurrentHashMap<UUID, Set<UUID>> nativelyHidden = new ConcurrentHashMap<>();

    public RehydrationHandler(Plugin plugin, AtomicReference<CheatConfig> configRef, VisibilityTracker tracker) {
        this.plugin = plugin;
        this.configRef = configRef;
        this.tracker = tracker;
    }

    /**
     * Áp dụng trạng thái tầm nhìn mong muốn cho toàn bộ người chơi đang online.
     *
     * <p><b>Must be called from the main server thread.</b></p>
     */
    public int apply() {
        CheatConfig cfg = configRef.get();
        if (!cfg.isEspEnabled()) {
            return 0;
        }
        int transitions = 0;
        for (Player observer : plugin.getServer().getOnlinePlayers()) {
            if (cfg.isExempt(observer)) {
                // Nếu người chơi vừa được cấp quyền bypass/đổi world bị chặn, khôi phục entity cũ.
                if (nativelyHidden.containsKey(observer.getUniqueId())) {
                    restoreAll(observer);
                }
                continue;
            }
            transitions += applyFor(observer, cfg);
        }
        return transitions;
    }

    private int applyFor(Player observer, CheatConfig cfg) {
        UUID observerId = observer.getUniqueId();
        Map<Integer, Boolean> desired = tracker.getDesired(observerId);
        if (desired.isEmpty()) {
            return 0;
        }

        int selfId = observer.getEntityId();
        int transitions = 0;
        Set<UUID> hiddenSet = nativelyHidden.computeIfAbsent(observerId, ignored -> ConcurrentHashMap.newKeySet());

        // --- Pass 1: Ẩn các entity không còn nhìn thấy ---
        for (Map.Entry<Integer, Boolean> entry : desired.entrySet()) {
            if (Boolean.TRUE.equals(entry.getValue())) {
                continue;
            }
            int entityId = entry.getKey();
            if (entityId == selfId) {
                continue;
            }
            VisibilityTracker.ClientState state = tracker.getClientState(observerId, entityId);
            if (state == VisibilityTracker.ClientState.DESTROYED) {
                continue;
            }

            Entity entity = tracker.getLiveEntity(entityId);
            if (entity == null || !entity.isValid()) {
                // Nếu entity đã văng ra ngoài tick map nhưng còn từng bị ẩn/hiện, tìm qua state UUID.
                VisibilityTracker.EntityState est = tracker.findState(entityId);
                if (est != null) {
                    entity = Bukkit.getEntity(est.uuid);
                }
                if (entity == null || !entity.isValid()) {
                    continue;
                }
            }

            if (cfg.isSendExplicitDestroy()) {
                if (state == VisibilityTracker.ClientState.VISIBLE || state == VisibilityTracker.ClientState.FILTERED) {
                    try {
                        observer.hideEntity(plugin, entity);
                        hiddenSet.add(entity.getUniqueId());
                        tracker.setClientState(observerId, entityId, VisibilityTracker.ClientState.DESTROYED);
                        transitions++;
                        continue;
                    } catch (Exception ignored) {
                        // Entity vừa bị xóa khỏi world.
                    }
                } else {
                    // UNKNOWN: đánh dấu FILTERED và gọi hideEntity để Paper ngừng gửi cập nhật dư thừa.
                    try {
                        observer.hideEntity(plugin, entity);
                        hiddenSet.add(entity.getUniqueId());
                        tracker.setClientState(observerId, entityId, VisibilityTracker.ClientState.DESTROYED);
                        transitions++;
                        continue;
                    } catch (Exception ignored) {
                        tracker.setClientState(observerId, entityId, VisibilityTracker.ClientState.FILTERED);
                        continue;
                    }
                }
            }
            tracker.setClientState(observerId, entityId, VisibilityTracker.ClientState.FILTERED);
        }

        // --- Pass 2: Hiện lại các entity vừa lọt vào tầm nhìn ---
        for (Map.Entry<Integer, Boolean> entry : desired.entrySet()) {
            if (!Boolean.TRUE.equals(entry.getValue())) {
                continue;
            }
            int entityId = entry.getKey();
            if (entityId == selfId) {
                continue;
            }
            VisibilityTracker.ClientState state = tracker.getClientState(observerId, entityId);
            if (state == VisibilityTracker.ClientState.VISIBLE) {
                continue;
            }

            Entity entity = tracker.getLiveEntity(entityId);
            if (entity == null || !entity.isValid() || !entity.getWorld().equals(observer.getWorld())) {
                continue;
            }

            try {
                // [FIX] Kiểm tra lại desired ngay trước khi showEntity để giảm race với worker thread.
                if (!Boolean.TRUE.equals(tracker.desiredVisibility(observerId, entityId))) {
                    continue;
                }
                if (state == VisibilityTracker.ClientState.DESTROYED || hiddenSet.contains(entity.getUniqueId())) {
                    observer.showEntity(plugin, entity);
                    hiddenSet.remove(entity.getUniqueId());
                } else {
                    // [FIX] Thay vì sendSpawn() thiếu dữ liệu: ép Paper untrack -> retrack để phát
                    // ra FULL native bundle (EntityType, skin, giáp, metadata, potion, rotation, mount).
                    observer.hideEntity(plugin, entity);
                    observer.showEntity(plugin, entity);
                }
                tracker.setClientState(observerId, entityId, VisibilityTracker.ClientState.VISIBLE);
                transitions++;
            } catch (Exception ignored) {
                // Tick sau sẽ thử lại.
            }
        }
        return transitions;
    }

    /**
     * [FIX] Khôi phục TOÀN BỘ entity mà chính plugin này đã ẩn cho người chơi (kể cả entity
     * đã di chuyển ra khỏi tầm nhìn gần). An toàn với vanish của plugin khác vì Paper đếm theo Plugin.
     */
    public void restoreAll(Player player) {
        if (player == null) {
            return;
        }
        UUID observerId = player.getUniqueId();
        Set<UUID> hidden = nativelyHidden.remove(observerId);
        if (hidden != null) {
            for (UUID targetUuid : hidden) {
                try {
                    Entity entity = Bukkit.getEntity(targetUuid);
                    if (entity != null) {
                        player.showEntity(plugin, entity);
                    }
                } catch (Exception ignored) {
                    // Entity đã bị xóa.
                }
            }
        }
        tracker.forgetObserverState(observerId);
    }

    /**
     * Dọn tracking khi người chơi rời server (chống memory leak).
     */
    public void onQuit(UUID observerId) {
        if (observerId != null) {
            nativelyHidden.remove(observerId);
        }
    }

    /**
     * Dọn UUID entity đã bị remove/chết khỏi mọi hiddenSet.
     */
    public void forgetEntity(UUID entityUuid) {
        if (entityUuid == null) {
            return;
        }
        for (Set<UUID> set : nativelyHidden.values()) {
            set.remove(entityUuid);
        }
    }
}
