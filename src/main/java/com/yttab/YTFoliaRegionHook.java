package com.yttab;

import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 从 YTFolia 服务端读取「玩家所在区域」的 MSPT / TPS / 负载 / 区域编号，供 YTtab 占位符使用。
 *
 * <p>YTFolia 里对应 {@code io.papermc.paper.threadedregions.YTFoliaTab#currentRegionInfo()}，
 * 它在服务端 jar 里，插件编译期拿不到，所以用反射；Folia 的区域数据只能在玩家所在区域线程读，
 * 所以采样挂在玩家自己的定时任务里（{@link SamplingManager#startPlayerSampling}），
 * 占位符解析时只读缓存。
 *
 * <p>占位符：
 * <pre>
 *     %yttab_region_mspt%   区域 MSPT（两位小数）
 *     %yttab_region_tps%    区域 TPS
 *     %yttab_region_load%   区域负载百分比
 *     %yttab_region_id%     区域编号
 * </pre>
 * 取不到数据时返回空字符串（不返回 0，避免误导）。
 */
public final class YTFoliaRegionHook {

    private static final String TAB_CLASS = "io.papermc.paper.threadedregions.YTFoliaTab";
    private static final Map<UUID, String[]> CACHE = new ConcurrentHashMap<>();

    private static volatile Method regionInfoMethod;
    private static volatile boolean methodLooked;

    private YTFoliaRegionHook() {
    }

    /** 必须在玩家所在区域的线程上调用。 */
    public static void sample(final Player player) {
        if (player == null) {
            return;
        }
        try {
            final Method m = method();
            if (m == null) {
                return;
            }
            final Object result = m.invoke(null);
            if (result instanceof String[]) {
                final String[] info = (String[]) result;
                if (info.length >= 4) {
                    CACHE.put(player.getUniqueId(), info);
                }
            }
        } catch (final Throwable ignored) {
            // 区域还没就绪、服务器不是 YTFolia 等情况，保留上一次的值
        }
    }

    public static void forget(final UUID uuid) {
        if (uuid != null) {
            CACHE.remove(uuid);
        }
    }

    /** 取某一项，取不到返回空串。index: 0=mspt 1=tps 2=load 3=regionId */
    public static String get(final Player player, final int index) {
        if (player == null) {
            return "";
        }
        final String[] info = CACHE.get(player.getUniqueId());
        if (info == null || index < 0 || index >= info.length) {
            return "";
        }
        return info[index];
    }

    private static Method method() {
        if (methodLooked) {
            return regionInfoMethod;
        }
        synchronized (YTFoliaRegionHook.class) {
            if (methodLooked) {
                return regionInfoMethod;
            }
            try {
                final Class<?> cls = Class.forName(TAB_CLASS);
                regionInfoMethod = cls.getMethod("currentRegionInfo");
            } catch (final Throwable t) {
                regionInfoMethod = null;
            }
            methodLooked = true;
            return regionInfoMethod;
        }
    }
}
