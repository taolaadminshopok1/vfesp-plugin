package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.bridge.PacketEventsGuard;
import com.bakicode.antiespfreecam.config.CheatConfig;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.EquipmentSlot;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.block.BlockFace;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Hanging;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.EntityEquipment;
import org.bukkit.plugin.Plugin;
import org.bukkit.util.Vector;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Main-thread packet-level entity culling and re-spawn resync handler using PacketEvents 2.x.
 *
 * <p>Hides occluded targets strictly via {@code DESTROY_ENTITIES} (preserving player tab list
 * state and avoiding Paper disabled-plugin errors during {@code onDisable()}) and cleanly
 * re-spawns full position, rotation, head look, velocity, metadata, equipment, and passengers
 * the moment line-of-sight returns.</p>
 */
public final class RehydrationHandler {

    private final Plugin plugin;
    private final AtomicReference<CheatConfig> configRef;
    private final VisibilityTracker tracker;
    private final PacketEventsGuard peGuard;

    /** Observer UUID -> set of entity UUIDs currently destroyed via DESTROY_ENTITIES. */
    private final ConcurrentHashMap<UUID, Set<UUID>> hiddenEntities = new ConcurrentHashMap<>();

    public RehydrationHandler(Plugin plugin,
                              AtomicReference<CheatConfig> configRef,
                              VisibilityTracker tracker,
                              PacketEventsGuard peGuard) {
        this.plugin = plugin;
        this.configRef = configRef;
        this.tracker = tracker;
        this.peGuard = peGuard;
    }

    /**
     * Applies desired visibility transitions for all online players.
     *
     * <p><b>Must be called strictly on the main server thread.</b></p>
     */
    public int apply() {
        CheatConfig cfg = configRef.get();
        if (!cfg.isEspEnabled() || !peGuard.isReady()) {
            return 0;
        }
        int transitions = 0;
        for (Player observer : plugin.getServer().getOnlinePlayers()) {
            if (cfg.isExempt(observer)) {
                if (hiddenEntities.containsKey(observer.getUniqueId())) {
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
        Set<UUID> hiddenSet = hiddenEntities.computeIfAbsent(observerId, ignored -> ConcurrentHashMap.newKeySet());

        // Pass 1: Destroy occluded targets on client via DESTROY_ENTITIES.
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

            if (cfg.isSendExplicitDestroy()) {
                peGuard.sendPacketSilently(observer, new WrapperPlayServerDestroyEntities(entityId));
                VisibilityTracker.EntityState est = tracker.findState(entityId);
                if (est != null) {
                    hiddenSet.add(est.uuid);
                } else {
                    Entity live = tracker.getLiveEntity(entityId);
                    if (live != null) {
                        hiddenSet.add(live.getUniqueId());
                    }
                }
                tracker.setClientState(observerId, entityId, VisibilityTracker.ClientState.DESTROYED);
                transitions++;
            } else {
                tracker.setClientState(observerId, entityId, VisibilityTracker.ClientState.FILTERED);
            }
        }

        // Pass 2: Re-spawn and resync entities whose line-of-sight has returned.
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

            Entity entity = resolveLiveEntity(entityId);
            if (entity == null || !entity.isValid() || !entity.getWorld().equals(observer.getWorld())) {
                continue;
            }
            if (!Boolean.TRUE.equals(tracker.desiredVisibility(observerId, entityId))) {
                continue;
            }

            tracker.setClientState(observerId, entityId, VisibilityTracker.ClientState.VISIBLE);
            hiddenSet.remove(entity.getUniqueId());
            sendFullRespawn(observer, entity, cfg);
            transitions++;
        }
        return transitions;
    }

    /**
     * Sends a complete protocol re-spawn and state resync sequence for {@code entity} to
     * {@code observer}: SPAWN_ENTITY, ENTITY_HEAD_LOOK, ENTITY_METADATA (with opt-in anti-ESP
     * spoofing), ENTITY_EQUIPMENT (with opt-in armor spoofing), ENTITY_VELOCITY, and SET_PASSENGERS.
     */
    public void sendFullRespawn(Player observer, Entity entity, CheatConfig cfg) {
        if (observer == null || entity == null || !entity.isValid() || !peGuard.isReady()) {
            return;
        }
        EntityType peType = SpigotConversionUtil.fromBukkitEntityType(entity.getType());
        if (peType == null) {
            return;
        }

        int entityId = entity.getEntityId();
        Location loc = entity.getLocation();
        Vector vel = entity.getVelocity();
        boolean isLiving = entity instanceof LivingEntity;
        boolean isPlayer = entity instanceof Player;
        float yaw = loc.getYaw();
        float pitch = loc.getPitch();
        float headYaw = isLiving ? yaw : 0.0F;
        int spawnData = resolveSpawnData(entity);

        // 1. SPAWN_ENTITY (full position, rotation, headYaw, object data, velocity)
        WrapperPlayServerSpawnEntity spawnPacket = new WrapperPlayServerSpawnEntity(
                entityId,
                Optional.of(entity.getUniqueId()),
                peType,
                new Vector3d(loc.getX(), loc.getY(), loc.getZ()),
                pitch,
                yaw,
                headYaw,
                spawnData,
                Optional.of(new Vector3d(vel.getX(), vel.getY(), vel.getZ()))
        );
        peGuard.sendPacketSilently(observer, spawnPacket);

        // 2. ENTITY_HEAD_LOOK (ensures head rotation matches immediately on spawn)
        if (isLiving) {
            peGuard.sendPacketSilently(observer, new WrapperPlayServerEntityHeadLook(entityId, headYaw));
        }

        // 3. ENTITY_METADATA (live platform metadata with fallback to cached packet metadata)
        List<EntityData<?>> metadata = resolveMetadata(entity);
        if (metadata != null && !metadata.isEmpty()) {
            List<EntityData<?>> spoofed = MetadataSpoofer.spoofMetadata(metadata, isPlayer, isLiving, cfg);
            List<EntityData<?>> toSend = (spoofed != null) ? spoofed : metadata;
            peGuard.sendPacketSilently(observer, new WrapperPlayServerEntityMetadata(entityId, toSend));
        }

        // 4. ENTITY_EQUIPMENT (all hand and armor slots for living entities)
        if (entity instanceof LivingEntity living) {
            List<Equipment> equipment = buildEquipmentList(living);
            if (!equipment.isEmpty()) {
                List<Equipment> spoofed = MetadataSpoofer.spoofEquipment(equipment, isPlayer, cfg);
                List<Equipment> toSend = (spoofed != null) ? spoofed : equipment;
                peGuard.sendPacketSilently(observer, new WrapperPlayServerEntityEquipment(entityId, toSend));
            }
        }

        // 5. ENTITY_VELOCITY
        if (vel.lengthSquared() > 1.0E-5D) {
            peGuard.sendPacketSilently(observer,
                    new WrapperPlayServerEntityVelocity(entityId, new Vector3d(vel.getX(), vel.getY(), vel.getZ())));
        }

        // 6. SET_PASSENGERS (restore visible riders if any)
        List<Entity> passengers = entity.getPassengers();
        if (!passengers.isEmpty()) {
            UUID observerId = observer.getUniqueId();
            int[] ids = new int[passengers.size()];
            int count = 0;
            for (Entity p : passengers) {
                if (p != null && p.isValid()) {
                    Boolean vis = tracker.desiredVisibility(observerId, p.getEntityId());
                    if (vis == null || vis) {
                        ids[count++] = p.getEntityId();
                    }
                }
            }
            if (count > 0) {
                int[] trimmed = (count == ids.length) ? ids : java.util.Arrays.copyOf(ids, count);
                peGuard.sendPacketSilently(observer, new WrapperPlayServerSetPassengers(entityId, trimmed));
            }
        }
    }

    /**
     * Restores every entity currently hidden from {@code observer}. Safe to call during
     * {@code onDisable()}, world toggle, world change, or respawn.
     */
    public void restoreAll(Player observer) {
        if (observer == null) {
            return;
        }
        UUID observerId = observer.getUniqueId();
        Set<UUID> hidden = hiddenEntities.remove(observerId);
        CheatConfig cfg = configRef.get();
        if (hidden != null && peGuard.isReady() && observer.isOnline()) {
            for (UUID targetUuid : hidden) {
                try {
                    Entity entity = Bukkit.getEntity(targetUuid);
                    if (entity != null && entity.isValid() && entity.getWorld().equals(observer.getWorld())) {
                        sendFullRespawn(observer, entity, cfg);
                    }
                } catch (Throwable ignored) {
                    // Entity removed or observer disconnected during shutdown.
                }
            }
        }
        tracker.forgetObserverState(observerId);
    }

    /**
     * Restores all hidden entities for every online player in a specific world.
     */
    public void restoreWorld(String worldName) {
        if (worldName == null) {
            return;
        }
        for (Player player : plugin.getServer().getOnlinePlayers()) {
            if (player.getWorld().getName().equals(worldName)) {
                restoreAll(player);
            }
        }
    }

    public void onQuit(UUID observerId) {
        if (observerId != null) {
            hiddenEntities.remove(observerId);
        }
    }

    public void forgetEntity(UUID entityUuid) {
        if (entityUuid == null) {
            return;
        }
        for (Set<UUID> set : hiddenEntities.values()) {
            set.remove(entityUuid);
        }
    }

    public int getTotalHiddenCount() {
        int count = 0;
        for (Set<UUID> set : hiddenEntities.values()) {
            count += set.size();
        }
        return count;
    }

    private Entity resolveLiveEntity(int entityId) {
        Entity entity = tracker.getLiveEntity(entityId);
        if (entity != null && entity.isValid()) {
            return entity;
        }
        VisibilityTracker.EntityState est = tracker.findState(entityId);
        if (est != null) {
            return Bukkit.getEntity(est.uuid);
        }
        return null;
    }

    private List<EntityData<?>> resolveMetadata(Entity entity) {
        try {
            List<EntityData<?>> live = SpigotConversionUtil.getEntityMetadata(entity);
            if (live != null && !live.isEmpty()) {
                return live;
            }
        } catch (Throwable ignored) {
            // Fall back to packet metadata cache.
        }
        return tracker.getMetadataCache().snapshotMetadata(entity.getEntityId());
    }

    private int resolveSpawnData(Entity entity) {
        int cached = tracker.getMetadataCache().getSpawnData(entity.getEntityId(), 0);
        if (cached != 0) {
            return cached;
        }
        if (entity instanceof Hanging hanging) {
            return facingToProtocolId(hanging.getFacing());
        }
        return 0;
    }

    private static int facingToProtocolId(BlockFace face) {
        if (face == null) {
            return 0;
        }
        return switch (face) {
            case DOWN -> 0;
            case UP -> 1;
            case NORTH -> 2;
            case SOUTH -> 3;
            case WEST -> 4;
            case EAST -> 5;
            default -> 0;
        };
    }

    private static List<Equipment> buildEquipmentList(LivingEntity living) {
        EntityEquipment eq = living.getEquipment();
        if (eq == null) {
            return List.of();
        }
        List<Equipment> list = new ArrayList<>(6);
        list.add(new Equipment(EquipmentSlot.MAIN_HAND, convertItem(eq.getItemInMainHand())));
        list.add(new Equipment(EquipmentSlot.OFF_HAND, convertItem(eq.getItemInOffHand())));
        list.add(new Equipment(EquipmentSlot.HELMET, convertItem(eq.getHelmet())));
        list.add(new Equipment(EquipmentSlot.CHEST_PLATE, convertItem(eq.getChestplate())));
        list.add(new Equipment(EquipmentSlot.LEGGINGS, convertItem(eq.getLeggings())));
        list.add(new Equipment(EquipmentSlot.BOOTS, convertItem(eq.getBoots())));
        return list;
    }

    private static ItemStack convertItem(org.bukkit.inventory.ItemStack bukkitItem) {
        if (bukkitItem == null || bukkitItem.getType().isAir()) {
            return ItemStack.EMPTY;
        }
        ItemStack converted = SpigotConversionUtil.fromBukkitItemStack(bukkitItem);
        return converted != null ? converted : ItemStack.EMPTY;
    }
}
