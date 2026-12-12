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
        String normalized = params.toLowerCase(Locale.ROOT);
        String key;
        String mode;
        if (normalized.startsWith("tier_formatted_")) { key = "tierformatted"; mode = normalized.substring("tier_formatted_".length()); }
        else if (normalized.equals("tier_formatted")) { key = "tierformatted"; mode = "crystal"; }
        else if (normalized.startsWith("tier_item_")) { key = "item"; mode = normalized.substring("tier_item_".length()); }
        else if (normalized.equals("tier_item")) { key = "item"; mode = "crystal"; }
        else if (normalized.startsWith("has_tier_")) { key = "hastier"; mode = normalized.substring("has_tier_".length()); }
        else if (normalized.equals("has_tier")) { key = "hastier"; mode = "crystal"; }
        else {
            String[] parts = normalized.split("_", 2);
            key = parts[0];
            mode = parts.length > 1 ? parts[1] : "crystal";
        }
        String tier = plugin.getCachedTier(player.getUniqueId(), mode);
        return switch (key) {
            case "tier" -> tier;
            case "tierformatted" -> tier.isBlank() ? "" : "§b" + tier;
            case "item" -> tier.isBlank() ? "" : plugin.getModeItem(mode);
            case "gamemode" -> tier.isBlank() ? "" : plugin.getModeDisplayName(mode);
            case "hastier" -> Boolean.toString(!tier.isBlank());
            default -> "";
        };
    }
}
