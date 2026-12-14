package com.manilamc.mctierlist;

import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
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

import org.bukkit.configuration.file.YamlConfiguration;
import java.io.File;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;

public final class McTierListPlugin extends JavaPlugin implements Listener, CommandExecutor {
    private final Map<String, ModeQueue> queues = new HashMap<>();
    private final Map<UUID, TestSession> sessions = new ConcurrentHashMap<>();
    private final Map<UUID, Map<String, String>> tierCache = new ConcurrentHashMap<>();
    private File tiersFile;
    private YamlConfiguration tiersData;

    @Override public void onEnable() {
        saveDefaultConfig();
        getServer().getPluginManager().registerEvents(this, this);
        Objects.requireNonNull(getCommand("tiertest")).setExecutor(this);
        Objects.requireNonNull(getCommand("tiertest")).setTabCompleter(new TierTestTabCompleter(this));
        var gamemodes = getConfig().getConfigurationSection("gamemodes");
        if (gamemodes != null) {
            for (String mode : gamemodes.getKeys(false)) queues.put(mode.toLowerCase(Locale.ROOT), new ModeQueue());
        }
        // Load tiers only after gamemodes are registered; otherwise valid saved modes are discarded.
        loadLocalTiers();
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            new TierPlaceholderExpansion(this).register();
            getLogger().info("PlaceholderAPI expansion registered using local tier storage.");
        }
        getLogger().info("McTierList enabled with " + queues.size() + " gamemodes.");
    }

    @Override public void onDisable() { saveLocalTiers(); queues.clear(); sessions.clear(); }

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
            case "set" -> { if (requireStaff(player)) setTierCommand(player, args); }
            case "clear" -> { if (requireStaff(player)) clearTierCommand(player, args); }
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
        setLocalTier(s.playerId, s.mode, tier);
        ModeQueue q=queues.get(s.mode);if(q!=null)q.active=null;sessions.remove(tester.getUniqueId());
        Player target=Bukkit.getPlayer(s.playerId);if(target!=null)target.sendMessage(color("&aYour "+modeLabel(s.mode)+" tier is now &b"+tier+"&a."));
        tester.sendMessage(color("&aSaved "+s.playerName+" tier locally: &b"+tier));
        if(q!=null)startNext(tester,s.mode);
    }

    private void setTierCommand(Player sender, String[] args) {
        if (args.length < 4) { sender.sendMessage(color("&cUsage: /tiertest set <player> <gamemode> <tier>")); return; }
        OfflinePlayer target = Bukkit.getOfflinePlayer(args[1]);
        String mode = normalizeMode(args[2]);
        if (!queues.containsKey(mode)) { sender.sendMessage(color("&cUnknown gamemode.")); return; }
        String tier = args[3].toUpperCase(Locale.ROOT);
        if (!getAllowedTiers(mode).contains(tier)) { sender.sendMessage(color("&cInvalid tier. Allowed: &f" + String.join(", ", getAllowedTiers(mode)))); return; }
        setLocalTier(target.getUniqueId(), mode, tier);
        sender.sendMessage(color("&aSet &f" + args[1] + "&a's " + modeLabel(mode) + " tier to &b" + tier + "&a."));
    }

    private void clearTierCommand(Player sender, String[] args) {
        if (args.length < 3) { sender.sendMessage(color("&cUsage: /tiertest clear <player> <gamemode>")); return; }
        OfflinePlayer target = Bukkit.getOfflinePlayer(args[1]);
        String mode = normalizeMode(args[2]);
        if (!queues.containsKey(mode)) { sender.sendMessage(color("&cUnknown gamemode.")); return; }
        Map<String,String> values = new HashMap<>(tierCache.getOrDefault(target.getUniqueId(), Map.of()));
        values.remove(mode); tierCache.put(target.getUniqueId(), Map.copyOf(values));
        tiersData.set(target.getUniqueId() + "." + mode, null); saveLocalTiers();
        sender.sendMessage(color("&aCleared &f" + args[1] + "&a's tier for " + modeLabel(mode) + "."));
    }

    private void loadLocalTiers() {
        if (!getDataFolder().exists()) getDataFolder().mkdirs();
        tiersFile = new File(getDataFolder(), "tiers.yml");
        tiersData = YamlConfiguration.loadConfiguration(tiersFile);
        for (String id : tiersData.getKeys(false)) try {
            UUID uuid = UUID.fromString(id); Map<String,String> values = new HashMap<>();
            var section = tiersData.getConfigurationSection(id);
            if (section != null) for (String mode : section.getKeys(false)) {
                String tier = section.getString(mode, "").toUpperCase(Locale.ROOT);
                if (queues.containsKey(mode) && getAllowedTiers(mode).contains(tier)) values.put(mode, tier);
            }
            tierCache.put(uuid, Map.copyOf(values));
        } catch (IllegalArgumentException ex) { getLogger().warning("Ignoring invalid UUID in tiers.yml: " + id); }
    }

    private void setLocalTier(UUID uuid, String mode, String tier) {
        Map<String,String> values = new HashMap<>(tierCache.getOrDefault(uuid, Map.of()));
        values.put(mode, tier); tierCache.put(uuid, Map.copyOf(values));
        tiersData.set(uuid + "." + mode, tier); saveLocalTiers();
    }

    private void saveLocalTiers() {
        if (tiersData == null || tiersFile == null) return;
        try { tiersData.save(tiersFile); }
        catch (java.io.IOException ex) { getLogger().severe("Could not save tiers.yml: " + ex.getMessage()); }
    }

    private void cancelTest(Player tester) {
        TestSession s=sessions.remove(tester.getUniqueId());if(s==null){tester.sendMessage(color("&cNo active test."));return;}
        ModeQueue q=queues.get(s.mode);if(q!=null)q.active=null;Player target=Bukkit.getPlayer(s.playerId);
        if(target!=null)target.sendMessage(color("&cYour "+modeLabel(s.mode)+" test was cancelled."));
        tester.sendMessage(color("&eTest cancelled."));if(q!=null)startNext(tester,s.mode);
    }

    @EventHandler public void onJoin(PlayerJoinEvent event) { }

    public String getCachedTier(UUID playerId, String gamemode) {
        return tierCache.getOrDefault(playerId, Map.of()).getOrDefault(normalizeMode(gamemode), "");
    }

    public String getModeItem(String gamemode) {
        return getConfig().getString("gamemodes." + gamemode.toLowerCase(Locale.ROOT) + ".icon", "PAPER");
    }

    public String getModeDisplayName(String gamemode) {
        return getConfig().getString("gamemodes." + gamemode.toLowerCase(Locale.ROOT) + ".display-name", gamemode);
    }

    @EventHandler public void onQuit(PlayerQuitEvent event) {
        // Keep tierCache populated across player sessions; tiers are persistent player data.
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