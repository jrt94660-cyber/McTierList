package com.manilamc.mctierlist;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;

import java.util.Locale;

public final class TierPlaceholderExpansion extends PlaceholderExpansion {
    private final McTierListPlugin plugin;

    public TierPlaceholderExpansion(McTierListPlugin plugin) {
        this.plugin = plugin;
    }

    @Override public @NotNull String getIdentifier() { return "mctierlist"; }
    @Override public @NotNull String getAuthor() { return "ManilaMC"; }
    @Override public @NotNull String getVersion() { return plugin.getDescription().getVersion(); }
    @Override public boolean persist() { return true; }

    @Override
    public String onRequest(OfflinePlayer player, @NotNull String params) {
        if (player == null || player.getUniqueId() == null) return "";
        String[] parts = params.toLowerCase(Locale.ROOT).split("_", 2);
        String key = parts[0];
        String mode = parts.length > 1 ? parts[1] : "crystal";
        String tier = plugin.getCachedTier(player.getUniqueId(), mode);
        return switch (key) {
            case "tier" -> tier;
            case "tierformatted" -> tier.isBlank() ? "" : "&b" + tier;
            case "item" -> tier.isBlank() ? "" : plugin.getModeItem(mode);
            case "gamemode" -> tier.isBlank() ? "" : plugin.getModeDisplayName(mode);
            case "hastier" -> Boolean.toString(!tier.isBlank());
            default -> "";
        };
    }
}
