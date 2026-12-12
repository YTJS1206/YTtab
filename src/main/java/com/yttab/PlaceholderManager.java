package com.yttab;

import me.clip.placeholderapi.PlaceholderAPI;
import org.bukkit.Bukkit;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Placeholder resolution + animation management + world display + placeholder list file.
 * Decoupled from PAPI / TAB: placeholders can be read through YTtab's
 * /yttab parse command or the PAPI expansion whether or not external plugins are installed.
 */
public class PlaceholderManager {

    private final YTtab plugin;
    private final Map<String, Animation> animations = new ConcurrentHashMap<>();
    private final Map<String, SchedulerImpl.TaskHandle> animationTasks = new ConcurrentHashMap<>();
    private final Map<String, String> worldDisplayNames = new HashMap<>();

    /** Matches %yttab_xxx% or %yttab_xxx:yyy% */
    private static final Pattern YTTAB_PLACEHOLDER =
            Pattern.compile("%yttab_([a-zA-Z0-9_:]+)%");

    private static class Animation {
        final List<String> frames;
        final int intervalTicks;
        final AtomicInteger currentFrame = new AtomicInteger(0);

        Animation(List<String> frames, int intervalTicks) {
            this.frames = frames;
            this.intervalTicks = intervalTicks;
        }

        String getCurrentFrame() {
            if (frames.isEmpty()) return "";
            return frames.get(currentFrame.get());
        }

        void nextFrame() {
            if (frames.isEmpty()) return;
            currentFrame.set((currentFrame.get() + 1) % frames.size());
        }
    }

    public PlaceholderManager(YTtab plugin) {
        this.plugin = plugin;
    }

    /** Reload: re-read animations + world configuration + regenerate the placeholder list file */
    public void reload() {
        loadAnimations();
        loadWorldDisplayConfig();
        generatePlaceholderListFile();
    }

    /** Cancel all animation timers when the plugin is unloaded */
    public void shutdown() {
        for (SchedulerImpl.TaskHandle task : animationTasks.values()) {
            if (task != null) task.cancel();
        }
        animationTasks.clear();
        animations.clear();
    }

    // ==================== Animation management ====================

    private void loadAnimations() {
        for (SchedulerImpl.TaskHandle task : animationTasks.values()) {
            if (task != null) task.cancel();
        }
        animationTasks.clear();
        animations.clear();

        ConfigurationSection section = plugin.getConfig().getConfigurationSection("animations");
        if (section == null) return;

        SchedulerImpl scheduler = plugin.getScheduler();
        if (scheduler == null) return;

        for (String name : section.getKeys(false)) {
            List<String> frames = section.getStringList(name + ".frames");
            if (frames.isEmpty()) {
                plugin.getLogger().warning("Animation " + name + " has no frames defined, skipped.");
                continue;
            }

            int intervalTicks;
            if (section.contains(name + ".interval-seconds")) {
                double seconds = section.getDouble(name + ".interval-seconds", 1.0);
                intervalTicks = (int) Math.max(1, seconds * 20);
            } else if (section.contains(name + ".interval-ticks")) {
                intervalTicks = section.getInt(name + ".interval-ticks", 20);
            } else {
                intervalTicks = 20;
            }

            Animation anim = new Animation(frames, intervalTicks);
            animations.put(name, anim);

            SchedulerImpl.TaskHandle handle = scheduler.runSyncTimer(anim::nextFrame, intervalTicks, intervalTicks);
            animationTasks.put(name, handle);
            plugin.getLogger().info("Loaded animation: " + name + ", frames: " + frames.size() + ", interval: " + intervalTicks + " tick");
        }
    }

    public Set<String> getAnimationNames() {
        return new HashSet<>(animations.keySet());
    }

    public String getAnimationFrame(String name) {
        Animation anim = animations.get(name);
        if (anim == null) return "";
        return anim.getCurrentFrame();
    }

    // ==================== World display ====================

    private void loadWorldDisplayConfig() {
        worldDisplayNames.clear();
        File worldFile = new File(plugin.getDataFolder(), "world-names.yml");
        // Migrate: legacy files are world_display.yml and the old Chinese file name; rename automatically if present
        File legacyChinese = new File(plugin.getDataFolder(), "\u4e16\u754c\u540d\u79f0.yml");
        File legacy = new File(plugin.getDataFolder(), "world_display.yml");
        File oldFile = legacyChinese.exists() ? legacyChinese : legacy;
        if (!worldFile.exists() && oldFile.exists()) {
            if (oldFile.renameTo(worldFile)) {
                plugin.getLogger().info("Renamed legacy file " + oldFile.getName() + " to world-names.yml");
            } else {
                plugin.getLogger().warning("Failed to rename legacy file " + oldFile.getName() + ", reading the legacy file instead");
                worldFile = oldFile;
            }
        }
        if (!worldFile.exists()) {
            plugin.saveResource("world-names.yml", false);
            plugin.getLogger().info("Generated default world-names.yml");
        }
        YamlConfiguration worldConfig = YamlConfiguration.loadConfiguration(worldFile);
        ConfigurationSection worldsSection = worldConfig.getConfigurationSection("worlds");
        if (worldsSection != null) {
            for (String worldName : worldsSection.getKeys(false)) {
                String display = worldsSection.getString(worldName);
                if (display != null && !display.isEmpty()) {
                    worldDisplayNames.put(worldName, display);
                }
            }
        }
        plugin.getLogger().info("Loaded custom display names for " + worldDisplayNames.size() + " worlds");
    }

    public String getWorldDisplayName(Player player) {
        if (player == null) return "";
        String worldName = player.getWorld().getName();
        String display = worldDisplayNames.get(worldName);
        if (display == null) {
            display = "&7[" + worldName + "&7]";
        }
        return YTtab.colorize(display);
    }

    // ==================== Placeholder resolution ====================

    /**
     * Resolves all %yttab_xxx% placeholders in the text.
     * If PAPI is installed, external placeholders are additionally resolved through PAPI at the end.
     */
    public String parsePlaceholders(@Nullable Player player, @Nullable String text) {
        if (text == null || text.isEmpty()) return "";

        Matcher m = YTTAB_PLACEHOLDER.matcher(text);
        StringBuffer sb = new StringBuffer();
        while (m.find()) {
            String key = m.group(1);
            String value = resolveYttabPlaceholder(player, key);
            m.appendReplacement(sb, Matcher.quoteReplacement(value == null ? m.group(0) : value));
        }
        m.appendTail(sb);
        String result = sb.toString();

        if (plugin.isPlaceholderApiEnabled() && player != null
                && Bukkit.getPluginManager().getPlugin("PlaceholderAPI") != null) {
            try {
                result = PlaceholderAPI.setPlaceholders(player, result);
            } catch (Throwable ignored) {}
        }

        return YTtab.colorize(result);
    }

    /**
     * Resolves a single placeholder key (without the %yttab_ prefix/suffix).
     * Returns null for an unknown placeholder.
     */
    public @Nullable String resolveYttabPlaceholder(@Nullable Player player, @Nullable String key) {
        if (key == null || key.isEmpty()) return null;

        // Animation: animation:xxx
        if (key.startsWith("animation:")) {
            String animName = key.substring("animation:".length());
            return getAnimationFrame(animName);
        }

        String lower = key.toLowerCase();

        // Per-player
        if (player != null) {
            switch (lower) {
                case "tps_1": return YTtab.getPlayerRegionTps(player);
                case "mspt": return YTtab.getPlayerRegionMspt(player);
                case "region_mspt": return YTFoliaRegionHook.get(player, 0);
                case "region_tps": return YTFoliaRegionHook.get(player, 1);
                case "region_load": return YTFoliaRegionHook.get(player, 2);
                case "region_id": return YTFoliaRegionHook.get(player, 3);
                case "ping": return String.valueOf(player.getPing());
                case "uuid": return player.getUniqueId().toString();
                case "world": return getWorldDisplayName(player);
                case "welcome": {
                    String msg = YTtab.getWelcomeMessage();
                    if (msg == null || msg.isEmpty()) return "";
                    return parsePlaceholders(player, msg);
                }
            }
        } else {
            // Without a player context (console), player-level placeholders fall back to global or empty
            switch (lower) {
                case "tps_1": return YTtab.getTps();
                case "mspt": return YTtab.getMspt();
                case "ping": return "";
                case "uuid": return "";
                case "world": return "";
                case "welcome": {
                    String msg = YTtab.getWelcomeMessage();
                    if (msg == null || msg.isEmpty()) return "";
                    return parsePlaceholders(null, msg);
                }
            }
        }

        // Server-level
        switch (lower) {
            case "online": return YTtab.getOnline();
            case "online_players_list": return YTtab.getOnlinePlayersList();
            case "memory_used": return YTtab.getMemoryUsed();
            case "memory_max": return YTtab.getMemoryMax();
            case "uptime": return YTtab.getUptime();
            case "date": return YTtab.getDate();
            case "time": return YTtab.getTime();
        }

        return null;
    }

    // ==================== Placeholder list file ====================

    private void generatePlaceholderListFile() {
        File folder = plugin.getDataFolder();
        if (!folder.exists() && !folder.mkdirs()) {
            plugin.getLogger().warning("Unable to create plugin data folder: " + folder.getPath());
            return;
        }

        File file = new File(folder, "placeholder-list.yml");
        // This file only documents which placeholders the current version supports; it is regenerated
        // from the code on every startup, so the user's list never goes stale and new placeholders
        // show up automatically. To add your own notes, create a separate file; this one gets overwritten.

        YamlConfiguration config = new YamlConfiguration();
        final boolean folia = plugin.isFoliaServer();
        List<Map<String, String>> placeholders = new ArrayList<>();

        // Common placeholders (available on Paper / Spigot / Leaves / Folia)
        placeholders.add(createMap("%yttab_tps_1%",
                folia ? "Real TPS of the player's region (1-minute average, taken from that region's tick report)." : "Server-wide TPS (1-minute average).", "19.9"));
        placeholders.add(createMap("%yttab_mspt%",
                folia ? "MSPT of the player's region (milliseconds per tick, measured by the region tick thread). Shows - when unavailable." : "Server-wide MSPT (milliseconds per tick). Shows - when unavailable.", "0.35"));

        // Folia only: region info
        if (folia) {
            placeholders.add(createMap("%yttab_region_mspt%", "MSPT of the player's region (measured by the region thread, two decimals).", "12.63"));
            placeholders.add(createMap("%yttab_region_tps%", "TPS of the player's region (measured by the region thread).", "20.00"));
            placeholders.add(createMap("%yttab_region_load%", "Load percentage of the player's region (share of the region tick budget).", "25.5"));
            placeholders.add(createMap("%yttab_region_id%", "ID of the player's region (identical for all players in the same region).", "1"));
        }

        placeholders.add(createMap("%yttab_online%", "Current number of online players", "5"));
        placeholders.add(createMap("%yttab_ping%", "Ping of the current player (milliseconds)", "34"));
        placeholders.add(createMap("%yttab_memory_used%", "Used memory (MB)", "512"));
        placeholders.add(createMap("%yttab_memory_max%", "Max memory (MB)", "2048"));
        placeholders.add(createMap("%yttab_online_players_list%", "Online player list (comma separated)", "Alice, Bob, Charlie"));
        placeholders.add(createMap("%yttab_uptime%", "Server uptime", "1d 3h 25m 12s"));
        placeholders.add(createMap("%yttab_date%", "Current server date", "2026-05-16"));
        placeholders.add(createMap("%yttab_time%", "Current server time", "14:35:22"));
        placeholders.add(createMap("%yttab_uuid%", "UUID of the current player", "134564ca-5277-336a-a8f2-e9e788a39a10"));
        placeholders.add(createMap("%yttab_welcome%", "Welcome message", "Welcome to the server"));
        placeholders.add(createMap("%yttab_world%", "Display name of the player's world", "&a[Overworld]"));

        // Hand-written YAML: every placeholder and every field carries a comment, so server owners can browse it directly
        final StringBuilder sb = new StringBuilder();
        sb.append("# ============================================================\n");
        sb.append("#  YTtab placeholder list (current server: ").append(plugin.getPlatformName()).append(")\n");
        sb.append("# ------------------------------------------------------------\n");
        sb.append("#  This file is generated automatically and rebuilt for the current server type on every startup.\n");
        sb.append("#  Do not edit it by hand; newly added placeholders appear here automatically after a plugin update.\n");
        sb.append("#  All placeholders can be used anywhere %variables% are supported, such as TAB, scoreboards and chat.\n");
        sb.append("# ============================================================\n");
        sb.append("placeholders:\n");
        for (final Map<String, String> map : placeholders) {
            final String placeholder = map.get("placeholder");
            final String key = placeholder.substring(1, placeholder.length() - 1);
            sb.append("  ").append(key).append(":\n");
            sb.append("    # Placeholder syntax (paste it wherever it should be displayed)\n");
            sb.append("    placeholder: ").append(quoteYaml(placeholder)).append("\n");
            sb.append("    # Description\n");
            sb.append("    description: ").append(quoteYaml(map.get("description"))).append("\n");
            sb.append("    # Example value\n");
            sb.append("    example: ").append(quoteYaml(map.get("example"))).append("\n");
        }
        try {
            java.nio.file.Files.writeString(file.toPath(), sb.toString(), java.nio.charset.StandardCharsets.UTF_8);
            plugin.getLogger().info("Generated placeholder list file: " + file.getName());
        } catch (IOException e) {
            plugin.getLogger().warning("Unable to generate placeholder list: " + e.getMessage());
        }
    }

    /** Quotes and escapes a YAML string. */
    private static String quoteYaml(final String value) {
        return '"' + value.replace("\\", "\\\\").replace("\"", "\\\"") + '"';
    }

    private static Map<String, String> createMap(String placeholder, String description, String example) {
        Map<String, String> map = new LinkedHashMap<>();
        map.put("placeholder", placeholder);
        map.put("description", description);
        map.put("example", example);
        return map;
    }
}