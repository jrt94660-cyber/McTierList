package com.manilamc.mctierlist;

import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class McTierListPlugin extends JavaPlugin {
    private final Map<UUID, TestSession> sessions = new ConcurrentHashMap<>();
    private HttpClient http;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        getLogger().info("McTierList enabled. Tester permission: " + getConfig().getString("testing.permission", "mctierlist.test"));
    }

    @Override
    public void onDisable() {
        sessions.clear();
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(color("&bMcTierList &7» &f/tiertest start <player>"));
            sender.sendMessage(color("&bMcTierList &7» &f/tiertest submit <tier> [notes...]"));
            sender.sendMessage(color("&bMcTierList &7» &f/tiertest cancel"));
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("reload")) {
            if (!sender.hasPermission("mctierlist.admin")) {
                sender.sendMessage(color("&cYou do not have permission."));
                return true;
            }
            reloadConfig();
            sender.sendMessage(color("&aMcTierList configuration reloaded."));
            return true;
        }
        if (!(sender instanceof Player tester)) {
            sender.sendMessage("Only players can use tier testing commands.");
            return true;
        }
        String permission = getConfig().getString("testing.permission", "mctierlist.test");
        if (!tester.hasPermission(permission)) {
            tester.sendMessage(color("&cYou need the tester rank to use this command."));
            return true;
        }
        switch (sub) {
            case "start" -> startTest(tester, args);
            case "submit" -> submitTest(tester, args);
            case "cancel" -> cancelTest(tester);
            default -> tester.sendMessage(color("&cUsage: /tiertest <start|submit|cancel|reload>"));
        }
        return true;
    }

    private void startTest(Player tester, String[] args) {
        if (args.length != 2) {
            tester.sendMessage(color("&cUsage: /tiertest start <player>"));
            return;
        }
        Player target = getServer().getPlayerExact(args[1]);
        if (target == null) {
            tester.sendMessage(color("&cThat player must be online to start a test."));
            return;
        }
        if (target.getUniqueId().equals(tester.getUniqueId())) {
            tester.sendMessage(color("&cYou cannot test yourself."));
            return;
        }
        sessions.put(tester.getUniqueId(), new TestSession(target.getName()));
        tester.sendMessage(color("&aTest session started for &f" + target.getName() + "&a."));
        target.sendMessage(color("&bA Crystal PvP tier test has been started by &f" + tester.getName() + "&b."));
    }

    private void submitTest(Player tester, String[] args) {
        TestSession session = sessions.get(tester.getUniqueId());
        if (session == null) {
            tester.sendMessage(color("&cYou do not have an active test. Use /tiertest start <player>."));
            return;
        }
        if (args.length < 2) {
            tester.sendMessage(color("&cUsage: /tiertest submit <tier> [notes...]"));
            return;
        }
        String tier = args[1].toUpperCase(Locale.ROOT);
        if (!getConfig().getStringList("testing.allowed-tiers").contains(tier)) {
            tester.sendMessage(color("&cInvalid tier. Use HT1, LT1, HT2, LT2, HT3, LT3, HT4, LT4, HT5, or LT5."));
            return;
        }
        String notes = args.length > 2 ? String.join(" ", java.util.Arrays.copyOfRange(args, 2, args.length)) : "";
        int max = Math.max(0, getConfig().getInt("testing.max-notes-length", 500));
        if (notes.length() > max) notes = notes.substring(0, max);
        String body = "{\"player\":\"" + escape(session.playerName()) + "\",\"tester\":\"" + escape(tester.getName()) + "\",\"tier\":\"" + tier + "\",\"notes\":\"" + escape(notes) + "\"}";
        sessions.remove(tester.getUniqueId());
        tester.sendMessage(color("&eSubmitting assessment for admin review..."));
        sendAssessment(tester, body);
    }

    private void sendAssessment(Player tester, String body) {
        String base = getConfig().getString("api.base-url", "").replaceAll("/+$", "");
        String key = getConfig().getString("api.api-key", "");
        if (base.isBlank() || key.isBlank() || key.equals("CHANGE-ME")) {
            tester.sendMessage(color("&cMcTierList API is not configured. Contact an administrator."));
            return;
        }
        HttpRequest request;
        try {
            request = HttpRequest.newBuilder(URI.create(base + "/api/tests"))
                    .timeout(Duration.ofSeconds(10))
                    .header("Content-Type", "application/json")
                    .header("X-API-Key", key)
                    .POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8))
                    .build();
        } catch (IllegalArgumentException ex) {
            tester.sendMessage(color("&cInvalid API URL in McTierList config."));
            return;
        }
        http.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .whenComplete((response, error) -> getServer().getScheduler().runTask(this, () -> {
                    if (!tester.isOnline()) return;
                    if (error != null) {
                        tester.sendMessage(color("&cCould not reach McTierList API. Check the server console."));
                        getLogger().warning("Assessment request failed: " + error.getMessage());
                    } else if (response.statusCode() == 201) {
                        tester.sendMessage(color("&aAssessment submitted. It will appear publicly after admin approval."));
                    } else {
                        tester.sendMessage(color("&cAssessment rejected by API (HTTP " + response.statusCode() + ")."));
                        getLogger().warning("API response: " + response.body());
                    }
                }));
    }

    private void cancelTest(Player tester) {
        if (sessions.remove(tester.getUniqueId()) == null) {
            tester.sendMessage(color("&cYou do not have an active test."));
        } else {
            tester.sendMessage(color("&eTest session cancelled."));
        }
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String color(String message) {
        return ChatColor.translateAlternateColorCodes('&', message);
    }

    private record TestSession(String playerName) {}
}
