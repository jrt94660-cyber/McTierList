package com.manilamc.mctierlist;

import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

public final class TierTestTabCompleter implements TabCompleter {
    private final McTierListPlugin plugin;

    public TierTestTabCompleter(McTierListPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        if (args.length == 1) {
            List<String> suggestions = new ArrayList<>(List.of("menu"));
            if (sender instanceof Player player && plugin.canUseTesterCommands(player)) {
                suggestions.addAll(List.of("add", "queue", "next", "submit", "cancel"));
            }
            if (sender.hasPermission("mctierlist.admin")) suggestions.add("reload");
            return matching(suggestions, args[0]);
        }

        if (args.length == 2) {
            String subcommand = args[0].toLowerCase(Locale.ROOT);
            if (subcommand.equals("queue") || subcommand.equals("add") || subcommand.equals("next")
                    || (subcommand.equals("next") && sender instanceof Player player
                    && plugin.canUseTesterCommands(player))) {
                return matching(new ArrayList<>(plugin.getGamemodeIds()), args[1]);
            }
            if (subcommand.equals("add") && sender instanceof Player player && plugin.canUseTesterCommands(player)) {
                return matching(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[1]);
            }
            if (subcommand.equals("submit") && sender instanceof Player player
                    && plugin.canUseTesterCommands(player)) {
                return matching(Bukkit.getOnlinePlayers().stream().map(Player::getName).toList(), args[1]);
            }
        }

        if (args.length == 3 && args[0].equalsIgnoreCase("add")
                && sender instanceof Player player && plugin.canUseTesterCommands(player)) {
            return matching(new ArrayList<>(plugin.getGamemodeIds()), args[2]);
        }

        if (args.length == 3 && args[0].equalsIgnoreCase("submit")
                && sender instanceof Player player && plugin.canUseTesterCommands(player)) {
            String mode = plugin.getActiveTestMode(player);
            if (mode != null) return matching(plugin.getAllowedTiers(mode), args[2]);
        }

        return List.of();
    }

    private List<String> matching(List<String> candidates, String input) {
        String prefix = input.toLowerCase(Locale.ROOT);
        return candidates.stream()
                .filter(candidate -> candidate.toLowerCase(Locale.ROOT).startsWith(prefix))
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
    }
}
