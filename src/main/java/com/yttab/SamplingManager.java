package com.yttab;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * TPS / MSPT sampling manager.
 *
 * All values come from the server's own real data; nothing is estimated and no lower bound is clamped:
 *   - Folia family (your YTFolia, upstream Folia, any Folia fork):
 *       MSPT: reads Bukkit.getAverageTickTime() on the region tick thread. The upstream Folia
 *             Region-Threading-Base patch changes it to "return the average per-tick time of the
 *             current region over the last 5 seconds", so it is the real MSPT of that region.
 *       TPS : Bukkit.getRegionTPS(Location), returns 5s, 15s, 1m, 5m, 15m in that order;
 *             the 1-minute slot is used here (that is what the tps_1 name in the placeholders means).
 *   - Paper / Spigot / Leaves:
 *       MSPT: Bukkit.getAverageTickTime(); TPS: Bukkit.getTPS()[0]. Both are real server-wide values.
 *
 * Sampling schedule:
 *   - one task per online player, bound to the player's region thread and following the player across regions;
 *   - one task per world, bound to the region containing the world spawn, so there is real data even with no players online;
 *   - reads prefer the sample from the player's own region, and fall back to the global average when it is stale or missing;
 *   - when nothing can be read, returns "-" instead of inventing 20.0 / 50.00.
 */
public class SamplingManager {

    /** A sample older than this is considered stale */
    private static final long STALE_NANOS = 5_000_000_000L;
    /** Sampling period: 20 ticks = 1 second */
    private static final long PERIOD_TICKS = 20L;
    /** Value shown when there is no sample (means "temporarily unavailable", not fake data) */
    private static final String UNKNOWN = "-";

    private final YTtab plugin;

    private final Map<UUID, RegionSample> playerSamples = new ConcurrentHashMap<>();
    private final Map<String, RegionSample> worldSamples = new ConcurrentHashMap<>();

    private volatile double globalMspt = -1.0;
    private volatile double globalTps = -1.0;

    private SchedulerImpl.TaskHandle globalTask;

    private static final class RegionSample {
        volatile double mspt = -1.0;
        volatile double tps = -1.0;
        volatile long stamp = 0L;
        volatile SchedulerImpl.TaskHandle task;
    }

    public SamplingManager(YTtab plugin) {
        this.plugin = plugin;
    }

    // ==================== Start / stop ====================

    /** Start world sampling and the global aggregation task */
    public void start() {
        SchedulerImpl scheduler = plugin.getScheduler();
        if (scheduler == null) return;

        for (World world : Bukkit.getWorlds()) {
            startWorldSampling(world);
        }
        globalTask = scheduler.runSyncTimer(this::refreshGlobal, PERIOD_TICKS, PERIOD_TICKS);
    }

    /** Attach a sampling task for the region containing a world's spawn (also called when a world loads later) */
    public void startWorldSampling(World world) {
        if (world == null) return;
        SchedulerImpl scheduler = plugin.getScheduler();
        if (scheduler == null) return;

        RegionSample sample = worldSamples.computeIfAbsent(world.getName(), k -> new RegionSample());
        if (sample.task != null) return;

        Location spawn = world.getSpawnLocation();
        sample.task = scheduler.runAtChunkTimer(world, spawn.getBlockX() >> 4, spawn.getBlockZ() >> 4,
                () -> sampleRegion(sample, world::getSpawnLocation), PERIOD_TICKS, PERIOD_TICKS);
    }

    /** Attach a sampling task for the player's current region */
    public void startPlayerSampling(Player player) {
        if (player == null) return;
        SchedulerImpl scheduler = plugin.getScheduler();
        if (scheduler == null) return;

        RegionSample sample = playerSamples.computeIfAbsent(player.getUniqueId(), k -> new RegionSample());
        if (sample.task != null) sample.task.cancel();
        sample.mspt = -1.0;
        sample.tps = -1.0;
        sample.stamp = 0L;

        sample.task = scheduler.runForPlayerTimer(player, () -> {
            sampleRegion(sample, player::getLocation);
            YTFoliaRegionHook.sample(player);   // also sample region MSPT/TPS/load/id (used by %yttab_region_*%)
        }, PERIOD_TICKS, PERIOD_TICKS);
    }

    public void stopPlayerSampling(Player player) {
        if (player == null) return;
        YTFoliaRegionHook.forget(player.getUniqueId());
        RegionSample sample = playerSamples.remove(player.getUniqueId());
        if (sample != null && sample.task != null) sample.task.cancel();
    }

    public void shutdown() {
        if (globalTask != null) {
            globalTask.cancel();
            globalTask = null;
        }
        for (RegionSample s : playerSamples.values()) {
            if (s.task != null) s.task.cancel();
        }
        for (RegionSample s : worldSamples.values()) {
            if (s.task != null) s.task.cancel();
        }
        playerSamples.clear();
        worldSamples.clear();
    }

    // ==================== Sampling core ====================

    /**
     * Runs on the tick thread of the region the sample belongs to:
     * MSPT can only be read on this thread, and TPS is updated alongside it.
     */
    private void sampleRegion(RegionSample sample, Supplier<Location> location) {
        try {
            double mspt = Bukkit.getAverageTickTime();
            if (!Double.isNaN(mspt) && mspt >= 0.0) {
                sample.mspt = mspt;
                sample.stamp = System.nanoTime();
            }
        } catch (Throwable ignored) {
            // On Folia, leaving the region thread throws UnsupportedOperationException; keep the last real value
        }

        try {
            double[] arr = invokeGetRegionTPS(location == null ? null : location.get());
            if (arr != null && arr.length > 2) {
                sample.tps = arr[2];
            } else if (arr == null && !plugin.getScheduler().isFolia()) {
                double[] server = Bukkit.getServer().getTPS();
                if (server.length > 0) sample.tps = server[0];
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * Aggregates the global MSPT / TPS once per second.
     * Only regions with players are counted first — those regions actually affect gameplay; when there is no
     * player sample at all, fall back to the world spawn regions. This also avoids counting the same region twice.
     */
    private void refreshGlobal() {
        long now = System.nanoTime();

        double[] playerAvg = average(playerSamples.values(), now);
        double[] worldAvg = average(worldSamples.values(), now);

        double[] picked = playerAvg[1] > 0 ? playerAvg : worldAvg;

        if (picked[1] > 0) globalMspt = picked[0];
        if (picked[3] > 0) globalTps = picked[2];
    }

    /** Returns [mspt average, mspt count, tps average, tps count], counting only fresh samples */
    private static double[] average(java.util.Collection<RegionSample> samples, long now) {
        double[] acc = new double[4];
        for (RegionSample s : samples) {
            if (now - s.stamp > STALE_NANOS) continue;
            if (s.mspt >= 0.0 && !Double.isNaN(s.mspt)) {
                acc[0] += s.mspt;
                acc[1]++;
            }
            if (s.tps >= 0.0 && !Double.isNaN(s.tps)) {
                acc[2] += s.tps;
                acc[3]++;
            }
        }
        if (acc[1] > 0) acc[0] = acc[0] / acc[1];
        if (acc[3] > 0) acc[2] = acc[2] / acc[3];
        return acc;
    }

    private static boolean fresh(RegionSample s, long now) {
        return s != null && s.stamp > 0L && (now - s.stamp) <= STALE_NANOS;
    }

    // ==================== External reads ====================

    /** TPS of the player's region (per region on Folia; server-wide on Paper) */
    public String getPlayerRegionTps(Player player) {
        if (player == null || !player.isOnline()) return UNKNOWN;
        SchedulerImpl scheduler = plugin.getScheduler();
        if (scheduler == null) return UNKNOWN;

        if (!scheduler.isFolia()) {
            double[] arr = Bukkit.getServer().getTPS();
            if (arr.length > 0) return formatTps(arr[0]);
            return UNKNOWN;
        }

        long now = System.nanoTime();
        RegionSample s = playerSamples.get(player.getUniqueId());
        if (fresh(s, now) && s.tps >= 0.0 && !Double.isNaN(s.tps)) {
            return formatTps(s.tps);
        }

        // Sample not ready yet (player just joined): read once directly, fall back to global if that fails
        double[] arr = invokeGetRegionTPS(player.getLocation());
        if (arr != null && arr.length > 2) return formatTps(arr[2]);
        if (globalTps >= 0.0) return formatTps(globalTps);
        return UNKNOWN;
    }

    /** MSPT of the player's region (per region on Folia; server-wide on Paper) */
    public String getPlayerRegionMspt(Player player) {
        if (player == null || !player.isOnline()) return UNKNOWN;
        SchedulerImpl scheduler = plugin.getScheduler();
        if (scheduler == null) return UNKNOWN;

        if (!scheduler.isFolia()) {
            return formatMspt(Bukkit.getAverageTickTime());
        }

        long now = System.nanoTime();
        RegionSample s = playerSamples.get(player.getUniqueId());
        if (fresh(s, now) && s.mspt >= 0.0 && !Double.isNaN(s.mspt)) {
            return formatMspt(s.mspt);
        }
        if (globalMspt >= 0.0 && !Double.isNaN(globalMspt)) return formatMspt(globalMspt);
        return UNKNOWN;
    }

    /** Global TPS */
    public String getTps() {
        SchedulerImpl scheduler = plugin.getScheduler();
        if (scheduler != null && !scheduler.isFolia()) {
            double[] arr = Bukkit.getServer().getTPS();
            if (arr.length > 0) return formatTps(arr[0]);
            return UNKNOWN;
        }
        if (globalTps >= 0.0 && !Double.isNaN(globalTps)) return formatTps(globalTps);

        // No samples yet (plugin just enabled): read the spawn of the first world directly
        for (World world : Bukkit.getWorlds()) {
            double[] arr = invokeGetRegionTPS(world.getSpawnLocation());
            if (arr != null && arr.length > 2) return formatTps(arr[2]);
        }
        return UNKNOWN;
    }

    /** Global MSPT: average over all fresh samples (player regions + world spawn regions) */
    public String getMspt() {
        SchedulerImpl scheduler = plugin.getScheduler();
        if (scheduler != null && !scheduler.isFolia()) {
            return formatMspt(Bukkit.getAverageTickTime());
        }
        if (globalMspt >= 0.0 && !Double.isNaN(globalMspt)) return formatMspt(globalMspt);
        return UNKNOWN;
    }

    // ==================== Utilities ====================

    private static String formatTps(double tps) {
        if (Double.isNaN(tps) || tps < 0.0) return UNKNOWN;
        return String.format("%.1f", Math.min(20.0, tps));
    }

    private static String formatMspt(double mspt) {
        if (Double.isNaN(mspt) || mspt < 0.0) return UNKNOWN;
        return String.format("%.2f", mspt);
    }

    /** Folia's region TPS API; returns null on non-Folia servers */
    private static double[] invokeGetRegionTPS(Location loc) {
        if (loc == null) return null;
        try {
            Method m = Bukkit.class.getMethod("getRegionTPS", Location.class);
            Object result = m.invoke(null, loc);
            if (result instanceof double[]) return (double[]) result;
        } catch (Throwable ignored) {
        }
        return null;
    }
}
