package com.manilamc.mctierlist;

import org.bukkit.Bukkit;
import org.bukkit.ChatColor;
import org.bukkit.Material;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class McTierListPlugin extends JavaPlugin implements Listener, CommandExecutor {
    private final Map<String, ModeQueue> queues = new HashMap<>();
    private final Map<UUID, TestSession> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, String>> tierCache = new ConcurrentHashMap<>();
    private final Map<UUID, Long> tierCacheRefreshAt = new ConcurrentHashMap<>();
    private HttpClient http;

    @Override public void onEnable() {
        saveDefaultConfig();
        http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("tiertest")).setExecutor(this);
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
        if (args.length == 0 || args[0].equalsIgnoreCase("menu")) {
            if (!(sender instanceof Player player)) { sender.sendMessage("Only players can open the tier queue menu."); return true; }
            openMainMenu(player);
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
            case "add" -> { if (requireStaff(player)) addPlayerToQueue(player, args); }
            case "queue" -> { if (requireStaff(player)) showQueue(player, args.length > 1 ? args[1] : "crystal"); }
            case "next" -> { if (requireStaff(player)) { if (args.length < 2) player.sendMessage(color("&cUsage: /tiertest next <gamemode>")); else startNext(player, args[1]); } }
            case "submit" -> { if (requireStaff(player)) submitTest(player, args); }
            case "cancel" -> { if (requireStaff(player)) cancelTest(player); }
            default -> player.sendMessage(color("&cUsage: /tiertest [menu|add|queue|next|submit|cancel|reload]"));
        }
        return true;
    }

    private String getTesterPermission() { return getConfig().getString("testing.permission", "mctierlist.test"); }
    public boolean canUseTesterCommands(Player player) { return player.hasPermission(getTesterPermission()) || player.hasPermission("mctierlist.admin"); }
    public Set<String> getGamemodeIds() { return Collections.unmodifiableSet(queues.keySet()); }
    public String getActiveTestMode(Player player) {
        TestSession session = sessions.get(player.getUniqueId());
        return session == null ? null : session.mode;
    }
    public List<String> getAllowedTiers(String mode) {
        return getConfig().getStringList("gamemodes." + normalizeMode(mode) + ".allowed-tiers");
    }
    private boolean requireStaff(Player p) {
        if (canUseTesterCommands(p)) return true;
        p.sendMessage(color("&cOnly testers and staff can use that command."));
        return false;
    }
    private String normalizeMode(String raw) { return raw.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9_-]", ""); }
    private String modeLabel(String mode) { return getConfig().getString("gamemodes." + mode + ".display-name", mode); }
    private ModeQueue queue(String raw, Player player) {
        String mode = normalizeMode(raw);
        ModeQueue q = queues.get(mode);
        if (q == null) player.sendMessage(color("&cUnknown gamemode. Available: &f" + String.join(", ", queues.keySet())));
        return q;
    }

    private void addPlayerToQueue(Player staff, String[] args) {
        if (args.length < 2) {
            staff.sendMessage(color("&cUsage: /tiertest add <player> [gamemode]"));
            return;
        }
        Player target = Bukkit.getPlayerExact(args[1]);
        if (target == null) {
            staff.sendMessage(color("&cThat player must be online."));
            return;
        }
        String mode = normalizeMode(args.length > 2 ? args[2] : "crystal");
        ModeQueue q = queues.get(mode);
        if (q == null) {
            staff.sendMessage(color("&cUnknown gamemode. Available: &f" + String.join(", ", queues.keySet())));
            return;
        }
        UUID id = target.getUniqueId();
        for (Map.Entry<String, ModeQueue> entry : queues.entrySet()) {
            ModeQueue existing = entry.getValue();
            if (existing.active != null && existing.active.playerId.equals(id)) {
                staff.sendMessage(color("&c" + target.getName() + " is already being tested in " + modeLabel(entry.getKey()) + "."));
                return;
            }
            if (existing.queued.contains(id)) {
                staff.sendMessage(color("&c" + target.getName() + " is already queued for " + modeLabel(entry.getKey()) + "."));
                return;
            }
        }
        q.waiting.addLast(new QueueEntry(id, target.getName()));
        q.queued.add(id);
        int pos = position(q, id);
        staff.sendMessage(color("&aAdded &f" + target.getName() + " &ato the " + modeLabel(mode) + " queue. Position: &f" + pos));
        target.sendMessage(color("&bA tester/staff member added you to the " + modeLabel(mode) + " tier-test queue. Position: &f" + pos));
        notifyQueuePositions(mode, q);
        notifyTesters(color("&b" + target.getName() + " &7was added to the " + modeLabel(mode) + " queue by &f" + staff.getName() + "&7."));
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

    private void openMainMenu(Player viewer) {
        MenuHolder holder = new MenuHolder(null);
        Inventory inv = Bukkit.createInventory(holder, 54, color("&8McTierList &8» &bQueues"));
        holder.inventory = inv;
        int[] slots = {10, 12, 14, 16, 28, 30, 32, 34, 40};
        int index = 0;
        for (String mode : queues.keySet()) {
            if (index >= slots.length) break;
            ModeQueue q = queues.get(mode);
            List<String> lore = new ArrayList<>();
            lore.add(color("&7Active: &f" + (q.active == null ? "None" : q.active.playerName)));
            lore.add(color("&7Waiting: &f" + q.waiting.size()));
            lore.add(color("&eClick to view queue"));
            inv.setItem(slots[index++], menuItem(getModeMaterial(mode), "&b" + modeLabel(mode), lore));
        }
        inv.setItem(49, menuItem(Material.BARRIER, "&cClose", List.of()));
        viewer.openInventory(inv);
    }

    private void openQueueMenu(Player viewer, String mode) {
        ModeQueue q = queues.get(mode);
        if (q == null) return;
        MenuHolder holder = new MenuHolder(mode);
        Inventory inv = Bukkit.createInventory(holder, 54, color("&8Queue &8» &b" + modeLabel(mode)));
        holder.inventory = inv;
        inv.setItem(4, menuItem(Material.NETHER_STAR, "&aCurrently Testing",
                q.active == null ? List.of(color("&7No active test.")) : List.of(
                        color("&7Player: &f" + q.active.playerName),
                        color("&7Tester: &f" + q.active.testerName))));
        int[] slots = {10,11,12,13,14,15,16,19,20,21,22,23,24,25,28,29,30,31,32,33,34,37,38,39,40,41,42,43};
        int i = 0;
        for (QueueEntry entry : q.waiting) {
            if (i >= slots.length) break;
            ItemStack head = new ItemStack(Material.PLAYER_HEAD);
            ItemMeta raw = head.getItemMeta();
            if (raw instanceof SkullMeta skull) {
                skull.setOwningPlayer(Bukkit.getOfflinePlayer(entry.playerId));
                skull.setDisplayName(color("&e#" + (i + 1) + " &f" + entry.playerName));
                skull.setLore(List.of(color("&7Position: &f" + (i + 1)), color("&7Waiting for " + modeLabel(mode))));
                head.setItemMeta(skull);
            } else {
                head = menuItem(Material.PLAYER_HEAD, "&e#" + (i + 1) + " &f" + entry.playerName,
                        List.of(color("&7Position: &f" + (i + 1))));
            }
            inv.setItem(slots[i++], head);
        }
        if (q.waiting.isEmpty()) inv.setItem(22, menuItem(Material.GRAY_DYE, "&7No players waiting", List.of()));
        if (q.waiting.size() > slots.length) inv.setItem(46, menuItem(Material.PAPER, "&e+" + (q.waiting.size() - slots.length) + " more",
                List.of(color("&7Only the first " + slots.length + " positions are shown."))));
        inv.setItem(49, menuItem(Material.ARROW, "&eBack to gamemodes", List.of()));
        inv.setItem(53, menuItem(Material.BARRIER, "&cClose", List.of()));
        viewer.openInventory(inv);
    }

    private Material getModeMaterial(String mode) {
        Material material = Material.matchMaterial(getModeItem(mode));
        return material == null ? Material.PAPER : material;
    }

    private ItemStack menuItem(Material material, String name, List<String> lore) {
        ItemStack item = new ItemStack(material);
        ItemMeta meta = item.getItemMeta();
        if (meta != null) {
            meta.setDisplayName(color(name));
            meta.setLore(lore);
            item.setItemMeta(meta);
        }
        return item;
    }

    @EventHandler public void onMenuClick(InventoryClickEvent event) {
        if (!(event.getWhoClicked() instanceof Player viewer)) return;
        if (!(event.getInventory().getHolder() instanceof MenuHolder holder)) return;
        event.setCancelled(true);
        if (event.getClickedInventory() == null || event.getClickedInventory() != event.getView().getTopInventory()) return;
        int slot = event.getRawSlot();
        if (holder.mode == null) {
            if (slot == 49) { viewer.closeInventory(); return; }
            int[] slots = {10, 12, 14, 16, 28, 30, 32, 34, 40};
            int index = -1;
            for (int i = 0; i < slots.length; i++) if (slots[i] == slot) { index = i; break; }
            if (index < 0) return;
            int current = 0;
            for (String mode : queues.keySet()) {
                if (current++ == index) { openQueueMenu(viewer, mode); return; }
            }
        } else {
            if (slot == 49) openMainMenu(viewer);
            else if (slot == 53) viewer.closeInventory();
        }
    }

    private static final class MenuHolder implements InventoryHolder {
        private final String mode;
        private Inventory inventory;
        private MenuHolder(String mode) { this.mode = mode; }
        @Override public Inventory getInventory() { return inventory; }
    }

    private int position(ModeQueue q, UUID id) { int i=1; for(QueueEntry e:q.waiting){if(e.playerId.equals(id))return i;i++;}return -1; }
    private void notifyQueuePositions(String mode, ModeQueue q) {
        int i=1; for(QueueEntry e:q.waiting){Player p=Bukkit.getPlayer(e.playerId);if(p!=null)p.sendMessage(color("&e"+modeLabel(mode)+" queue position: &f"+i));i++;}
    }
    private void notifyTesters(String message) { for(Player p:Bukkit.getOnlinePlayers())if(canUseTesterCommands(p))p.sendMessage(message); }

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