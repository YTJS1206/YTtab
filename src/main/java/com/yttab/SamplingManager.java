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
 * TPS / MSPT 采样管理器。
 *
 * 取值全部来自服务端自身的真实数据，没有估算、也没有下限夹逼：
 *   - Folia 系（你的 YTFolia、上游 Folia、任何 Folia 分支）：
 *       MSPT：在区域 tick 线程里读 Bukkit.getAverageTickTime()。上游 Folia 的
 *             Region-Threading-Base 补丁把它改成了「返回当前区域最近 5 秒平均的
 *             每 tick 耗时」，所以拿到的是那个区域的真实 MSPT。
 *       TPS ：Bukkit.getRegionTPS(Location)，返回顺序是 5s、15s、1m、5m、15m，
 *             这里取 1 分钟段（占位符名字里的 tps_1 就是这个意思）。
 *   - Paper / Spigot / Leaves：
 *       MSPT：Bukkit.getAverageTickTime()；TPS：Bukkit.getTPS()[0]。都是整服真值。
 *
 * 采样安排：
 *   - 每个在线玩家一个任务，挂在玩家所在区域线程上，玩家换区域时任务跟着走；
 *   - 每个世界一个任务，挂在世界出生点所在区域上，这样没有玩家在线时也有真值；
 *   - 取值时优先用玩家自己区域的样本，样本过期或缺失时退回全局平均；
 *   - 读不到就返回 "-"，不编造 20.0 / 50.00。
 */
public class SamplingManager {

    /** 样本超过这个时间没被刷新就视为过期 */
    private static final long STALE_NANOS = 5_000_000_000L;
    /** 采样周期：20 tick = 1 秒 */
    private static final long PERIOD_TICKS = 20L;
    /** 没有样本时对外显示的值（表示"暂时读不到"，不是假数据） */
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

    // ==================== 启动 / 停止 ====================

    /** 启动世界采样与全局汇总任务 */
    public void start() {
        SchedulerImpl scheduler = plugin.getScheduler();
        if (scheduler == null) return;

        for (World world : Bukkit.getWorlds()) {
            startWorldSampling(world);
        }
        globalTask = scheduler.runSyncTimer(this::refreshGlobal, PERIOD_TICKS, PERIOD_TICKS);
    }

    /** 给一个世界挂上出生点所在区域的采样任务（世界后加载时也会调） */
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

    /** 给一个玩家挂上其所在区域的采样任务 */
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
            YTFoliaRegionHook.sample(player);   // 顺带采区域 MSPT/TPS/负载/编号（给 %yttab_region_*% 用）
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

    // ==================== 采样本体 ====================

    /**
     * 在样本所属区域的 tick 线程上执行：
     * MSPT 只能在这个线程读，TPS 顺手一起更新。
     */
    private void sampleRegion(RegionSample sample, Supplier<Location> location) {
        try {
            double mspt = Bukkit.getAverageTickTime();
            if (!Double.isNaN(mspt) && mspt >= 0.0) {
                sample.mspt = mspt;
                sample.stamp = System.nanoTime();
            }
        } catch (Throwable ignored) {
            // Folia 上离开区域线程会抛 UnsupportedOperationException；保留上一个真实值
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
     * 每秒汇总一次全局 MSPT / TPS。
     * 优先只统计"有玩家的区域"——玩家所在区域才是真正影响体验的区域；一个玩家样本都没有时
     * 退回各世界出生点区域。这样也不会因为同一个区域既被玩家采到、又被世界出生点采到而重复计数。
     */
    private void refreshGlobal() {
        long now = System.nanoTime();

        double[] playerAvg = average(playerSamples.values(), now);
        double[] worldAvg = average(worldSamples.values(), now);

        double[] picked = playerAvg[1] > 0 ? playerAvg : worldAvg;

        if (picked[1] > 0) globalMspt = picked[0];
        if (picked[3] > 0) globalTps = picked[2];
    }

    /** 返回 [mspt 平均, mspt 个数, tps 平均, tps 个数]，只统计新鲜样本 */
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

    // ==================== 对外取值 ====================

    /** 玩家所在区域的 TPS（Folia 按区域；Paper 走整服） */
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

        // 样本还没到（玩家刚进服）时直接现读一次，读不到就退回全局
        double[] arr = invokeGetRegionTPS(player.getLocation());
        if (arr != null && arr.length > 2) return formatTps(arr[2]);
        if (globalTps >= 0.0) return formatTps(globalTps);
        return UNKNOWN;
    }

    /** 玩家所在区域的 MSPT（Folia 按区域；Paper 走整服） */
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

    /** 全局 TPS */
    public String getTps() {
        SchedulerImpl scheduler = plugin.getScheduler();
        if (scheduler != null && !scheduler.isFolia()) {
            double[] arr = Bukkit.getServer().getTPS();
            if (arr.length > 0) return formatTps(arr[0]);
            return UNKNOWN;
        }
        if (globalTps >= 0.0 && !Double.isNaN(globalTps)) return formatTps(globalTps);

        // 还没有任何样本（插件刚启用）：现读一次第一个世界的出生点
        for (World world : Bukkit.getWorlds()) {
            double[] arr = invokeGetRegionTPS(world.getSpawnLocation());
            if (arr != null && arr.length > 2) return formatTps(arr[2]);
        }
        return UNKNOWN;
    }

    /** 全局 MSPT：所有新鲜样本（各玩家区域 + 各世界出生点区域）的平均 */
    public String getMspt() {
        SchedulerImpl scheduler = plugin.getScheduler();
        if (scheduler != null && !scheduler.isFolia()) {
            return formatMspt(Bukkit.getAverageTickTime());
        }
        if (globalMspt >= 0.0 && !Double.isNaN(globalMspt)) return formatMspt(globalMspt);
        return UNKNOWN;
    }

    // ==================== 工具 ====================

    private static String formatTps(double tps) {
        if (Double.isNaN(tps) || tps < 0.0) return UNKNOWN;
        return String.format("%.1f", Math.min(20.0, tps));
    }

    private static String formatMspt(double mspt) {
        if (Double.isNaN(mspt) || mspt < 0.0) return UNKNOWN;
        return String.format("%.2f", mspt);
    }

    /** Folia 的区域 TPS API；非 Folia 返回 null */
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
