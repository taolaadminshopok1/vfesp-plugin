package com.bakicode.antiespfreecam;

import com.bakicode.antiespfreecam.bridge.PacketEventsGuard;
import com.bakicode.antiespfreecam.command.VfespCommand;
import com.bakicode.antiespfreecam.config.CheatConfig;
import com.bakicode.antiespfreecam.esp.BlockOpacityClassifier;
import com.bakicode.antiespfreecam.esp.OcclusionEngine;
import com.bakicode.antiespfreecam.esp.PacketHider;
import com.bakicode.antiespfreecam.esp.RehydrationHandler;
import com.bakicode.antiespfreecam.esp.VisibilityCache;
import com.bakicode.antiespfreecam.esp.VisibilityTracker;
import com.bakicode.antiespfreecam.esp.WorldBlockCache;
import com.bakicode.antiespfreecam.freecam.FreecamAlertManager;
import com.bakicode.antiespfreecam.freecam.FreecamLineOfSightCheck;
import com.bakicode.antiespfreecam.freecam.FreecamPacketListener;
import com.bakicode.antiespfreecam.freecam.FreecamReachCheck;
import com.destroystokyo.paper.event.entity.EntityRemoveFromWorldEvent;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import org.bukkit.block.Block;
import org.bukkit.block.BlockFace;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.AreaEffectCloud;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.Projectile;
import org.bukkit.entity.TNTPrimed;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.BlockBreakEvent;
import org.bukkit.event.block.BlockBurnEvent;
import org.bukkit.event.block.BlockExplodeEvent;
import org.bukkit.event.block.BlockFadeEvent;
import org.bukkit.event.block.BlockFormEvent;
import org.bukkit.event.block.BlockFromToEvent;
import org.bukkit.event.block.BlockGrowEvent;
import org.bukkit.event.block.BlockPistonExtendEvent;
import org.bukkit.event.block.BlockPistonRetractEvent;
import org.bukkit.event.block.BlockPlaceEvent;
import org.bukkit.event.block.BlockRedstoneEvent;
import org.bukkit.event.block.BlockSpreadEvent;
import org.bukkit.event.block.LeavesDecayEvent;
import org.bukkit.event.entity.EntityChangeBlockEvent;
import org.bukkit.event.entity.EntityDamageByEntityEvent;
import org.bukkit.event.entity.EntityDeathEvent;
import org.bukkit.event.entity.EntityExplodeEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.event.world.ChunkUnloadEvent;
import org.bukkit.event.world.WorldUnloadEvent;
import org.bukkit.plugin.PluginManager;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.projectiles.ProjectileSource;
import org.bukkit.scheduler.BukkitTask;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

/**
 * AntiESPFreecam v2.0.0 — Zero-GC PacketEvents 2.x Anti-ESP and Anti-Freecam plugin for
 * Paper/Purpur 1.21.x (Java 21).
 *
 * <p>Uses PacketEvents strictly as an external dependency: never invokes
 * {@code PacketEvents.setAPI()}, {@code load()}, {@code init()}, or {@code terminate()}.</p>
 */
public final class AntiESPFreecam extends JavaPlugin implements Listener {

    private static final BlockFace[] CARDINAL_FACES = {
            BlockFace.NORTH, BlockFace.SOUTH, BlockFace.EAST, BlockFace.WEST, BlockFace.UP, BlockFace.DOWN
    };

    private final AtomicReference<CheatConfig> configRef = new AtomicReference<>();
    private PacketEventsGuard packetEventsGuard;
    private VisibilityTracker tracker;
    private PacketHider packetHider;
    private RehydrationHandler rehydrationHandler;
    private FreecamAlertManager alertManager;
    private FreecamReachCheck reachCheck;
    private FreecamLineOfSightCheck lineOfSightCheck;
    private FreecamPacketListener freecamListener;

    private BukkitTask updateTask;
    private BukkitTask cacheTask;
    private long tickCounter = 0L;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        CheatConfig initial = CheatConfig.load(getConfig());
        configRef.set(initial);

        this.packetEventsGuard = new PacketEventsGuard();
        if (!packetEventsGuard.isReady()) {
            getLogger().severe("PacketEvents 2.x is not initialized or missing; disabling AntiESPFreecam.");
            getServer().getPluginManager().disablePlugin(this);
            return;
        }

        // Anti-ESP engine
        this.tracker = new VisibilityTracker(configRef);
        this.rehydrationHandler = new RehydrationHandler(this, configRef, tracker, packetEventsGuard);
        this.packetHider = new PacketHider(configRef, tracker);

        // Anti-Freecam engine (shares WorldBlockCache & VoxelDDA, strictly Netty-safe)
        this.alertManager = new FreecamAlertManager(this, configRef);
        this.reachCheck = new FreecamReachCheck(configRef, alertManager);
        this.lineOfSightCheck = new FreecamLineOfSightCheck(configRef, tracker.getOcclusion(), alertManager);
        this.freecamListener = new FreecamPacketListener(configRef, tracker, reachCheck, lineOfSightCheck);

        // Register external PacketEvents listeners (never call setAPI/load/init/terminate)
        packetEventsGuard.registerListener(packetHider, PacketListenerPriority.LOW);
        packetEventsGuard.registerListener(freecamListener, PacketListenerPriority.LOW);

        // Register commands & tab-completer
        VfespCommand cmd = new VfespCommand(this);
        PluginCommand vfespCmd = getCommand("vfesp");
        if (vfespCmd != null) {
            vfespCmd.setExecutor(cmd);
            vfespCmd.setTabCompleter(cmd);
        }

        getServer().getPluginManager().registerEvents(this, this);
        startTasks();
        logStartupReport(initial);
    }

    @Override
    public void onDisable() {
        if (updateTask != null) {
            updateTask.cancel();
            updateTask = null;
        }
        if (cacheTask != null) {
            cacheTask.cancel();
            cacheTask = null;
        }
        if (rehydrationHandler != null) {
            for (Player online : getServer().getOnlinePlayers()) {
                rehydrationHandler.restoreAll(online);
            }
        }
        if (packetEventsGuard != null) {
            packetEventsGuard.unregisterAll();
        }
        if (tracker != null) {
            tracker.shutdown();
        }
        getLogger().info("AntiESPFreecam disabled cleanly.");
    }

    private void logStartupReport(CheatConfig cfg) {
        PluginManager pm = getServer().getPluginManager();
        String hooks = "VNIAC=" + (pm.isPluginEnabled("VNIAC") ? "yes" : "no")
                + " AntiXag=" + (pm.isPluginEnabled("AntiXag") ? "yes" : "no")
                + " Floodgate=" + (pm.isPluginEnabled("floodgate") ? "yes" : "no")
                + " ViaVersion=" + (pm.isPluginEnabled("ViaVersion") ? "yes" : "no");
        String report = String.join("\n",
                "================ AntiESPFreecam v" + getPluginMeta().getVersion() + " ================",
                "  Backend     : PacketEvents " + packetEventsGuard.getVersionString()
                        + " (protocol " + packetEventsGuard.getServerVersionName()
                        + ", listeners=" + packetEventsGuard.getRegisteredListenerCount() + ")",
                "  Engines     : ESP=" + cfg.isEspEnabled()
                        + " | Freecam=" + cfg.isFreecamEnabled()
                        + " | MetadataSpoof=" + cfg.isMetadataSpoofEnabled()
                        + " | Lang=" + cfg.getLanguage(),
                "  PvP Safety  : minHide=" + cfg.getMinHideDistance() + "m"
                        + " | combatGrace=" + cfg.getCombatGraceTicks() + "t"
                        + " | peekLead=" + cfg.getPeekLeadMs() + "ms",
                "  Throttle    : adaptive=" + cfg.isAdaptiveMsptThrottle()
                        + " (threshold=" + cfg.getMsptThreshold() + "ms, intervals="
                        + cfg.getScanIntervalBaseTicks() + "/"
                        + cfg.getScanIntervalElevatedTicks() + "/"
                        + cfg.getScanIntervalCriticalTicks() + "t)",
                "  Coexistence : " + hooks,
                "======================================================"
        );
        getLogger().info("\n" + report);
    }

    /* ------------------------------------------------------------------ */
    /* Scheduled main-thread tasks                                         */
    /* ------------------------------------------------------------------ */

    private void startTasks() {
        this.updateTask = getServer().getScheduler().runTaskTimer(this, this::updateAll, 1L, 1L);
        this.cacheTask = getServer().getScheduler().runTaskTimer(this, this::purgeCaches, 20L * 10L, 20L * 5L);
    }

    private void updateAll() {
        tickCounter++;
        double mspt = readAverageTickTimeMs();
        tracker.tickAll(getServer().getOnlinePlayers(), tickCounter, mspt);
        rehydrationHandler.apply();
    }

    private double readAverageTickTimeMs() {
        try {
            return getServer().getAverageTickTime();
        } catch (Throwable ignored) {
            return 0.0D;
        }
    }

    private void purgeCaches() {
        CheatConfig cfg = configRef.get();
        tracker.pruneStaleEntities();
        tracker.getOcclusion().pruneStaleSections(cfg.getSnapshotStaleCleanupSeconds() * 1000L);
        alertManager.pruneStale();
    }

    /* ------------------------------------------------------------------ */
    /* Combat grace tracking (PvP & VNIAC coexistence safety)              */
    /* ------------------------------------------------------------------ */

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityDamageByEntity(EntityDamageByEntityEvent event) {
        Player victim = (event.getEntity() instanceof Player p) ? p : null;
        Player attacker = resolvePlayerAttacker(event.getDamager());
        if (victim == null && attacker == null) {
            return;
        }
        if (attacker != null && victim != null) {
            tracker.getCombatTracker().recordPairCombat(attacker.getUniqueId(), victim.getUniqueId(), tickCounter);
        } else if (victim != null) {
            tracker.getCombatTracker().recordCombat(victim.getUniqueId(), tickCounter);
        } else {
            tracker.getCombatTracker().recordCombat(attacker.getUniqueId(), tickCounter);
        }
    }

    private static Player resolvePlayerAttacker(Entity damager) {
        if (damager instanceof Player player) {
            return player;
        }
        if (damager instanceof Projectile projectile) {
            ProjectileSource shooter = projectile.getShooter();
            if (shooter instanceof Player player) {
                return player;
            }
        }
        if (damager instanceof AreaEffectCloud cloud) {
            ProjectileSource source = cloud.getSource();
            if (source instanceof Player player) {
                return player;
            }
        }
        if (damager instanceof TNTPrimed tnt && tnt.getSource() instanceof Player player) {
            return player;
        }
        return null;
    }

    /* ------------------------------------------------------------------ */
    /* Player & Entity lifecycle events                                    */
    /* ------------------------------------------------------------------ */

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent event) {
        Player player = event.getPlayer();
        tracker.updateObserver(player);
        tracker.updateEntity(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onQuit(PlayerQuitEvent event) {
        UUID uuid = event.getPlayer().getUniqueId();
        tracker.removeObserver(uuid);
        tracker.removeEntity(event.getPlayer());
        rehydrationHandler.onQuit(uuid);
        rehydrationHandler.forgetEntity(uuid);
        alertManager.clear(uuid);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent event) {
        Player player = event.getPlayer();
        tracker.resetObserverForWorldChange(player.getUniqueId());
        tracker.updateObserver(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent event) {
        Player player = event.getPlayer();
        rehydrationHandler.restoreAll(player);
        tracker.resetObserverForWorldChange(player.getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldChange(PlayerChangedWorldEvent event) {
        Player player = event.getPlayer();
        rehydrationHandler.restoreAll(player);
        tracker.resetObserverForWorldChange(player.getUniqueId());
        tracker.updateObserver(player);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityDeath(EntityDeathEvent event) {
        tracker.removeEntity(event.getEntity());
        rehydrationHandler.forgetEntity(event.getEntity().getUniqueId());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onEntityRemove(EntityRemoveFromWorldEvent event) {
        tracker.removeEntity(event.getEntity());
        rehydrationHandler.forgetEntity(event.getEntity().getUniqueId());
    }

    /* ------------------------------------------------------------------ */
    /* Block mutation & chunk/world lifecycle -> WorldBlockCache updates   */
    /* ------------------------------------------------------------------ */

    private void updateBlockCleared(Block block) {
        if (block != null) {
            tracker.getOcclusion().updateBlock(
                    block.getWorld().getUID(), block.getX(), block.getY(), block.getZ(),
                    WorldBlockCache.TRANSPARENT);
        }
    }

    private void updateBlockLive(Block block) {
        if (block != null) {
            byte opacity = BlockOpacityClassifier.classify(block);
            tracker.getOcclusion().updateBlock(
                    block.getWorld().getUID(), block.getX(), block.getY(), block.getZ(), opacity);
        }
    }

    private void markDirty(Block block) {
        if (block != null) {
            tracker.getOcclusion().markBlockDirty(
                    block.getWorld().getUID(), block.getX(), block.getY(), block.getZ());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBreak(BlockBreakEvent event) {
        updateBlockCleared(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockPlace(BlockPlaceEvent event) {
        updateBlockLive(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockBurn(BlockBurnEvent event) {
        updateBlockCleared(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onDoorToggle(PlayerInteractEvent event) {
        Block block = event.getClickedBlock();
        if (block != null && block.getType().name().endsWith("_DOOR")) {
            markDirty(block);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRedstoneDoor(BlockRedstoneEvent event) {
        boolean wasOn = event.getOldCurrent() > 0;
        boolean nowOn = event.getNewCurrent() > 0;
        if (wasOn == nowOn) {
            return;
        }
        Block source = event.getBlock();
        if (source.getType().name().endsWith("_DOOR")) {
            markDirty(source);
        }
        for (BlockFace face : CARDINAL_FACES) {
            Block neighbor = source.getRelative(face);
            if (neighbor.getType().name().endsWith("_DOOR")) {
                markDirty(neighbor);
            }
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockExplode(BlockExplodeEvent event) {
        for (Block block : event.blockList()) {
            updateBlockCleared(block);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityExplode(EntityExplodeEvent event) {
        for (Block block : event.blockList()) {
            updateBlockCleared(block);
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonExtend(BlockPistonExtendEvent event) {
        BlockFace dir = event.getDirection();
        markDirty(event.getBlock());
        markDirty(event.getBlock().getRelative(dir));
        for (Block b : event.getBlocks()) {
            markDirty(b);
            markDirty(b.getRelative(dir));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onPistonRetract(BlockPistonRetractEvent event) {
        BlockFace dir = event.getDirection();
        markDirty(event.getBlock());
        for (Block b : event.getBlocks()) {
            markDirty(b);
            markDirty(b.getRelative(dir));
        }
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFromTo(BlockFromToEvent event) {
        markDirty(event.getBlock());
        markDirty(event.getToBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockFade(BlockFadeEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockForm(BlockFormEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockGrow(BlockGrowEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onBlockSpread(BlockSpreadEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onLeavesDecay(LeavesDecayEvent event) {
        updateBlockCleared(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onEntityChangeBlock(EntityChangeBlockEvent event) {
        markDirty(event.getBlock());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onChunkUnload(ChunkUnloadEvent event) {
        tracker.getOcclusion().unloadChunk(
                event.getWorld().getUID(), event.getChunk().getX(), event.getChunk().getZ());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorldUnload(WorldUnloadEvent event) {
        tracker.getOcclusion().unloadWorld(event.getWorld().getUID());
    }

    /* ------------------------------------------------------------------ */
    /* Accessors, Hot Reload, and World Toggle                             */
    /* ------------------------------------------------------------------ */

    public CheatConfig getCheatConfig() { return configRef.get(); }
    public PacketEventsGuard getPacketEventsGuard() { return packetEventsGuard; }
    public VisibilityTracker getTracker() { return tracker; }
    public RehydrationHandler getRehydrationHandler() { return rehydrationHandler; }
    public VisibilityCache getVisibilityCache() { return tracker.getCache(); }
    public OcclusionEngine getOcclusionEngine() { return tracker.getOcclusion(); }
    public FreecamReachCheck getReachCheck() { return reachCheck; }
    public FreecamLineOfSightCheck getLineOfSightCheck() { return lineOfSightCheck; }

    public CheatConfig reload() {
        reloadConfig();
        CheatConfig updated = CheatConfig.load(getConfig());
        configRef.set(updated);
        if (!updated.isEspEnabled() && rehydrationHandler != null) {
            for (Player online : getServer().getOnlinePlayers()) {
                rehydrationHandler.restoreAll(online);
            }
        }
        getLogger().info("Configuration reloaded (ESP=" + updated.isEspEnabled()
                + ", Freecam=" + updated.isFreecamEnabled()
                + ", MetadataSpoof=" + updated.isMetadataSpoofEnabled() + ").");
        return updated;
    }

    /**
     * Toggles Anti-ESP/Freecam in the given world and persists {@code exempt.blocked-worlds}.
     *
     * @return {@code true} if the world is now disabled (blocked), {@code false} if enabled
     */
    public boolean toggleWorld(String worldName) {
        CheatConfig updated = configRef.updateAndGet(cfg -> cfg.withWorldToggled(worldName));
        getConfig().set("exempt.blocked-worlds", updated.getBlockedWorldList());
        saveConfig();

        boolean nowBlocked = updated.isWorldBlocked(worldName);
        if (nowBlocked && rehydrationHandler != null) {
            rehydrationHandler.restoreWorld(worldName);
        }
        return nowBlocked;
    }
}
