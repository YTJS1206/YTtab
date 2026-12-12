package com.yttab;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.NotNull;

/**
 * PlaceholderAPI expansion for YTtab.
 * All lookups go through PlaceholderManager.resolveYttabPlaceholder, consistent with command parsing.
 */
public class YTtabExpansion extends PlaceholderExpansion {

    private final YTtab plugin;

    public YTtabExpansion(YTtab plugin) {
        this.plugin = plugin;
    }

    @Override
    public @NotNull String getIdentifier() {
        return "yttab";
    }

    @Override
    public @NotNull String getAuthor() {
        return "ytsj";
    }

    @Override
    public @NotNull String getVersion() {
        return plugin.getDescription().getVersion();
    }

    @Override
    public boolean persist() {
        return true;
    }

    @Override
    public String onRequest(OfflinePlayer player, @NotNull String params) {
        Player p = (player instanceof Player) ? (Player) player : null;
        PlaceholderManager pm = plugin.getPlaceholderManager();
        if (pm == null) return null;
        String value = pm.resolveYttabPlaceholder(p, params);
        if (value == null) return null;
        return YTtab.colorize(value);
    }
}