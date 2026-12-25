package com.bakicode.antiespfreecam.bridge;

import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.PacketEventsAPI;
import com.github.retrooper.packetevents.event.PacketListener;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * External PacketEvents 2.x lifecycle guard.
 *
 * <p>Strictly treats PacketEvents as an externally managed plugin dependency: this class NEVER
 * invokes {@code PacketEvents.setAPI(...)}, {@code load()}, {@code init()}, or
 * {@code terminate()}. It only checks {@code PacketEvents.getAPI() != null && isInitialized()},
 * registers listeners during {@code onEnable()}, and unregisters them cleanly in
 * {@code onDisable()}.</p>
 */
public final class PacketEventsGuard {

    private final Supplier<PacketEventsAPI<?>> apiSupplier;
    private final List<PacketListenerCommon> registeredListeners = new ArrayList<>();

    public PacketEventsGuard() {
        this(PacketEvents::getAPI);
    }

    /** Visible for testing with custom or mocked PacketEventsAPI suppliers. */
    public PacketEventsGuard(Supplier<PacketEventsAPI<?>> apiSupplier) {
        this.apiSupplier = Objects.requireNonNull(apiSupplier, "apiSupplier");
    }

    /**
     * Returns {@code true} only when the external PacketEvents singleton exists and is initialized.
     */
    public boolean isReady() {
        PacketEventsAPI<?> api = safeGetApi();
        return api != null && api.isInitialized();
    }

    /**
     * Registers a {@link PacketListener} if and only if PacketEvents is initialized.
     *
     * @return {@code true} if the listener was registered
     */
    public synchronized boolean registerListener(PacketListener listener, PacketListenerPriority priority) {
        if (listener == null || priority == null) {
            return false;
        }
        PacketEventsAPI<?> api = safeGetApi();
        if (api == null || !api.isInitialized()) {
            return false;
        }
        PacketListenerCommon handle = api.getEventManager().registerListener(listener, priority);
        if (handle != null) {
            registeredListeners.add(handle);
        }
        return true;
    }

    /**
     * Unregisters every listener registered through this guard without terminating PacketEvents.
     *
     * @return number of listeners unregistered
     */
    public synchronized int unregisterAll() {
        if (registeredListeners.isEmpty()) {
            return 0;
        }
        PacketEventsAPI<?> api = safeGetApi();
        int count = 0;
        if (api != null && api.isInitialized()) {
            for (PacketListenerCommon handle : registeredListeners) {
                try {
                    api.getEventManager().unregisterListener(handle);
                    count++;
                } catch (Throwable ignored) {
                    // Best-effort cleanup during shutdown.
                }
            }
        }
        registeredListeners.clear();
        return count;
    }

    public synchronized int getRegisteredListenerCount() {
        return registeredListeners.size();
    }

    /**
     * Sends a packet silently (bypassing our own outbound listener) if PacketEvents is ready.
     */
    public boolean sendPacketSilently(Player player, PacketWrapper<?> wrapper) {
        if (player == null || wrapper == null) {
            return false;
        }
        PacketEventsAPI<?> api = safeGetApi();
        if (api == null || !api.isInitialized()) {
            return false;
        }
        try {
            User user = api.getPlayerManager().getUser(player);
            if (user == null) {
                return false;
            }
            user.sendPacketSilently(wrapper);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public String getVersionString() {
        PacketEventsAPI<?> api = safeGetApi();
        if (api == null) {
            return "unavailable";
        }
        try {
            return api.getVersion() != null ? api.getVersion().toString() : "unknown";
        } catch (Throwable ignored) {
            return "unknown";
        }
    }

    public String getServerVersionName() {
        PacketEventsAPI<?> api = safeGetApi();
        if (api == null || !api.isInitialized()) {
            return "uninitialized";
        }
        try {
            if (api.getServerManager() != null && api.getServerManager().getVersion() != null) {
                return api.getServerManager().getVersion().getReleaseName();
            }
        } catch (Throwable ignored) {
            // Ignore when running against stub/older builds.
        }
        return "unknown";
    }

    private PacketEventsAPI<?> safeGetApi() {
        try {
            return apiSupplier.get();
        } catch (Throwable ignored) {
            return null;
        }
    }
}
