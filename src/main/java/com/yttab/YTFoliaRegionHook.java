package com.yttab;

import org.bukkit.entity.Player;

import java.lang.reflect.Method;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Reads the MSPT / TPS / load / region id of "the player's region" from the YTFolia server, for YTtab placeholders.
 *
 * <p>In YTFolia this corresponds to {@code io.papermc.paper.threadedregions.YTFoliaTab#currentRegionInfo()},
 * which lives in the server jar and is not available at plugin compile time, hence the reflection; Folia region
 * data can only be read on the player's region thread, so sampling is attached to the player's own scheduled task
 * ({@link SamplingManager#startPlayerSampling}), and placeholder resolution only reads the cache.
 *
 * <p>Placeholders:
 * <pre>
 *     %yttab_region_mspt%   region MSPT (two decimals)
 *     %yttab_region_tps%    region TPS
 *     %yttab_region_load%   region load percentage
 *     %yttab_region_id%     region id
 * </pre>
 * Returns an empty string when data is unavailable (never 0, to avoid misleading output).
 */
public final class YTFoliaRegionHook {

    private static final String TAB_CLASS = "io.papermc.paper.threadedregions.YTFoliaTab";
    private static final Map<UUID, String[]> CACHE = new ConcurrentHashMap<>();

    private static volatile Method regionInfoMethod;
    private static volatile boolean methodLooked;

    private YTFoliaRegionHook() {
    }

    /** Must be called on the player's region thread. */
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
            // Region not ready yet, server is not YTFolia, etc.: keep the previous value
        }
    }

    public static void forget(final UUID uuid) {
        if (uuid != null) {
            CACHE.remove(uuid);
        }
    }

    /** Reads one item, returns an empty string when unavailable. index: 0=mspt 1=tps 2=load 3=regionId */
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
