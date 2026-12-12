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
 * 占位符解析 + 动画管理 + 世界显示 + 占位符列表文件。
 * 与 PAPI / TAB 解耦：无论装不装外部插件，都能通过
 * YTtab 的 /yttab parse 命令或 PAPI 扩展读取占位符。
 */
public class PlaceholderManager {

    private final YTtab plugin;
    private final Map<String, Animation> animations = new ConcurrentHashMap<>();
    private final Map<String, SchedulerImpl.TaskHandle> animationTasks = new ConcurrentHashMap<>();
    private final Map<String, String> worldDisplayNames = new HashMap<>();

    /** 匹配 %yttab_xxx% 或 %yttab_xxx:yyy% */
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

    /** 重载：重新读动画 + 世界配置 + 补生成占位符列表文件 */
    public void reload() {
        loadAnimations();
        loadWorldDisplayConfig();
        generatePlaceholderListFile();
    }

    /** 插件卸载时取消所有动画定时器 */
    public void shutdown() {
        for (SchedulerImpl.TaskHandle task : animationTasks.values()) {
            if (task != null) task.cancel();
        }
        animationTasks.clear();
        animations.clear();
    }

    // ==================== 动画管理 ====================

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
                plugin.getLogger().warning("动画 " + name + " 没有定义帧，已跳过。");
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
            plugin.getLogger().info("已加载动画: " + name + "，帧数: " + frames.size() + "，间隔: " + intervalTicks + " tick");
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

    // ==================== 世界显示 ====================

    private void loadWorldDisplayConfig() {
        worldDisplayNames.clear();
        File worldFile = new File(plugin.getDataFolder(), "世界名称.yml");
        // 迁移：老版本用的是 world_display.yml，如果还在就自动改名，不用人手搬迁
        File legacy = new File(plugin.getDataFolder(), "world_display.yml");
        if (!worldFile.exists() && legacy.exists()) {
            if (legacy.renameTo(worldFile)) {
                plugin.getLogger().info("已把 world_display.yml 改名为 世界名称.yml");
            } else {
                plugin.getLogger().warning("world_display.yml 改名失败，继续用旧文件读取");
                worldFile = legacy;
            }
        }
        if (!worldFile.exists()) {
            plugin.saveResource("世界名称.yml", false);
            plugin.getLogger().info("已生成默认 世界名称.yml");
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
        plugin.getLogger().info("已加载 " + worldDisplayNames.size() + " 个世界的自定义显示名称");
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

    // ==================== 占位符解析 ====================

    /**
     * 解析文本中所有 %yttab_xxx% 占位符。
     * 若装了 PAPI，末尾还会再走一次 PAPI 解析外部占位符。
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
     * 解析单个占位符 key（不带 %yttab_ 前后缀）。
     * 返回 null 表示未知占位符。
     */
    public @Nullable String resolveYttabPlaceholder(@Nullable Player player, @Nullable String key) {
        if (key == null || key.isEmpty()) return null;

        // 动画：animation:xxx
        if (key.startsWith("animation:")) {
            String animName = key.substring("animation:".length());
            return getAnimationFrame(animName);
        }

        String lower = key.toLowerCase();

        // 玩家级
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
            // 无玩家上下文（控制台）时，玩家级退化为全局或空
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

        // 服务器级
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

    // ==================== 占位符列表文件 ====================

    private void generatePlaceholderListFile() {
        File folder = plugin.getDataFolder();
        if (!folder.exists() && !folder.mkdirs()) {
            plugin.getLogger().warning("无法创建插件数据文件夹: " + folder.getPath());
            return;
        }

        File file = new File(folder, "占位符列表.yml");
        // 这个文件只是「当前版本支持哪些占位符」的说明，每次启动都按代码重新生成，
        // 免得插件升级后用户手里的列表还是旧的、看不到新增占位符。
        // 如果你想自己加备注，请另建一个文件，不要改这个（会被覆盖）。

        YamlConfiguration config = new YamlConfiguration();
        final boolean folia = plugin.isFoliaServer();
        List<Map<String, String>> placeholders = new ArrayList<>();

        // 通用占位符（Paper / Spigot / Leaves / Folia 都有）
        placeholders.add(createMap("%yttab_tps_1%",
                folia ? "玩家所在区域的真实 TPS（1 分钟平均，取自该区域 tick 报告）。" : "服务器整体 TPS（1 分钟平均）。", "19.9"));
        placeholders.add(createMap("%yttab_mspt%",
                folia ? "玩家所在区域的 MSPT（毫秒每 tick，区域 tick 线程实测）。读不到时显示 -。" : "服务器整体 MSPT（毫秒每 tick）。读不到时显示 -。", "0.35"));

        // Folia 专属：区域信息
        if (folia) {
            placeholders.add(createMap("%yttab_region_mspt%", "玩家所在区域的 MSPT（区域线程实测，两位小数）。", "12.63"));
            placeholders.add(createMap("%yttab_region_tps%", "玩家所在区域的 TPS（区域线程实测）。", "20.00"));
            placeholders.add(createMap("%yttab_region_load%", "玩家所在区域的负载百分比（区域 tick 占用的比例）。", "25.5"));
            placeholders.add(createMap("%yttab_region_id%", "玩家所在区域的编号（同一个区域内所有玩家相同）。", "1"));
        }

        placeholders.add(createMap("%yttab_online%", "当前服务器在线玩家数", "5"));
        placeholders.add(createMap("%yttab_ping%", "当前玩家的延迟（毫秒）", "34"));
        placeholders.add(createMap("%yttab_memory_used%", "已用内存（MB）", "512"));
        placeholders.add(createMap("%yttab_memory_max%", "最大内存（MB）", "2048"));
        placeholders.add(createMap("%yttab_online_players_list%", "在线玩家列表（英文逗号分隔）", "Alice, Bob, Charlie"));
        placeholders.add(createMap("%yttab_uptime%", "服务器已运行时间", "1天 3小时25分钟12秒"));
        placeholders.add(createMap("%yttab_date%", "当前服务器日期", "2026年05月16日"));
        placeholders.add(createMap("%yttab_time%", "当前服务器时间", "14点35分22秒"));
        placeholders.add(createMap("%yttab_uuid%", "当前玩家的UUID", "134564ca-5277-336a-a8f2-e9e788a39a10"));
        placeholders.add(createMap("%yttab_welcome%", "欢迎消息", "欢迎进入服务器"));
        placeholders.add(createMap("%yttab_world%", "玩家所在世界的显示名", "&a[主世界]"));

        // 手写 YAML：每个占位符、每项都带中文注释，方便服主直接翻看
        final StringBuilder sb = new StringBuilder();
        sb.append("# ============================================================\n");
        sb.append("#  YTtab 占位符列表（当前服务端: ").append(plugin.getPlatformName()).append("）\n");
        sb.append("# ------------------------------------------------------------\n");
        sb.append("#  本文件由插件自动生成，每次启动都会按当前服务端类型重建。\n");
        sb.append("#  请勿手动修改，升级插件后这里会自动出现新增的占位符。\n");
        sb.append("#  所有占位符都可以直接写在 TAB、计分板、聊天等支持 %变量% 的地方。\n");
        sb.append("# ============================================================\n");
        sb.append("placeholders:\n");
        for (final Map<String, String> map : placeholders) {
            final String placeholder = map.get("placeholder");
            final String key = placeholder.substring(1, placeholder.length() - 1);
            sb.append("  ").append(key).append(":\n");
            sb.append("    # 占位符写法（直接填到需要显示的地方）\n");
            sb.append("    placeholder: ").append(quoteYaml(placeholder)).append("\n");
            sb.append("    # 中文说明\n");
            sb.append("    description: ").append(quoteYaml(map.get("description"))).append("\n");
            sb.append("    # 示例值\n");
            sb.append("    example: ").append(quoteYaml(map.get("example"))).append("\n");
        }
        try {
            java.nio.file.Files.writeString(file.toPath(), sb.toString(), java.nio.charset.StandardCharsets.UTF_8);
            plugin.getLogger().info("已生成占位符列表文件: " + file.getName());
        } catch (IOException e) {
            plugin.getLogger().warning("无法生成占位符列表: " + e.getMessage());
        }
    }

    /** YAML 字符串加引号并转义。 */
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