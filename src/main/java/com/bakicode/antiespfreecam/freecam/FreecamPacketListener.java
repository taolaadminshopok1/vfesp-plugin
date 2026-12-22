package com.bakicode.antiespfreecam.freecam;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.esp.VisibilityTracker;
import com.comphenix.protocol.PacketType;
import com.comphenix.protocol.events.ListenerPriority;
import com.comphenix.protocol.events.PacketAdapter;
import com.comphenix.protocol.events.PacketContainer;
import com.comphenix.protocol.events.PacketEvent;
import com.comphenix.protocol.wrappers.BlockPosition;
import com.comphenix.protocol.wrappers.EnumWrappers;
import com.comphenix.protocol.wrappers.MovingObjectPositionBlock;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * [FIX / SEC / THREAD-SAFETY] Listener gói tin inbound cho Anti-Freecam.
 *
 * <p>Các lỗi nghiêm trọng đã vá so với bản gốc:</p>
 * <ul>
 *   <li><b>Sửa lỗi false positive nghiêm trọng ở {@code BLOCK_DIG}</b>: gói {@code DROP_ITEM},
 *       {@code DROP_ALL_ITEMS}, {@code SWAP_HELD_ITEMS}, {@code RELEASE_USE_ITEM} đều gửi tọa độ
 *       {@code (0, 0, 0)}! Giờ chỉ kiểm tra {@code START/ABORT/STOP_DESTROY_BLOCK}.</li>
 *   <li><b>Sửa bypass im lặng ở {@code USE_ITEM_ON}</b>: đọc {@link MovingObjectPositionBlock}
 *       trước thay vì chỉ gọi {@code getBlockPositionModifier()} (trên ProtocolLib 5.x trả null!).</li>
 *   <li><b>Sửa bypass entity không phải player</b>: tra cứu MỌI entity đã mirror (villager,
 *       minecart rương, armor stand, item frame, mob...) qua {@link VisibilityTracker#findState(int)}
 *       thay vì lặp {@code getOnlinePlayers()} trên Netty thread.</li>
 *   <li><b>100% Netty Thread-Safe</b>: không gọi Bukkit API trên Netty.</li>
 * </ul>
 */
public final class FreecamPacketListener extends PacketAdapter {

    private static final PacketType[] CLIENT_PACKETS = {
            PacketType.Play.Client.USE_ITEM_ON,
            PacketType.Play.Client.USE_ENTITY,
            PacketType.Play.Client.BLOCK_DIG,
    };

    private final AtomicReference<CheatConfig> configRef;
    private final VisibilityTracker tracker;
    private final FreecamReachCheck reachCheck;
    private final FreecamLineOfSightCheck losCheck;

    public FreecamPacketListener(Plugin plugin, AtomicReference<CheatConfig> configRef,
                                 VisibilityTracker tracker,
                                 FreecamReachCheck reachCheck, FreecamLineOfSightCheck losCheck) {
        super(plugin, ListenerPriority.LOW, CLIENT_PACKETS);
        this.configRef = configRef;
        this.tracker = tracker;
        this.reachCheck = reachCheck;
        this.losCheck = losCheck;
    }

    @Override
    public void onPacketReceiving(PacketEvent event) {
        CheatConfig cfg = configRef.get();
        if (!cfg.isFreecamEnabled()) {
            return;
        }
        Player player = event.getPlayer();
        if (player == null) {
            return;
        }
        UUID observerId = player.getUniqueId();
        if (tracker.isObserverExempt(observerId)) {
            return;
        }
        VisibilityTracker.ObserverState observer = tracker.getObserverState(observerId);
        if (observer == null || observer.exempt) {
            return;
        }

        PacketContainer packet = event.getPacket();
        PacketType type = packet.getType();

        if (type == PacketType.Play.Client.BLOCK_DIG) {
            if (!isDigBlockAction(packet)) {
                return;
            }
            handleBlockInteraction(event, observer, extractBlockDigPosition(packet));
            return;
        }
        if (type == PacketType.Play.Client.USE_ITEM_ON) {
            handleBlockInteraction(event, observer, extractUseItemOnPosition(packet));
            return;
        }
        if (type == PacketType.Play.Client.USE_ENTITY) {
            handleEntityInteraction(event, observer, packet);
        }
    }

    private void handleBlockInteraction(PacketEvent event, VisibilityTracker.ObserverState observer,
                                        BlockPosition position) {
        if (position == null) {
            return;
        }
        if (!reachCheck.checkBlock(observer, position.getX(), position.getY(), position.getZ())) {
            event.setCancelled(true);
            return;
        }
        if (!losCheck.checkBlock(observer, position.getX(), position.getY(), position.getZ())) {
            event.setCancelled(true);
        }
    }

    private void handleEntityInteraction(PacketEvent event, VisibilityTracker.ObserverState observer,
                                         PacketContainer packet) {
        Integer entityId = extractEntityId(packet);
        if (entityId == null || entityId == observer.entityId) {
            return;
        }
        // [FIX] Tra cứu O(1) mọi loại entity đã mirror (kể cả rương xe mỏ, villager, mob...).
        VisibilityTracker.EntityState target = tracker.findState(entityId);
        if (target == null) {
            return;
        }
        if (!reachCheck.checkEntity(observer, target)) {
            event.setCancelled(true);
            return;
        }
        if (!losCheck.checkEntity(observer, target)) {
            event.setCancelled(true);
        }
    }

    /**
     * [FIX] Chỉ xác thực hành động thực sự nhắm vào block (bỏ qua Q thả đồ, F đổi tay, nhả cung).
     */
    private static boolean isDigBlockAction(PacketContainer packet) {
        try {
            if (packet.getPlayerDigTypes().size() == 0) {
                return false;
            }
            EnumWrappers.PlayerDigType digType = packet.getPlayerDigTypes().readSafely(0);
            return digType == EnumWrappers.PlayerDigType.START_DESTROY_BLOCK
                    || digType == EnumWrappers.PlayerDigType.ABORT_DESTROY_BLOCK
                    || digType == EnumWrappers.PlayerDigType.STOP_DESTROY_BLOCK;
        } catch (Exception ex) {
            return false;
        }
    }

    /**
     * [FIX] ProtocolLib 5.x bọc vị trí block của USE_ITEM_ON trong MovingObjectPositionBlock.
     */
    private static BlockPosition extractUseItemOnPosition(PacketContainer packet) {
        try {
            if (packet.getMovingBlockPositions().size() > 0) {
                MovingObjectPositionBlock hit = packet.getMovingBlockPositions().readSafely(0);
                if (hit != null && hit.getBlockPosition() != null) {
                    return hit.getBlockPosition();
                }
            }
            if (packet.getBlockPositionModifier().size() > 0) {
                return packet.getBlockPositionModifier().readSafely(0);
            }
        } catch (Exception ignored) {
            return null;
        }
        return null;
    }

    private static BlockPosition extractBlockDigPosition(PacketContainer packet) {
        try {
            if (packet.getBlockPositionModifier().size() == 0) {
                return null;
            }
            return packet.getBlockPositionModifier().readSafely(0);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static Integer extractEntityId(PacketContainer packet) {
        try {
            if (packet.getIntegers().size() == 0) {
                return null;
            }
            return packet.getIntegers().readSafely(0);
        } catch (Exception ignored) {
            return null;
        }
    }
}
