package com.bakicode.antiespfreecam.freecam;

import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.esp.VisibilityTracker;
import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.packettype.PacketTypeCommon;
import com.github.retrooper.packetevents.protocol.player.DiggingAction;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3i;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerBlockPlacement;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerDigging;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * PacketEvents 2.x inbound packet listener for Anti-Freecam.
 *
 * <p>Validates {@code PLAYER_BLOCK_PLACEMENT} (container opens, lever/button clicks, block
 * placements), {@code PLAYER_DIGGING} (start/cancel/finish dig only — ignoring drop/swap/release),
 * and {@code INTERACT_ENTITY} strictly on Netty with zero Bukkit API calls.</p>
 */
public final class FreecamPacketListener implements PacketListener {

    private final AtomicReference<CheatConfig> configRef;
    private final VisibilityTracker tracker;
    private final FreecamReachCheck reachCheck;
    private final FreecamLineOfSightCheck losCheck;

    public FreecamPacketListener(AtomicReference<CheatConfig> configRef,
                                 VisibilityTracker tracker,
                                 FreecamReachCheck reachCheck,
                                 FreecamLineOfSightCheck losCheck) {
        this.configRef = configRef;
        this.tracker = tracker;
        this.reachCheck = reachCheck;
        this.losCheck = losCheck;
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        if (event.isCancelled()) {
            return;
        }
        PacketTypeCommon type = event.getPacketType();
        if (type != PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT
                && type != PacketType.Play.Client.PLAYER_DIGGING
                && type != PacketType.Play.Client.INTERACT_ENTITY) {
            return;
        }

        CheatConfig cfg = configRef.get();
        if (!cfg.isFreecamEnabled()) {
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
        VisibilityTracker.ObserverState observer = tracker.getObserverState(observerId);
        if (observer == null || observer.exempt) {
            return;
        }

        try {
            if (type == PacketType.Play.Client.PLAYER_DIGGING) {
                WrapperPlayClientPlayerDigging wrapper = new WrapperPlayClientPlayerDigging(event);
                DiggingAction action = wrapper.getAction();
                if (action != DiggingAction.START_DIGGING
                        && action != DiggingAction.CANCELLED_DIGGING
                        && action != DiggingAction.FINISHED_DIGGING) {
                    return;
                }
                handleBlockInteraction(event, observer, wrapper.getBlockPosition());
                return;
            }

            if (type == PacketType.Play.Client.PLAYER_BLOCK_PLACEMENT) {
                WrapperPlayClientPlayerBlockPlacement wrapper = new WrapperPlayClientPlayerBlockPlacement(event);
                handleBlockInteraction(event, observer, wrapper.getBlockPosition());
                return;
            }

            if (type == PacketType.Play.Client.INTERACT_ENTITY) {
                WrapperPlayClientInteractEntity wrapper = new WrapperPlayClientInteractEntity(event);
                handleEntityInteraction(event, observer, wrapper.getEntityId());
            }
        } catch (Throwable ignored) {
            // Never disrupt Netty pipeline on malformed client packets.
        }
    }

    private void handleBlockInteraction(PacketReceiveEvent event,
                                        VisibilityTracker.ObserverState observer,
                                        Vector3i position) {
        if (position == null) {
            return;
        }
        int bx = position.getX();
        int by = position.getY();
        int bz = position.getZ();

        if (!reachCheck.checkBlock(observer, bx, by, bz)) {
            event.setCancelled(true);
            return;
        }
        if (!losCheck.checkBlock(observer, bx, by, bz)) {
            event.setCancelled(true);
        }
    }

    private void handleEntityInteraction(PacketReceiveEvent event,
                                         VisibilityTracker.ObserverState observer,
                                         int entityId) {
        if (entityId == observer.entityId) {
            return;
        }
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
}
