package com.manilamc.mctierlist;

import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import org.bukkit.OfflinePlayer;
import org.jetbrains.annotations.NotNull;

import java.util.Locale;
import java.util.Set;

public final class TierPlaceholderExpansion extends PlaceholderExpansion {
    private static final Set<String> MODES = Set.of(
            "crystal", "sword", "axe", "mace", "spear", "uhc", "netheritepot", "smp", "bow"
    );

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
        String mode = "crystal";

        if (Set.of("tier", "tier_formatted", "tier_item", "gamemode", "has_tier").contains(normalized)) {
            key = normalized;
        } else {
            int separator = normalized.lastIndexOf('_');
            if (separator < 0) return "";
            key = normalized.substring(0, separator);
            mode = normalized.substring(separator + 1);
        }

        if (!MODES.contains(mode)) return "";
        String tier = plugin.getCachedTier(player.getUniqueId(), mode);
        return switch (key) {
            case "tier" -> tier;
            case "tier_formatted" -> tier.isBlank() ? "" : "§b" + tier;
            case "tier_item" -> tier.isBlank() ? "" : plugin.getModeItem(mode);
            case "gamemode" -> tier.isBlank() ? "" : plugin.getModeDisplayName(mode);
            case "has_tier" -> Boolean.toString(!tier.isBlank());
            default -> "";
        };
    }
}
