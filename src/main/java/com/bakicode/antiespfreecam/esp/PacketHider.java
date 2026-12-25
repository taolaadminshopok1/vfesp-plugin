package com.bakicode.antiespfreecam.esp;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.nbt.NBTCompound;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.Equipment;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.protocol.world.blockentity.BlockEntityType;
import com.github.retrooper.packetevents.protocol.world.blockentity.BlockEntityTypes;
import com.github.retrooper.packetevents.protocol.world.chunk.Column;
import com.github.retrooper.packetevents.protocol.world.chunk.TileEntity;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerAttachEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockAction;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockBreakAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerBlockEntityData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerChunkData;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerCollectItem;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDamageEvent;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityEquipment;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityHeadLook;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityPositionSync;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRelativeMoveAndRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityRotation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntitySoundEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityStatus;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityVelocity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerHurtAnimation;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerParticle;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerRemoveEntityEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSetPassengers;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSoundEffect;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnExperienceOrb;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAttributes;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * PacketEvents 2.x outbound packet filter for Anti-ESP and opt-in Metadata Anti-ESP.
 *
 * <p>Strictly enforces the Netty thread boundary: performs zero Bukkit {@code World},
 * {@code Block}, {@code Entity}, or {@code Player} calls. Reads observer identity exclusively
 * from PacketEvents {@link User} and queries pre-computed snapshots in
 * {@link VisibilityTracker}.</p>
 */
public final class PacketHider implements PacketListener {

    private static final Set<BlockEntityType> SENSITIVE_BLOCK_ENTITIES = Set.of(
            BlockEntityTypes.CHEST,
            BlockEntityTypes.TRAPPED_CHEST,
            BlockEntityTypes.ENDER_CHEST,
            BlockEntityTypes.BARREL,
            BlockEntityTypes.SHULKER_BOX,
            BlockEntityTypes.FURNACE,
            BlockEntityTypes.BLAST_FURNACE,
            BlockEntityTypes.SMOKER,
            BlockEntityTypes.HOPPER,
            BlockEntityTypes.DROPPER,
            BlockEntityTypes.DISPENSER,
            BlockEntityTypes.BREWING_STAND,
            BlockEntityTypes.MOB_SPAWNER,
            BlockEntityTypes.TRIAL_SPAWNER,
            BlockEntityTypes.VAULT,
            BlockEntityTypes.CHISELED_BOOKSHELF
    );

    private static final String[] SENSITIVE_NBT_KEYS = {
            "Items", "Lock", "CustomName", "SpawnData", "SpawnPotentials", "shared_data", "server_data"
    };

    private final AtomicReference<CheatConfig> configRef;
    private final VisibilityTracker tracker;

    public PacketHider(AtomicReference<CheatConfig> configRef, VisibilityTracker tracker) {
        this.configRef = configRef;
        this.tracker = tracker;
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.isCancelled()) {
            return;
        }
        PacketTypeCommon type = event.getPacketType();
        if (!(type instanceof PacketType.Play.Server serverType)) {
            return;
        }

        // Fast-path reject unrelated outbound packets before touching User or config.
        if (!isHandledPacket(serverType)) {
            return;
        }

        CheatConfig cfg = configRef.get();
        if (!cfg.isEspEnabled()) {
            return;
        }

        User user = event.getUser();
        if (user == null) {
            return;
        }
        UUID observerId = user.getUUID();
        if (observerId == null || tracker.isObserverExempt(observerId)) {
            return;
        }
        int selfEntityId = user.getEntityId();

        try {
            handleServerPacket(event, serverType, user, observerId, selfEntityId, cfg);
        } catch (Throwable ignored) {
            // Never disrupt Netty pipeline on unexpected protocol edge cases.
        }
    }

    private void handleServerPacket(PacketSendEvent event, PacketType.Play.Server type,
                                    User user, UUID observerId, int selfEntityId, CheatConfig cfg) {
        switch (type) {
            case SPAWN_ENTITY -> handleSpawnEntity(event, observerId, selfEntityId, cfg);
            case ENTITY_METADATA -> handleEntityMetadata(event, observerId, selfEntityId, cfg);
            case ENTITY_EQUIPMENT -> handleEntityEquipment(event, observerId, selfEntityId, cfg);

            case ENTITY_RELATIVE_MOVE ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerEntityRelativeMove(event).getEntityId(), cfg);
            case ENTITY_RELATIVE_MOVE_AND_ROTATION ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerEntityRelativeMoveAndRotation(event).getEntityId(), cfg);
            case ENTITY_ROTATION ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerEntityRotation(event).getEntityId(), cfg);
            case ENTITY_TELEPORT ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerEntityTeleport(event).getEntityId(), cfg);
            case ENTITY_POSITION_SYNC ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerEntityPositionSync(event).getId(), cfg);
            case ENTITY_HEAD_LOOK ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerEntityHeadLook(event).getEntityId(), cfg);
            case ENTITY_VELOCITY ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerEntityVelocity(event).getEntityId(), cfg);
            case ENTITY_EFFECT ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerEntityEffect(event).getEntityId(), cfg);
            case REMOVE_ENTITY_EFFECT ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerRemoveEntityEffect(event).getEntityId(), cfg);
            case UPDATE_ATTRIBUTES ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerUpdateAttributes(event).getEntityId(), cfg);
            case ENTITY_STATUS ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerEntityStatus(event).getEntityId(), cfg);
            case ENTITY_ANIMATION ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerEntityAnimation(event).getEntityId(), cfg);
            case HURT_ANIMATION ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerHurtAnimation(event).getEntityId(), cfg);
            case ENTITY_SOUND_EFFECT ->
                    cancelIfEntityHidden(event, observerId, selfEntityId,
                            new WrapperPlayServerEntitySoundEffect(event).getEntityId(), cfg);

            case SET_PASSENGERS -> handleSetPassengers(event, observerId, selfEntityId, cfg);
            case ATTACH_ENTITY -> handleAttachEntity(event, observerId, selfEntityId, cfg);
            case COLLECT_ITEM -> handleCollectItem(event, observerId, selfEntityId, cfg);
            case DAMAGE_EVENT -> handleDamageEvent(event, observerId, selfEntityId, cfg);

            case BLOCK_ACTION -> handleBlockAction(event, observerId, cfg);
            case BLOCK_ENTITY_DATA -> handleBlockEntityData(event, observerId, cfg);
            case BLOCK_BREAK_ANIMATION -> handleBlockBreakAnimation(event, observerId, selfEntityId, cfg);
            case SOUND_EFFECT -> handleSoundEffect(event, observerId, cfg);
            case EFFECT -> handleWorldEffect(event, observerId, cfg);
            case PARTICLE -> handleParticle(event, observerId, cfg);
            case SPAWN_EXPERIENCE_ORB -> handleSpawnExperienceOrb(event, observerId, cfg);
            case CHUNK_DATA -> handleChunkData(event, user, observerId, cfg);
            default -> { }
        }
    }

    private void handleSpawnEntity(PacketSendEvent event, UUID observerId, int selfEntityId, CheatConfig cfg) {
        WrapperPlayServerSpawnEntity wrapper = new WrapperPlayServerSpawnEntity(event);
        int entityId = wrapper.getEntityId();
        tracker.getMetadataCache().recordSpawnData(entityId, wrapper.getData());

        if (entityId == selfEntityId) {
            return;
        }

        VisibilityTracker.EntityState target = tracker.findState(entityId);
        if (target == null) {
            if (isTrackedSpawnType(wrapper.getEntityType(), cfg)
                    && !isPositionWithinMinHide(observerId, wrapper.getPosition(), cfg)) {
                event.setCancelled(true);
            }
            return;
        }
        if (!tracker.shouldTrack(target, cfg)) {
            return;
        }
        if (isEntityHidden(observerId, entityId, cfg)) {
            event.setCancelled(true);
            return;
        }
        tracker.setClientState(observerId, entityId, VisibilityTracker.ClientState.VISIBLE);
    }

    private void handleEntityMetadata(PacketSendEvent event, UUID observerId, int selfEntityId, CheatConfig cfg) {
        WrapperPlayServerEntityMetadata wrapper = new WrapperPlayServerEntityMetadata(event);
        int entityId = wrapper.getEntityId();
        List<EntityData<?>> metadata = wrapper.getEntityMetadata();

        // Always cache fresh raw server metadata for accurate re-spawn resync.
        tracker.getMetadataCache().mergeMetadata(entityId, metadata);

        if (entityId == selfEntityId) {
            return;
        }
        if (isEntityHidden(observerId, entityId, cfg)) {
            event.setCancelled(true);
            return;
        }

        if (!cfg.isMetadataSpoofEnabled()) {
            return;
        }
        VisibilityTracker.EntityState target = tracker.findState(entityId);
        boolean isPlayer = target != null && target.player;
        boolean isLiving = target != null && target.living;
        List<EntityData<?>> spoofed = MetadataSpoofer.spoofMetadata(metadata, isPlayer, isLiving, cfg);
        if (spoofed != null) {
            wrapper.setEntityMetadata(spoofed);
            event.markForReEncode(true);
        }
    }

    private void handleEntityEquipment(PacketSendEvent event, UUID observerId, int selfEntityId, CheatConfig cfg) {
        WrapperPlayServerEntityEquipment wrapper = new WrapperPlayServerEntityEquipment(event);
        int entityId = wrapper.getEntityId();
        if (entityId == selfEntityId) {
            return;
        }
        if (isEntityHidden(observerId, entityId, cfg)) {
            event.setCancelled(true);
            return;
        }

        if (!cfg.isMetadataSpoofEnabled()) {
            return;
        }
        VisibilityTracker.EntityState target = tracker.findState(entityId);
        boolean isPlayer = target != null && target.player;
        List<Equipment> spoofed = MetadataSpoofer.spoofEquipment(wrapper.getEquipment(), isPlayer, cfg);
        if (spoofed != null) {
            wrapper.setEquipment(spoofed);
            event.markForReEncode(true);
        }
    }

    private void cancelIfEntityHidden(PacketSendEvent event, UUID observerId, int selfEntityId,
                                      int entityId, CheatConfig cfg) {
        if (entityId != selfEntityId && isEntityHidden(observerId, entityId, cfg)) {
            event.setCancelled(true);
        }
    }

    private void handleSetPassengers(PacketSendEvent event, UUID observerId, int selfEntityId, CheatConfig cfg) {
        WrapperPlayServerSetPassengers wrapper = new WrapperPlayServerSetPassengers(event);
        int vehicleId = wrapper.getEntityId();
        if (vehicleId != selfEntityId && isEntityHidden(observerId, vehicleId, cfg)) {
            event.setCancelled(true);
            return;
        }
        int[] passengers = wrapper.getPassengers();
        if (passengers == null || passengers.length == 0) {
            return;
        }
        int visibleCount = 0;
        for (int pid : passengers) {
            if (pid == selfEntityId || !isEntityHidden(observerId, pid, cfg)) {
                visibleCount++;
            }
        }
        if (visibleCount == passengers.length) {
            return;
        }
        int[] filtered = new int[visibleCount];
        int idx = 0;
        for (int pid : passengers) {
            if (pid == selfEntityId || !isEntityHidden(observerId, pid, cfg)) {
                filtered[idx++] = pid;
            }
        }
        wrapper.setPassengers(filtered);
        event.markForReEncode(true);
    }

    private void handleAttachEntity(PacketSendEvent event, UUID observerId, int selfEntityId, CheatConfig cfg) {
        WrapperPlayServerAttachEntity wrapper = new WrapperPlayServerAttachEntity(event);
        int attached = wrapper.getAttachedId();
        int holding = wrapper.getHoldingId();
        if ((attached != selfEntityId && isEntityHidden(observerId, attached, cfg))
                || (holding > 0 && holding != selfEntityId && isEntityHidden(observerId, holding, cfg))) {
            event.setCancelled(true);
        }
    }

    private void handleCollectItem(PacketSendEvent event, UUID observerId, int selfEntityId, CheatConfig cfg) {
        WrapperPlayServerCollectItem wrapper = new WrapperPlayServerCollectItem(event);
        int collected = wrapper.getCollectedEntityId();
        int collector = wrapper.getCollectorEntityId();
        if ((collected != selfEntityId && isEntityHidden(observerId, collected, cfg))
                || (collector != selfEntityId && isEntityHidden(observerId, collector, cfg))) {
            event.setCancelled(true);
        }
    }

    private void handleDamageEvent(PacketSendEvent event, UUID observerId, int selfEntityId, CheatConfig cfg) {
        WrapperPlayServerDamageEvent wrapper = new WrapperPlayServerDamageEvent(event);
        int victimId = wrapper.getEntityId();
        if (victimId != selfEntityId) {
            if (isEntityHidden(observerId, victimId, cfg)) {
                event.setCancelled(true);
            }
            return;
        }
        boolean modified = false;
        int causeEncoded = wrapper.getSourceCauseId();
        if (causeEncoded > 0) {
            int causeId = causeEncoded - 1;
            if (causeId != selfEntityId && isEntityHidden(observerId, causeId, cfg)) {
                wrapper.setSourceCauseId(0);
                modified = true;
            }
        }
        int directEncoded = wrapper.getSourceDirectId();
        if (directEncoded > 0) {
            int directId = directEncoded - 1;
            if (directId != selfEntityId && isEntityHidden(observerId, directId, cfg)) {
                wrapper.setSourceDirectId(0);
                modified = true;
            }
        }
        if (modified) {
            event.markForReEncode(true);
        }
    }

    private void handleBlockAction(PacketSendEvent event, UUID observerId, CheatConfig cfg) {
        if (!cfg.isHideContainers()) {
            return;
        }
        Vector3i pos = new WrapperPlayServerBlockAction(event).getBlockPosition();
        if (pos != null && !tracker.isContainerVisible(observerId, pos.getX(), pos.getY(), pos.getZ())) {
            event.setCancelled(true);
        }
    }

    private void handleBlockEntityData(PacketSendEvent event, UUID observerId, CheatConfig cfg) {
        if (!cfg.isHideContainers()) {
            return;
        }
        Vector3i pos = new WrapperPlayServerBlockEntityData(event).getPosition();
        if (pos != null && !tracker.isContainerVisible(observerId, pos.getX(), pos.getY(), pos.getZ())) {
            event.setCancelled(true);
        }
    }

    private void handleBlockBreakAnimation(PacketSendEvent event, UUID observerId, int selfEntityId, CheatConfig cfg) {
        if (!cfg.isFilterAudioParticles()) {
            return;
        }
        WrapperPlayServerBlockBreakAnimation wrapper = new WrapperPlayServerBlockBreakAnimation(event);
        int breakerId = wrapper.getEntityId();
        if (breakerId != selfEntityId && isEntityHidden(observerId, breakerId, cfg)) {
            event.setCancelled(true);
            return;
        }
        Vector3i pos = wrapper.getBlockPosition();
        if (pos != null && !tracker.isPositionVisible(observerId,
                pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
                cfg.getAudioAlwaysVisibleDistance())) {
            event.setCancelled(true);
        }
    }

    private void handleSoundEffect(PacketSendEvent event, UUID observerId, CheatConfig cfg) {
        if (!cfg.isFilterAudioParticles()) {
            return;
        }
        Vector3i pos = new WrapperPlayServerSoundEffect(event).getEffectPosition();
        if (pos != null && !tracker.isPositionVisible(observerId,
                pos.getX() / 8.0D, pos.getY() / 8.0D, pos.getZ() / 8.0D,
                cfg.getAudioAlwaysVisibleDistance())) {
            event.setCancelled(true);
        }
    }

    private void handleWorldEffect(PacketSendEvent event, UUID observerId, CheatConfig cfg) {
        if (!cfg.isFilterAudioParticles()) {
            return;
        }
        WrapperPlayServerEffect wrapper = new WrapperPlayServerEffect(event);
        if (wrapper.isGlobalEvent()) {
            return;
        }
        Vector3i pos = wrapper.getPosition();
        if (pos != null && !tracker.isPositionVisible(observerId,
                pos.getX() + 0.5D, pos.getY() + 0.5D, pos.getZ() + 0.5D,
                cfg.getAudioAlwaysVisibleDistance())) {
            event.setCancelled(true);
        }
    }

    private void handleParticle(PacketSendEvent event, UUID observerId, CheatConfig cfg) {
        if (!cfg.isFilterAudioParticles()) {
            return;
        }
        Vector3d pos = new WrapperPlayServerParticle(event).getPosition();
        if (pos != null && !tracker.isPositionVisible(observerId,
                pos.getX(), pos.getY(), pos.getZ(), cfg.getAudioAlwaysVisibleDistance())) {
            event.setCancelled(true);
        }
    }

    private void handleSpawnExperienceOrb(PacketSendEvent event, UUID observerId, CheatConfig cfg) {
        if (!cfg.isHideItems()) {
            return;
        }
        WrapperPlayServerSpawnExperienceOrb wrapper = new WrapperPlayServerSpawnExperienceOrb(event);
        if (!tracker.isPositionVisible(observerId,
                wrapper.getX(), wrapper.getY(), wrapper.getZ(), cfg.getMinHideDistance())) {
            event.setCancelled(true);
        }
    }

    private void handleChunkData(PacketSendEvent event, User user, UUID observerId, CheatConfig cfg) {
        if (!cfg.isHideContainers() || !cfg.isFilterChunkBlockEntities()) {
            return;
        }
        WrapperPlayServerChunkData wrapper = new WrapperPlayServerChunkData(event);
        Column column = wrapper.getColumn();
        if (column == null) {
            return;
        }
        TileEntity[] tiles = column.getTileEntities();
        if (tiles == null || tiles.length == 0) {
            return;
        }
        int baseX = column.getX() << 4;
        int baseZ = column.getZ() << 4;
        boolean modified = false;

        for (TileEntity tile : tiles) {
            if (tile == null) {
                continue;
            }
            NBTCompound nbt = tile.getNBT();
            if (nbt == null || nbt.isEmpty()) {
                continue;
            }
            BlockEntityType beType = BlockEntityTypes.getById(user.getClientVersion(), tile.getType());
            if (beType == null || !SENSITIVE_BLOCK_ENTITIES.contains(beType)) {
                continue;
            }
            int wx = baseX + (tile.getX() & 15);
            int wz = baseZ + (tile.getZ() & 15);
            int wy = tile.getY();
            if (!tracker.isContainerVisible(observerId, wx, wy, wz)) {
                for (String key : SENSITIVE_NBT_KEYS) {
                    if (nbt.removeTag(key) != null) {
                        modified = true;
                    }
                }
            }
        }
        if (modified) {
            event.markForReEncode(true);
        }
    }

    private boolean isEntityHidden(UUID observerId, int entityId, CheatConfig cfg) {
        VisibilityTracker.EntityState target = tracker.findState(entityId);
        if (target == null || !tracker.shouldTrack(target, cfg)) {
            return false;
        }
        Boolean desired = tracker.desiredVisibility(observerId, entityId);
        if (desired != null) {
            return !desired;
        }
        return tracker.getClientState(observerId, entityId) == VisibilityTracker.ClientState.DESTROYED;
    }

    private boolean isPositionWithinMinHide(UUID observerId, Vector3d pos, CheatConfig cfg) {
        VisibilityTracker.ObserverState obs = tracker.getObserverState(observerId);
        if (obs == null || pos == null) {
            return false;
        }
        double dx = obs.eyeX - pos.getX();
        double dy = obs.eyeY - pos.getY();
        double dz = obs.eyeZ - pos.getZ();
        double minHide = cfg.getMinHideDistance();
        return ((dx * dx) + (dy * dy) + (dz * dz)) <= (minHide * minHide);
    }

    private static boolean isTrackedSpawnType(EntityType type, CheatConfig cfg) {
        if (type == null) {
            return false;
        }
        if (type == EntityTypes.PLAYER) {
            return cfg.isHidePlayers();
        }
        if (type == EntityTypes.ITEM) {
            return cfg.isHideItems();
        }
        if (type == EntityTypes.ARMOR_STAND) {
            return cfg.isHideArmorStands();
        }
        if (type == EntityTypes.ITEM_FRAME || type == EntityTypes.GLOW_ITEM_FRAME) {
            return cfg.isHideItemFrames();
        }
        if (type == EntityTypes.CHEST_MINECART) {
            return cfg.isHideChestMinecarts();
        }
        return cfg.isHideMobs() && EntityTypes.isTypeInstanceOf(type, EntityTypes.LIVINGENTITY);
    }

    private static boolean isHandledPacket(PacketType.Play.Server type) {
        return switch (type) {
            case SPAWN_ENTITY,
                 SPAWN_EXPERIENCE_ORB,
                 ENTITY_METADATA,
                 ENTITY_EQUIPMENT,
                 ENTITY_RELATIVE_MOVE,
                 ENTITY_RELATIVE_MOVE_AND_ROTATION,
                 ENTITY_ROTATION,
                 ENTITY_TELEPORT,
                 ENTITY_POSITION_SYNC,
                 ENTITY_HEAD_LOOK,
                 ENTITY_VELOCITY,
                 ENTITY_EFFECT,
                 REMOVE_ENTITY_EFFECT,
                 UPDATE_ATTRIBUTES,
                 SET_PASSENGERS,
                 ATTACH_ENTITY,
                 ENTITY_STATUS,
                 ENTITY_ANIMATION,
                 HURT_ANIMATION,
                 DAMAGE_EVENT,
                 ENTITY_SOUND_EFFECT,
                 COLLECT_ITEM,
                 BLOCK_ACTION,
                 BLOCK_BREAK_ANIMATION,
                 BLOCK_ENTITY_DATA,
                 SOUND_EFFECT,
                 EFFECT,
                 PARTICLE,
                 CHUNK_DATA -> true;
            default -> false;
        };
    }

    public void forget(UUID observer) {
        tracker.forgetObserverState(observer);
    }
}
