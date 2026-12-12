package com.manilamc.mctierlist;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

public final class McTierListPlugin extends JavaPlugin implements Listener {
    private final ArrayDeque<QueueEntry> waiting = new ArrayDeque<>();
    private final Set<UUID> queued = new HashSet<>();
    private final Map<UUID, TestSession> sessions = new ConcurrentHashMap<>();
    private HttpClient http;
    private ActiveTest activeTest;

    @Override
    public void onEnable() {
        saveDefaultConfig();
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        getServer().getPluginManager().registerEvents(this, this);
        getLogger().info("McTierList enabled. Tester permission: " + getConfig().getString("testing.permission", "mctierlist.test"));
    }

    @Override
    public void onDisable() {
        waiting.clear();
        queued.clear();
        sessions.clear();
        activeTest = null;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(color("&bMcTierList &7» &f/tiertest request"));
            sender.sendMessage(color("&bMcTierList &7» &f/tiertest queue"));
            if (sender.hasPermission(getTesterPermission())) {
                sender.sendMessage(color("&bMcTierList &7» &f/tiertest next"));
                sender.sendMessage(color("&bMcTierList &7» &f/tiertest submit <tier> [notes...]"));
                sender.sendMessage(color("&bMcTierList &7» &f/tiertest cancel"));
            }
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

        if (!(sender instanceof Player player)) {
            sender.sendMessage("Only players can use this command.");
            return true;
        }

        switch (sub) {
            case "request" -> requestTest(player);
            case "queue" -> showQueue(player);
            case "next" -> {
                if (!requireTester(player)) return true;
                startNext(player);
            }
            case "submit" -> {
                if (!requireTester(player)) return true;
                submitTest(player, args);
            }
            case "cancel" -> {
                if (!requireTester(player)) return true;
                cancelTest(player);
            }
            default -> player.sendMessage(color("&cUsage: /tiertest <request|queue|next|submit|cancel|reload>"));
        }
        return true;
    }

    private String getTesterPermission() {
        return getConfig().getString("testing.permission", "mctierlist.test");
    }

    private boolean requireTester(Player player) {
        if (!player.hasPermission(getTesterPermission())) {
            player.sendMessage(color("&cYou need the tester rank to use that command."));
            return false;
        }
        return true;
    }

    private void requestTest(Player player) {
        if (activeTest != null && activeTest.playerId().equals(player.getUniqueId())) {
            player.sendMessage(color("&eYou are already being tested."));
            return;
        }
        if (queued.contains(player.getUniqueId())) {
            player.sendMessage(color("&eYou are already in the testing queue. Your position: &f" + getQueuePosition(player.getUniqueId())));
            return;
        }
        waiting.addLast(new QueueEntry(player.getUniqueId(), player.getName()));
        queued.add(player.getUniqueId());
        player.sendMessage(color("&aYou have joined the Crystal PvP testing queue. Position: &f" + getQueuePosition(player.getUniqueId())));
        notifyQueuePositions();
        notifyTesters(color("&b" + player.getName() + " &7joined the testing queue."));
    }

    private void showQueue(Player viewer) {
        viewer.sendMessage(color("&8&m--------&r &bMcTierList Queue &8&m--------"));
        if (activeTest != null) {
            Player current = Bukkit.getPlayer(activeTest.playerId());
            String name = current != null ? current.getName() : activeTest.playerName();
            viewer.sendMessage(color("&aNow testing: &f" + name + " &7(Tester: " + activeTest.testerName() + ")"));
        } else {
            viewer.sendMessage(color("&7No player is currently being tested."));
        }
        if (waiting.isEmpty()) {
            viewer.sendMessage(color("&7No players are waiting."));
        } else {
            int position = 1;
            for (QueueEntry entry : waiting) {
                boolean online = Bukkit.getPlayer(entry.playerId()) != null;
                viewer.sendMessage(color("&e" + position++ + ". &f" + entry.playerName() + (online ? "" : " &c(offline - will be skipped)")));
            }
        }
        viewer.sendMessage(color("&8&m-------------------------------"));
    }

    private int getQueuePosition(UUID playerId) {
        int position = 1;
        for (QueueEntry entry : waiting) {
            if (entry.playerId().equals(playerId)) return position;
            position++;
        }
        return -1;
    }

    private void notifyQueuePositions() {
        int position = 1;
        for (QueueEntry entry : waiting) {
            Player player = Bukkit.getPlayer(entry.playerId());
            if (player != null) player.sendMessage(color("&eTesting queue position: &f" + position));
            position++;
        }
    }

    private void notifyTesters(String message) {
        for (Player online : Bukkit.getOnlinePlayers()) {
            if (online.hasPermission(getTesterPermission())) online.sendMessage(message);
        }
    }

    private void startNext(Player tester) {
        if (activeTest != null) {
            tester.sendMessage(color("&cA player is already being tested by " + activeTest.testerName() + "."));
            return;
        }
        QueueEntry next = null;
        while (!waiting.isEmpty()) {
            QueueEntry candidate = waiting.removeFirst();
            queued.remove(candidate.playerId());
            Player target = Bukkit.getPlayer(candidate.playerId());
            if (target == null || !target.isOnline()) {
                notifyTesters(color("&cSkipped " + candidate.playerName() + " because they are offline."));
                continue;
            }
            next = candidate;
            break;
        }
        if (next == null) {
            tester.sendMessage(color("&eThere are no online players waiting to be tested."));
            notifyQueuePositions();
            return;
        }
        Player target = Bukkit.getPlayer(next.playerId());
        activeTest = new ActiveTest(tester.getUniqueId(), tester.getName(), next.playerId(), next.playerName());
        sessions.put(tester.getUniqueId(), new TestSession(next.playerId(), next.playerName()));
        tester.sendMessage(color("&aYou are now testing &f" + target.getName() + "&a."));
        target.sendMessage(color("&bYour Crystal PvP test is starting. Tester: &f" + tester.getName()));
        for (QueueEntry entry : waiting) {
            Player waitingPlayer = Bukkit.getPlayer(entry.playerId());
            if (waitingPlayer != null) waitingPlayer.sendMessage(color("&e" + target.getName() + " is being tested now. You are still in the queue at position &f" + getQueuePosition(entry.playerId()) + "&e."));
        }
        notifyTesters(color("&b" + target.getName() + " &7is now being tested by &f" + tester.getName() + "&7."));
        notifyQueuePositions();
    }

    private void submitTest(Player tester, String[] args) {
        TestSession session = sessions.get(tester.getUniqueId());
        if (session == null || activeTest == null || !activeTest.testerId().equals(tester.getUniqueId())) {
            tester.sendMessage(color("&cYou do not have an active test. Use /tiertest next."));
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
        String body = "{\\"player\\":\\"" + escape(session.playerName()) + "\\",\\"tester\\":\\"" + escape(tester.getName()) + "\\",\\"tier\\":\\"" + tier + "\\",\\"notes\\":\\"" + escape(notes) + "\\"}";
        Player target = Bukkit.getPlayer(session.playerId());
        if (target != null) target.sendMessage(color("&aYour test has been completed. The result is pending admin review."));
        sessions.remove(tester.getUniqueId());
        activeTest = null;
        tester.sendMessage(color("&eSubmitting assessment for admin review..."));
        sendAssessment(tester, body);
        startNext(tester);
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
        TestSession session = sessions.remove(tester.getUniqueId());
        if (session == null || activeTest == null || !activeTest.testerId().equals(tester.getUniqueId())) {
            tester.sendMessage(color("&cYou do not have an active test."));
            return;
        }
        activeTest = null;
        Player target = Bukkit.getPlayer(session.playerId());
        if (target != null) target.sendMessage(color("&cYour test was cancelled. Please request another test later."));
        tester.sendMessage(color("&eTest cancelled."));
        startNext(tester);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        UUID quitter = event.getPlayer().getUniqueId();
        if (activeTest != null && activeTest.playerId().equals(quitter)) {
            Player tester = Bukkit.getPlayer(activeTest.testerId());
            if (tester != null) {
                tester.sendMessage(color("&cThe player being tested disconnected. Moving to the next queue entry."));
                sessions.remove(tester.getUniqueId());
                activeTest = null;
                getServer().getScheduler().runTask(this, () -> startNext(tester));
            } else {
                activeTest = null;
            }
        } else if (activeTest != null && activeTest.testerId().equals(quitter)) {
            ActiveTest previous = activeTest;
            activeTest = null;
            sessions.remove(quitter);
            Player target = Bukkit.getPlayer(previous.playerId());
            if (target != null && !queued.contains(target.getUniqueId())) {
                waiting.addFirst(new QueueEntry(target.getUniqueId(), target.getName()));
                queued.add(target.getUniqueId());
                target.sendMessage(color("&eYour tester disconnected. You have been returned to the front of the queue."));
            }
            notifyTesters(color("&cThe tester disconnected. The active player was returned to the queue."));
        }
        waiting.removeIf(entry -> entry.playerId().equals(quitter));
        queued.remove(quitter);
        notifyQueuePositions();
    }

    private static String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n").replace("\r", "\\r");
    }

    private static String color(String message) {
        return ChatColor.translateAlternateColorCodes('&', message);
    }

    private record QueueEntry(UUID playerId, String playerName) {}
    private record TestSession(UUID playerId, String playerName) {}
    private record ActiveTest(UUID testerId, String testerName, UUID playerId, String playerName) {}
}
