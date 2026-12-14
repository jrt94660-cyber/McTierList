package com.manilamc.mctierlist;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class McTierListPlugin extends JavaPlugin implements Listener {
    private final Map<String, ModeQueue> queues = new HashMap<>();
    private final Map<UUID, TestSession> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, String>> tierCache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> tierCacheRefreshAt = new ConcurrentHashMap<>();
    private HttpClient http;

    @Override public void onEnable() {
        saveDefaultConfig();
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("tiertest")).setTabCompleter(new TierTestTabCompleter(this));
        for (String mode : getConfig().getConfigurationSection("gamemodes").getKeys(false)) queues.put(mode.toLowerCase(Locale.ROOT), new ModeQueue());
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            new TierPlaceholderExpansion(this).register();
            getLogger().info("PlaceholderAPI expansion registered.");
            if (getConfig().getString("api.base-url", "").isBlank()) getLogger().warning("api.base-url is empty. Tier placeholders require the hosted website URL and will otherwise be blank.");
            getServer().getScheduler().runTaskTimer(this, () -> Bukkit.getOnlinePlayers().forEach(this::refreshTierCache), 20L, 1200L);
        }
        getLogger().info("McTierList enabled with " + queues.size() + " gamemodes.");
    }

    @Override public void onDisable() { queues.clear(); sessions.clear(); }

    @Override public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 0) {
            sender.sendMessage(color("&bMcTierList &7» &f/tiertest request [gamemode]"));
            sender.sendMessage(color("&bMcTierList &7» &f/tiertest queue [gamemode]"));
            if (sender.hasPermission(getTesterPermission())) {
                sender.sendMessage(color("&bMcTierList &7» &f/tiertest next <gamemode>"));
                sender.sendMessage(color("&bMcTierList &7» &f/tiertest submit <player> <tier> [notes...]"));
                sender.sendMessage(color("&bMcTierList &7» &f/tiertest cancel"));
            }
            return true;
        }
        String sub = args[0].toLowerCase(Locale.ROOT);
        if (sub.equals("reload")) {
            if (!sender.hasPermission("mctierlist.admin")) { sender.sendMessage(color("&cNo permission.")); return true; }
            reloadConfig();
            sender.sendMessage(color("&aConfiguration reloaded. Restart required to apply gamemode changes."));
            return true;
        }
        if (!(sender instanceof Player player)) { sender.sendMessage("Only players can use this command."); return true; }
        switch (sub) {
            case "request" -> requestTest(player, args.length > 1 ? args[1] : "crystal");
            case "queue" -> showQueue(player, args.length > 1 ? args[1] : "crystal");
            case "next" -> { if (requireTester(player)) { if (args.length < 2) player.sendMessage(color("&cUsage: /tiertest next <gamemode>")); else startNext(player, args[1]); } }
            case "submit" -> { if (requireTester(player)) submitTest(player, args); }
            case "cancel" -> { if (requireTester(player)) cancelTest(player); }
            default -> player.sendMessage(color("&cUsage: /tiertest <request|queue|next|submit|cancel|reload>"));
        }
        return true;
    }

    private String getTesterPermission() { return getConfig().getString("testing.permission", "mctierlist.test"); }
    public boolean canUseTesterCommands(Player player) { return player.hasPermission(getTesterPermission()); }
    public Set<String> getGamemodeIds() { return Collections.unmodifiableSet(queues.keySet()); }
    public String getActiveTestMode(Player player) {
        TestSession session = sessions.get(player.getUniqueId());
        return session == null ? null : session.mode;
    }
    public List<String> getAllowedTiers(String mode) {
        return getConfig().getStringList("gamemodes." + normalizeMode(mode) + ".allowed-tiers");
    }
    private boolean requireTester(Player p) {
        if (p.hasPermission(getTesterPermission())) return true;
        p.sendMessage(color("&cYou need tester permission to use that command.")); return false;
    }
    private String normalizeMode(String raw) { return raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", ""); }
    private String modeLabel(String mode) { return getConfig().getString("gamemodes." + mode + ".display-name", mode); }
    private ModeQueue queue(String raw, Player player) {
        String mode = normalizeMode(raw);
        ModeQueue q = queues.get(mode);
        if (q == null) player.sendMessage(color("&cUnknown gamemode. Available: &f" + String.join(", ", queues.keySet())));
        return q;
    }

    private void requestTest(Player p, String rawMode) {
        ModeQueue q = queue(rawMode, p); if (q == null) return;
        String mode = normalizeMode(rawMode); UUID id = p.getUniqueId();
        if (q.active != null && q.active.playerId.equals(id)) { p.sendMessage(color("&eYou are already being tested in " + modeLabel(mode) + ".")); return; }
        if (q.queued.contains(id)) { p.sendMessage(color("&eAlready queued for " + modeLabel(mode) + ". Position: &f" + position(q,id))); return; }
        q.waiting.addLast(new QueueEntry(id,p.getName())); q.queued.add(id);
        p.sendMessage(color("&aJoined the " + modeLabel(mode) + " testing queue. Position: &f" + position(q,id)));
        notifyQueuePositions(mode,q); notifyTesters(color("&b"+p.getName()+" &7joined the "+modeLabel(mode)+" queue."));
    }

    private void showQueue(Player viewer, String rawMode) {
        ModeQueue q = queue(rawMode,viewer); if(q==null)return; String mode=normalizeMode(rawMode);
        viewer.sendMessage(color("&8&m--------&r &b"+modeLabel(mode)+" Queue &8&m--------"));
        if(q.active==null)viewer.sendMessage(color("&7No active test."));
        else viewer.sendMessage(color("&aNow testing: &f"+q.active.playerName+" &7(Tester: "+q.active.testerName+")"));
        if(q.waiting.isEmpty())viewer.sendMessage(color("&7No players waiting."));
        int i=1; for(QueueEntry e:q.waiting)viewer.sendMessage(color("&e"+(i++)+". &f"+e.playerName+(Bukkit.getPlayer(e.playerId)==null?" &c(offline - skipped next)":"")));
        viewer.sendMessage(color("&8&m-------------------------------"));
    }

    private int position(ModeQueue q, UUID id) { int i=1; for(QueueEntry e:q.waiting){if(e.playerId.equals(id))return i;i++;}return -1; }
    private void notifyQueuePositions(String mode, ModeQueue q) {
        int i=1; for(QueueEntry e:q.waiting){Player p=Bukkit.getPlayer(e.playerId);if(p!=null)p.sendMessage(color("&e"+modeLabel(mode)+" queue position: &f"+i));i++;}
    }
    private void notifyTesters(String message) { for(Player p:Bukkit.getOnlinePlayers())if(p.hasPermission(getTesterPermission()))p.sendMessage(message); }

    private void startNext(Player tester, String rawMode) {
        ModeQueue q=queue(rawMode,tester);if(q==null)return;String mode=normalizeMode(rawMode);
        if(sessions.containsKey(tester.getUniqueId())){tester.sendMessage(color("&cYou already have an active test in another gamemode."));return;}
        if(q.active!=null){tester.sendMessage(color("&cA "+modeLabel(mode)+" test is already active."));return;}
        QueueEntry next=null;
        while(!q.waiting.isEmpty()){QueueEntry e=q.waiting.removeFirst();q.queued.remove(e.playerId);Player target=Bukkit.getPlayer(e.playerId);if(target==null||!target.isOnline()){notifyTesters(color("&cSkipped "+e.playerName+" (offline) in "+modeLabel(mode)+" queue."));continue;}next=e;break;}
        if(next==null){tester.sendMessage(color("&eNo online players are waiting for "+modeLabel(mode)+"."));notifyQueuePositions(mode,q);return;}
        Player target=Bukkit.getPlayer(next.playerId);
        q.active=new ActiveTest(tester.getUniqueId(),tester.getName(),next.playerId,next.playerName);
        sessions.put(tester.getUniqueId(),new TestSession(mode,next.playerId,next.playerName));
        tester.sendMessage(color("&aTesting &f"+target.getName()+" &ain "+modeLabel(mode)+"."));
        target.sendMessage(color("&bYour "+modeLabel(mode)+" test is starting. Tester: &f"+tester.getName()));
        notifyTesters(color("&b"+target.getName()+" &7is being tested for "+modeLabel(mode)+" by &f"+tester.getName()+"&7."));
        notifyQueuePositions(mode,q);
    }

    private void submitTest(Player tester,String[] args) {
        TestSession s=sessions.get(tester.getUniqueId());if(s==null){tester.sendMessage(color("&cNo active test. Use /tiertest next <gamemode>."));return;}
        if(args.length<3){tester.sendMessage(color("&cUsage: /tiertest submit <player> <tier> [notes...]"));return;}
        if(!args[1].equalsIgnoreCase(s.playerName)){tester.sendMessage(color("&cYou are currently testing &f"+s.playerName+"&c. Use that exact player name."));return;}
        List<String> tiers=getConfig().getStringList("gamemodes."+s.mode+".allowed-tiers");
        String tier=args[2].toUpperCase(Locale.ROOT);if(!tiers.contains(tier)){tester.sendMessage(color("&cInvalid tier for "+modeLabel(s.mode)+". Allowed: "+String.join(", ",tiers)));return;}
        String notes=args.length>3?String.join(" ",Arrays.copyOfRange(args,3,args.length)):"";
        int max=Math.max(0,getConfig().getInt("testing.max-notes-length",500));if(notes.length()>max)notes=notes.substring(0,max);
        String body="{\"player\":\""+escape(s.playerName)+"\",\"tester\":\""+escape(tester.getName())+"\",\"gamemode\":\""+escape(s.mode)+"\",\"tier\":\""+tier+"\",\"notes\":\""+escape(notes)+"\"}";
        ModeQueue q=queues.get(s.mode);if(q!=null)q.active=null;sessions.remove(tester.getUniqueId());
        Player target=Bukkit.getPlayer(s.playerId);if(target!=null)target.sendMessage(color("&aYour "+modeLabel(s.mode)+" test is complete. Result pending admin review."));
        tester.sendMessage(color("&eSubmitting "+modeLabel(s.mode)+" assessment..."));sendAssessment(tester,body);
        if(q!=null)startNext(tester,s.mode);
    }

    private void sendAssessment(Player tester,String body) {
        String base=getConfig().getString("api.base-url","").replaceAll("/+$","");String key=getConfig().getString("api.api-key","");
        if(base.isBlank()){tester.sendMessage(color("&eNo website URL configured. Test completed, but the result was not synced online."));return;}
        try {
            HttpRequest.Builder builder=HttpRequest.newBuilder(URI.create(base+"/api/tests")).timeout(Duration.ofSeconds(10)).header("Content-Type","application/json");
            if(!key.isBlank()&&!key.equals("CHANGE-ME")) builder.header("X-API-Key",key);
            HttpRequest request=builder.POST(HttpRequest.BodyPublishers.ofString(body,StandardCharsets.UTF_8)).build();
            http.sendAsync(request,HttpResponse.BodyHandlers.ofString()).whenComplete((response,error)->getServer().getScheduler().runTask(this,()->{
                if(!tester.isOnline())return;if(error!=null){tester.sendMessage(color("&cCould not reach McTierList API."));getLogger().warning("Assessment request failed: "+error.getMessage());}
                else if(response.statusCode()==201)tester.sendMessage(color("&aAssessment submitted for admin review."));
                else{tester.sendMessage(color("&cAPI rejected assessment (HTTP "+response.statusCode()+")."));getLogger().warning("API response: "+response.body());}
            }));
        } catch(IllegalArgumentException ex){tester.sendMessage(color("&cInvalid API URL in config."));}
    }

    private void cancelTest(Player tester) {
        TestSession s=sessions.remove(tester.getUniqueId());if(s==null){tester.sendMessage(color("&cNo active test."));return;}
        ModeQueue q=queues.get(s.mode);if(q!=null)q.active=null;Player target=Bukkit.getPlayer(s.playerId);
        if(target!=null)target.sendMessage(color("&cYour "+modeLabel(s.mode)+" test was cancelled."));
        tester.sendMessage(color("&eTest cancelled."));if(q!=null)startNext(tester,s.mode);
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) {
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) refreshTierCache(event.getPlayer());
    }

    public String getCachedTier(UUID playerId, String gamemode) {
        return tierCache.getOrDefault(playerId, Map.of()).getOrDefault(normalizeMode(gamemode), "");
    }

    public String getModeItem(String gamemode) {
        return getConfig().getString("gamemodes." + gamemode.toLowerCase(Locale.ROOT) + ".icon", "PAPER");
    }

    public String getModeDisplayName(String gamemode) {
        return getConfig().getString("gamemodes." + gamemode.toLowerCase(Locale.ROOT) + ".display-name", gamemode);
    }

    private void refreshTierCache(Player player) {
        String base = getConfig().getString("api.base-url", "").replaceAll("/+$", "");
        if (base.isBlank()) return;

        UUID playerId = player.getUniqueId();
        long now = System.currentTimeMillis();
        Long previous = tierCacheRefreshAt.put(playerId, now);
        if (previous != null && now - previous < 30_000L) return;

        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/api/players/" + player.getName()))
                    .timeout(Duration.ofSeconds(8)).GET().build();
            http.sendAsync(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)).whenComplete((response, error) -> {
                if (error != null) {
                    getLogger().fine("Tier lookup failed for " + player.getName() + ": " + error.getMessage());
                    return;
                }
                if (response.statusCode() == 404) {
                    tierCache.remove(playerId);
                    return;
                }
                if (response.statusCode() != 200) {
                    getLogger().fine("Tier lookup returned HTTP " + response.statusCode() + " for " + player.getName());
                    return;
                }

                Map<String, String> found = new HashMap<>();
                java.util.regex.Matcher tiersArray = java.util.regex.Pattern
                        .compile("\"tiers\"\\s*:\\s*\\[(.*?)\\]", java.util.regex.Pattern.DOTALL)
                        .matcher(response.body());
                if (tiersArray.find()) {
                    java.util.regex.Matcher objects = java.util.regex.Pattern.compile("\\{([^{}]*)\\}").matcher(tiersArray.group(1));
                    while (objects.find()) {
                        String object = objects.group(1);
                        java.util.regex.Matcher modeMatcher = java.util.regex.Pattern
                                .compile("\"gamemode\"\\s*:\\s*\"([^\"]+)\"").matcher(object);
                        java.util.regex.Matcher tierMatcher = java.util.regex.Pattern
                                .compile("\"tier\"\\s*:\\s*\"([^\"]+)\"").matcher(object);
                        if (modeMatcher.find() && tierMatcher.find()) {
                            String mode = normalizeMode(modeMatcher.group(1));
                            String tier = tierMatcher.group(1).toUpperCase(Locale.ROOT);
                            if (queues.containsKey(mode) && getConfig().getStringList("gamemodes." + mode + ".allowed-tiers").contains(tier)) {
                                found.put(mode, tier);
                            }
                        }
                    }
                }
                // Replace even an empty result so removed tiers do not remain stale.
                tierCache.put(playerId, Map.copyOf(found));
            });
        } catch (IllegalArgumentException ex) {
            tierCacheRefreshAt.remove(playerId);
            getLogger().warning("Invalid api.base-url; tier placeholders cannot be refreshed.");
        }
    }

    @EventHandler public void onQuit(PlayerQuitEvent event) {
        tierCache.remove(event.getPlayer().getUniqueId());
        tierCacheRefreshAt.remove(event.getPlayer().getUniqueId());
        UUID id=event.getPlayer().getUniqueId();
        for(Map.Entry<String,ModeQueue> entry:queues.entrySet()){
            String mode=entry.getKey();ModeQueue q=entry.getValue();
            if(q.active!=null&&q.active.playerId.equals(id)){
                ActiveTest a=q.active;q.active=null;sessions.remove(a.testerId);Player tester=Bukkit.getPlayer(a.testerId);
                if(tester!=null){tester.sendMessage(color("&cPlayer disconnected. Advancing "+modeLabel(mode)+" queue."));Bukkit.getScheduler().runTask(this,()->startNext(tester,mode));}
            } else if(q.active!=null&&q.active.testerId.equals(id)){
                ActiveTest a=q.active;q.active=null;sessions.remove(id);Player target=Bukkit.getPlayer(a.playerId);
                if(target!=null&&!q.queued.contains(target.getUniqueId())){q.waiting.addFirst(new QueueEntry(target.getUniqueId(),target.getName()));q.queued.add(target.getUniqueId());target.sendMessage(color("&eTester disconnected. Returned to front of "+modeLabel(mode)+" queue."));}
            }
            q.waiting.removeIf(e->e.playerId.equals(id));q.queued.remove(id);notifyQueuePositions(mode,q);
        }
    }
    private static String escape(String s){return s.replace("\\","\\\\").replace("\"","\\\"").replace("\n","\\n").replace("\r","\\r");}
    private static String color(String s){return ChatColor.translateAlternateColorCodes('&',s);}
    private static final class ModeQueue { final ArrayDeque<QueueEntry> waiting=new ArrayDeque<>();final Set<UUID> queued=new HashSet<>();ActiveTest active; }
    private record QueueEntry(UUID playerId,String playerName){}
    private record TestSession(String mode,UUID playerId,String playerName){}
    private record ActiveTest(UUID testerId,String testerName,UUID playerId,String playerName){}
}