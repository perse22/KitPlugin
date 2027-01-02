package fr.kits;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.event.player.PlayerArmorStandManipulateEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import net.kyori.adventure.title.Title;
import java.time.Duration;
import org.bukkit.Location;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import io.papermc.paper.event.player.AsyncChatEvent;
import net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer;
import org.bukkit.event.EventPriority;
import java.util.concurrent.ConcurrentHashMap;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import org.bukkit.Registry;
import org.bukkit.inventory.meta.ArmorMeta;
import org.bukkit.inventory.meta.trim.ArmorTrim;
import org.bukkit.inventory.meta.trim.TrimMaterial;
import org.bukkit.inventory.meta.trim.TrimPattern;
import org.bukkit.NamespacedKey;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Villager;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.event.player.PlayerInteractEntityEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.util.*;

public class KitPlugin extends JavaPlugin implements Listener {

    private static final int SIZE = 41;       // 36 cases + 4 armures + main gauche
    private static final int OFFHAND = 40;
    private static final int SAVE_BUTTON = 44;

    private record Kit(Map<Integer, ItemStack> items, long cooldown) {}

    // Menu d'edition : layout[case du joueur] = case d'origine dans le kit (-1 = vide)
    private static class Editor implements InventoryHolder {
        String name;
        Kit kit;
        int[] layout;
        int selected = -1;
        Inventory inv;
        @Override public Inventory getInventory() { return inv; }
    }

    private final Map<String, Kit> kits = new TreeMap<>();
    private YamlConfiguration players;
    // cle interne du kit -> nom affiche (la cle ne change jamais, meme apres un renommage)
    private final Map<String, String> titles = new HashMap<>();
    private final Map<UUID, String> renaming = new ConcurrentHashMap<>();

    @Override
    public void onEnable() {
        getDataFolder().mkdirs();
        players = YamlConfiguration.loadConfiguration(new File(getDataFolder(), "players.yml"));
        YamlConfiguration yml = YamlConfiguration.loadConfiguration(new File(getDataFolder(), "kits.yml"));
        for (String name : yml.getKeys(false)) {
            Map<Integer, ItemStack> items = new HashMap<>();
            ConfigurationSection sec = yml.getConfigurationSection(name + ".items");
            if (sec != null) {
                for (String slot : sec.getKeys(false)) items.put(Integer.parseInt(slot), sec.getItemStack(slot));
            }
            kits.put(name, new Kit(items, yml.getLong(name + ".cooldown")));
            titles.put(name, yml.getString(name + ".title", name));
        }
        // case de l'enclume (0 a 8), modifiable dans config.yml
        getConfig().addDefault("spawn.slot", 8);
        getConfig().options().copyDefaults(true);
        saveConfig();
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getScheduler().runTaskTimer(this, this::updateAnvils, 20L, 10L);
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Editor
                    || p.getOpenInventory().getTopInventory().getHolder() instanceof TrimMenu
                    || p.getOpenInventory().getTopInventory().getHolder() instanceof KitList) p.closeInventory();
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (cmd.getName().equals("kitadmin")) return admin(sender, args);
        if (!(sender instanceof Player p)) {
            msg(sender, "Only players can use this command.", NamedTextColor.RED);
            return true;
        }
        if (cmd.getName().equals("trim")) {
            openTrim(p, null);
            return true;
        }
        boolean perso = args.length > 0 && (args[0].equalsIgnoreCase("edit") || args[0].equalsIgnoreCase("reset"));
        if (!perso && !p.hasPermission("kit.admin")) {
            msg(p, "You don't have permission.", NamedTextColor.RED);
            return true;
        }
        if (args.length == 0) {
            msg(p, "Kits: " + (kits.isEmpty() ? "none" : String.join(", ", kits.keySet().stream().map(this::title).toList())), NamedTextColor.GOLD);
            return true;
        }
        boolean edit = args[0].equalsIgnoreCase("edit");
        boolean reset = args[0].equalsIgnoreCase("reset");
        if (edit && args.length < 2) {
            openList(p, false);
            return true;
        }
        if (reset && args.length < 2) return false;
        String name = args[edit || reset ? 1 : 0].toLowerCase(Locale.ROOT);
        name = idOf(name);
        Kit kit = name == null ? null : kits.get(name);
        if (kit == null) {
            msg(p, "This kit doesn't exist.", NamedTextColor.RED);
        } else if (edit) {
            openEditor(p, name, kit);
        } else if (reset) {
            players.set(p.getUniqueId() + ".layouts." + name, null);
            savePlayers();
            msg(p, "Kit layout reset to default.", NamedTextColor.GREEN);
        } else if (args.length > 1) {
            // /kit <nom> <pseudo> (reserve aux admins, verifie plus haut)
            Player target = Bukkit.getPlayerExact(args[1]);
            if (target == null) {
                msg(p, "That player is not online.", NamedTextColor.RED);
            } else {
                players.set(target.getUniqueId() + ".used." + name, null); // ignore le delai
                give(target, name, kit);
                msg(p, "Kit " + title(name) + " given to " + target.getName() + ".", NamedTextColor.GREEN);
            }
        } else {
            give(p, name, kit);
        }
        return true;
    }

    private boolean admin(CommandSender sender, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("removenpc")) {
            removeNpc(sender);
            return true;
        }
        if (args.length == 2 && args[0].equalsIgnoreCase("anvil")
                && (args[1].equalsIgnoreCase("on") || args[1].equalsIgnoreCase("off"))) {
            getConfig().set("spawn.anvil", args[1].equalsIgnoreCase("on"));
            saveConfig();
            msg(sender, "Anvil " + args[1].toLowerCase(Locale.ROOT) + ".", NamedTextColor.GREEN);
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("item")) {
            itemCommand(sender, args);
            return true;
        }
        if (args.length >= 1 && args[0].equalsIgnoreCase("setspawn")) {
            setSpawnZone(sender, args);
            return true;
        }
        if (args.length == 1 && args[0].equalsIgnoreCase("rename")) {
            if (sender instanceof Player p) openList(p, true);
            else msg(sender, "You must be in game.", NamedTextColor.RED);
            return true;
        }
        if (args.length < 2) return false;
        String action = args[0].toLowerCase(Locale.ROOT);
        String name = args[1].toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z0-9_-]+") || name.equals("edit") || name.equals("reset")) {
            msg(sender, "Invalid name.", NamedTextColor.RED);
            return true;
        }
        String typed = name;
        String existing = idOf(typed);
        name = existing != null ? existing : newId(typed);
        Kit old = kits.get(name);
        if (action.equals("npc")) {
            if (!(sender instanceof Player p) || old == null) {
                msg(sender, "You must be in game and the kit must exist.", NamedTextColor.RED);
            } else {
                spawnNpc(p, name);
            }
            return true;
        }
        if (action.equals("delete")) {
            if (old == null) {
                msg(sender, "This kit doesn't exist.", NamedTextColor.RED);
                return true;
            }
            kits.remove(name);
            titles.remove(name);
        } else if (action.equals("create") || action.equals("update")) {
            if (!(sender instanceof Player p)) {
                msg(sender, "You must be in game.", NamedTextColor.RED);
                return true;
            }
            if (action.equals("create") == (old != null)) {
                msg(sender, old != null ? "This kit already exists (use update)." : "This kit doesn't exist.", NamedTextColor.RED);
                return true;
            }
            long cooldown = old == null ? 0 : old.cooldown();
            if (args.length > 2) {
                try {
                    cooldown = Math.max(0, Long.parseLong(args[2]));
                } catch (NumberFormatException e) {
                    return false;
                }
            }
            Map<Integer, ItemStack> items = new HashMap<>();
            for (int i = 0; i < SIZE; i++) {
                ItemStack item = p.getInventory().getItem(i);
                if (item != null && !item.isEmpty() && !isAnvil(item)) items.put(i, item.clone());
            }
            if (items.isEmpty()) {
                msg(sender, "Your inventory is empty.", NamedTextColor.RED);
                return true;
            }
            kits.put(name, new Kit(items, cooldown));
            titles.putIfAbsent(name, typed);
        } else {
            return false;
        }
        // Le contenu a change : les anciennes dispositions ne sont plus valables
        for (String uuid : players.getKeys(false)) players.set(uuid + ".layouts." + name, null);
        savePlayers();
        saveKits();
        msg(sender, "Kit " + typed + ": " + action + " done.", NamedTextColor.GREEN);
        return true;
    }

    private void spawnNpc(Player p, String name) {
        p.getWorld().spawn(p.getLocation(), Villager.class, v -> {
            v.getPersistentDataContainer().set(npcKey(), PersistentDataType.STRING, name);
            v.customName(Component.text("Kit " + title(name), NamedTextColor.GOLD));
            v.setCustomNameVisible(true);
            v.setAI(false);
            v.setInvulnerable(true);
            v.setSilent(true);
            v.setCollidable(false);
            v.setPersistent(true);
            v.setRemoveWhenFarAway(false);
        });
        msg(p, "NPC for kit " + title(name) + " placed.", NamedTextColor.GREEN);
    }

    private void removeNpc(CommandSender sender) {
        if (sender instanceof Player p) {
            Entity target = p.getTargetEntity(5);
            if (target != null && target.getPersistentDataContainer().has(npcKey())) {
                target.remove();
                msg(p, "NPC removed.", NamedTextColor.GREEN);
                return;
            }
        }
        msg(sender, "Look at a kit NPC (5 blocks max).", NamedTextColor.RED);
    }

    private NamespacedKey npcKey() {
        return new NamespacedKey(this, "kit");
    }

    @EventHandler
    public void onNpcClick(PlayerInteractEntityEvent e) {
        String name = e.getRightClicked().getPersistentDataContainer().get(npcKey(), PersistentDataType.STRING);
        if (name == null) return;
        e.setCancelled(true); // pas de menu d'echange
        if (e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        Kit kit = kits.get(name);
        if (kit != null) e.getRightClicked().customName(Component.text("Kit " + title(name), NamedTextColor.GOLD));
        if (!p.hasPermission("kit.use")) return;
        if (kit == null) msg(p, "This kit no longer exists.", NamedTextColor.RED);
        else give(p, name, kit);
    }

    @EventHandler
    public void onNpcDamage(EntityDamageEvent e) {
        if (e.getEntity().getPersistentDataContainer().has(npcKey())) e.setCancelled(true);
    }

    // pattern == null : choix du motif ; sinon : choix de la matiere
    private static class TrimMenu implements InventoryHolder {
        TrimPattern pattern;
        final Map<Integer, Object> choices = new HashMap<>();
        Inventory inv;
        @Override public Inventory getInventory() { return inv; }
    }

    private Registry<TrimPattern> patterns() {
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_PATTERN);
    }

    private Registry<TrimMaterial> materials() {
        return RegistryAccess.registryAccess().getRegistry(RegistryKey.TRIM_MATERIAL);
    }

    private void openTrim(Player p, TrimPattern pattern) {
        TrimMenu menu = new TrimMenu();
        menu.pattern = pattern;
        menu.inv = Bukkit.createInventory(menu, 27, Component.text(pattern == null ? "Trim: pattern" : "Trim: material"));
        int slot = 0;
        if (pattern == null) {
            for (TrimPattern value : patterns()) {
                String key = patterns().getKey(value).getKey();
                addChoice(menu, slot++, value, key, key.toUpperCase(Locale.ROOT) + "_ARMOR_TRIM_SMITHING_TEMPLATE");
            }
        } else {
            for (TrimMaterial value : materials()) {
                String key = materials().getKey(value).getKey();
                String icon = switch (key) {
                    case "iron", "gold", "copper", "netherite" -> key.toUpperCase(Locale.ROOT) + "_INGOT";
                    case "lapis" -> "LAPIS_LAZULI";
                    case "amethyst" -> "AMETHYST_SHARD";
                    case "resin" -> "RESIN_BRICK";
                    default -> key.toUpperCase(Locale.ROOT);
                };
                addChoice(menu, slot++, value, key, icon);
            }
        }
        menu.inv.setItem(26, button(Material.BARRIER, "Remove my trim"));
        p.openInventory(menu.inv);
    }

    private void addChoice(TrimMenu menu, int slot, Object value, String name, String icon) {
        if (slot >= 26) return;
        Material type = Material.matchMaterial(icon);
        menu.choices.put(slot, value);
        menu.inv.setItem(slot, button(type == null ? Material.PAPER : type, name));
    }

    @EventHandler
    public void onTrimClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof TrimMenu menu)) return;
        e.setCancelled(true);
        if (e.getClickedInventory() != menu.inv) return;
        Player p = (Player) e.getWhoClicked();
        Object choice = menu.choices.get(e.getSlot());
        String path = p.getUniqueId() + ".trim";
        if (e.getSlot() == 26) {
            players.set(path, null);
            savePlayers();
            msg(p, "Trim removed from your next kits.", NamedTextColor.GREEN);
            Bukkit.getScheduler().runTask(this, () -> p.closeInventory());
        } else if (choice instanceof TrimPattern pattern) {
            Bukkit.getScheduler().runTask(this, () -> openTrim(p, pattern));
        } else if (choice instanceof TrimMaterial material) {
            players.set(path + ".pattern", patterns().getKey(menu.pattern).getKey());
            players.set(path + ".material", materials().getKey(material).getKey());
            savePlayers();
            msg(p, "Trim saved for all your kits.", NamedTextColor.GREEN);
            Bukkit.getScheduler().runTask(this, () -> p.closeInventory());
        }
    }

    private void applyTrim(Player p, ItemStack item) {
        String pattern = players.getString(p.getUniqueId() + ".trim.pattern");
        String material = players.getString(p.getUniqueId() + ".trim.material");
        if (pattern == null || material == null || !(item.getItemMeta() instanceof ArmorMeta meta)) return;
        TrimPattern tp = patterns().get(NamespacedKey.minecraft(pattern));
        TrimMaterial tm = materials().get(NamespacedKey.minecraft(material));
        if (tp == null || tm == null) return;
        meta.setTrim(new ArmorTrim(tm, tp));
        item.setItemMeta(meta);
    }

    private static class KitList implements InventoryHolder {
        boolean rename;
        final Map<Integer, String> ids = new HashMap<>();
        Inventory inv;
        @Override public Inventory getInventory() { return inv; }
    }

    private String title(String id) {
        return titles.getOrDefault(id, id);
    }

    private String idOf(String name) {
        for (String id : kits.keySet()) {
            if (title(id).equalsIgnoreCase(name)) return id;
        }
        return null;
    }

    private String newId(String name) {
        String id = name;
        for (int i = 2; kits.containsKey(id); i++) id = name + "_" + i;
        return id;
    }

    private void openList(Player p, boolean rename) {
        if (kits.isEmpty()) {
            msg(p, "There are no kits yet.", NamedTextColor.RED);
            return;
        }
        KitList list = new KitList();
        list.rename = rename;
        list.inv = Bukkit.createInventory(list, 54, Component.text(rename ? "Rename a kit" : "Edit a kit"));
        int slot = 0;
        for (Map.Entry<String, Kit> entry : kits.entrySet()) {
            if (slot >= 54) break;
            ItemStack first = entry.getValue().items().values().stream().findFirst().orElse(null);
            Material icon = first == null ? Material.CHEST : first.getType();
            list.ids.put(slot, entry.getKey());
            list.inv.setItem(slot++, button(icon, title(entry.getKey())));
        }
        p.openInventory(list.inv);
    }

    @EventHandler
    public void onListClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof KitList list)) return;
        e.setCancelled(true);
        String id = e.getClickedInventory() == list.inv ? list.ids.get(e.getSlot()) : null;
        if (id == null) return;
        Player p = (Player) e.getWhoClicked();
        Bukkit.getScheduler().runTask(this, () -> {
            Kit kit = kits.get(id);
            p.closeInventory();
            if (kit == null) return;
            if (!list.rename) {
                openEditor(p, id, kit);
            } else if (p.hasPermission("kit.admin")) {
                renaming.put(p.getUniqueId(), id);
                msg(p, "Type the new name for " + title(id) + " in chat (or: cancel).", NamedTextColor.YELLOW);
            }
        });
    }

    @EventHandler(priority = EventPriority.LOWEST)
    public void onChat(AsyncChatEvent e) {
        String id = renaming.remove(e.getPlayer().getUniqueId());
        if (id == null) return;
        e.setCancelled(true);
        String name = PlainTextComponentSerializer.plainText().serialize(e.message()).trim().toLowerCase(Locale.ROOT);
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTask(this, () -> rename(p, id, name));
    }

    private void rename(Player p, String id, String name) {
        if (name.equals("cancel") || !kits.containsKey(id)) {
            msg(p, "Rename cancelled.", NamedTextColor.YELLOW);
            return;
        }
        String other = idOf(name);
        if (!name.matches("[a-z0-9_-]+") || name.equals("edit") || name.equals("reset")
                || (other != null && !other.equals(id))) {
            msg(p, "Invalid or already used name (letters, numbers, - and _ only).", NamedTextColor.RED);
            return;
        }
        titles.put(id, name);
        saveKits();
        for (var world : Bukkit.getWorlds()) {
            for (Villager v : world.getEntitiesByClass(Villager.class)) {
                if (id.equals(v.getPersistentDataContainer().get(npcKey(), PersistentDataType.STRING))) {
                    v.customName(Component.text("Kit " + name, NamedTextColor.GOLD));
                }
            }
        }
        msg(p, "Kit renamed to " + name + ".", NamedTextColor.GREEN);
    }

    // ---------- Enclume du spawn ----------

    private static class CustomMenu implements InventoryHolder {
        Inventory inv;
        @Override public Inventory getInventory() { return inv; }
    }

    private NamespacedKey anvilKey() {
        return new NamespacedKey(this, "anvil");
    }

    private boolean isAnvil(ItemStack item) {
        return item != null && item.hasItemMeta()
                && (item.getItemMeta().getPersistentDataContainer().has(anvilKey())
                || item.getItemMeta().getPersistentDataContainer().has(itemKey()));
    }

    private NamespacedKey itemKey() {
        return new NamespacedKey(this, "spawnitem");
    }

    private Map<Integer, ItemStack> spawnItems() {
        Map<Integer, ItemStack> result = new HashMap<>();
        ItemStack anvil = button(Material.ANVIL, "Customize");
        ItemMeta meta = anvil.getItemMeta();
        meta.getPersistentDataContainer().set(anvilKey(), PersistentDataType.BYTE, (byte) 1);
        anvil.setItemMeta(meta);
        if (getConfig().getBoolean("spawn.anvil", true)) {
            result.put(Math.max(0, Math.min(8, getConfig().getInt("spawn.slot", 8))), anvil);
        }
        ConfigurationSection sec = getConfig().getConfigurationSection("items");
        if (sec != null) {
            for (String name : sec.getKeys(false)) {
                ItemStack item = sec.getItemStack(name + ".item");
                if (item != null) result.putIfAbsent(sec.getInt(name + ".slot"), item);
            }
        }
        return result;
    }

    private void itemCommand(CommandSender sender, String[] args) {
        String help = "/kitadmin item add <name> <slot 1-9> <action> | action <name> <action> | remove <name> | list";
        String sub = args.length > 1 ? args[1].toLowerCase(Locale.ROOT) : "";
        ConfigurationSection sec = getConfig().getConfigurationSection("items");
        if (sub.equals("list")) {
            msg(sender, "Items: " + (sec == null ? "none" : String.join(", ", sec.getKeys(false))), NamedTextColor.GOLD);
            return;
        }
        if (args.length < 3 || !args[2].matches("[A-Za-z0-9_-]+")) {
            msg(sender, help, NamedTextColor.RED);
            return;
        }
        String name = args[2].toLowerCase(Locale.ROOT);
        String path = "items." + name;
        if (sub.equals("add") && args.length >= 5 && sender instanceof Player p) {
            ItemStack hand = p.getInventory().getItemInMainHand();
            int slot;
            try {
                slot = Integer.parseInt(args[3]) - 1;
            } catch (NumberFormatException e) {
                slot = -1;
            }
            Map<Integer, ItemStack> used = spawnItems();
            boolean sameSlot = getConfig().contains(path) && getConfig().getInt(path + ".slot") == slot;
            if (hand.isEmpty() || isAnvil(hand) || slot < 0 || slot > 8 || (used.containsKey(slot) && !sameSlot)) {
                msg(sender, "Hold a normal item and choose a free slot (1-9).", NamedTextColor.RED);
                return;
            }
            ItemStack item = hand.asOne();
            ItemMeta meta = item.getItemMeta();
            meta.getPersistentDataContainer().set(itemKey(), PersistentDataType.STRING, name);
            item.setItemMeta(meta);
            getConfig().set(path + ".slot", slot);
            getConfig().set(path + ".item", item);
            getConfig().set(path + ".actions", List.of(String.join(" ", Arrays.copyOfRange(args, 4, args.length))));
        } else if (sub.equals("action") && args.length >= 4 && getConfig().contains(path)) {
            List<String> actions = getConfig().getStringList(path + ".actions");
            actions.add(String.join(" ", Arrays.copyOfRange(args, 3, args.length)));
            getConfig().set(path + ".actions", actions);
        } else if (sub.equals("remove") && getConfig().contains(path)) {
            getConfig().set(path, null);
        } else {
            msg(sender, help, NamedTextColor.RED);
            return;
        }
        saveConfig();
        msg(sender, "Item " + name + " saved.", NamedTextColor.GREEN);
    }

    // action : "commande" (par le joueur), "console:commande" ou "message:texte"
    private void runActions(Player p, String name) {
        for (String raw : getConfig().getStringList("items." + name + ".actions")) {
            String action = raw.replace("{player}", p.getName());
            if (action.startsWith("console:")) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), action.substring(8).trim().replaceFirst("^/", ""));
            } else if (action.startsWith("message:")) {
                msg(p, action.substring(8).trim(), NamedTextColor.WHITE);
            } else {
                p.performCommand(action.replaceFirst("^/", ""));
            }
        }
    }

    @EventHandler
    public void onLockedEntityUse(PlayerInteractEntityEvent e) {
        // empeche de mettre un objet verrouille dans un cadre
        if (isAnvil(e.getPlayer().getInventory().getItem(e.getHand()))) e.setCancelled(true);
    }

    @EventHandler
    public void onLockedArmorStand(PlayerArmorStandManipulateEvent e) {
        if (isAnvil(e.getPlayerItem())) e.setCancelled(true);
    }

    private void setSpawnZone(CommandSender sender, String[] args) {
        if (!(sender instanceof Player p)) {
            msg(sender, "You must be in game.", NamedTextColor.RED);
            return;
        }
        int radius = 30;
        if (args.length > 1) {
            try {
                radius = Integer.parseInt(args[1]);
            } catch (NumberFormatException e) {
                msg(p, "The radius must be a number.", NamedTextColor.RED);
                return;
            }
        }
        getConfig().set("spawn.location", p.getLocation());
        getConfig().set("spawn.radius", radius);
        saveConfig();
        msg(p, "Spawn zone set (radius " + radius + " blocks).", NamedTextColor.GREEN);
    }

    private void updateAnvils() {
        Location spawn = getConfig().getLocation("spawn.location");
        double radius = getConfig().getInt("spawn.radius");
        for (Player p : Bukkit.getOnlinePlayers()) {
            boolean inside = spawn != null && p.getWorld().equals(spawn.getWorld())
                    && p.getLocation().distanceSquared(spawn) <= radius * radius;
            PlayerInventory inv = p.getInventory();
            Map<Integer, ItemStack> wanted = inside ? spawnItems() : Map.of();
            for (int i = 0; i < SIZE; i++) {
                ItemStack current = inv.getItem(i);
                ItemStack want = wanted.get(i);
                if (isAnvil(current) && (want == null || !current.isSimilar(want))) {
                    inv.setItem(i, null);
                    current = null;
                }
                if (want != null && (current == null || current.isEmpty())) inv.setItem(i, want.clone());
            }
        }
    }

    private void openCustomMenu(Player p) {
        CustomMenu menu = new CustomMenu();
        menu.inv = Bukkit.createInventory(menu, 27, Component.text("What do you want to customize?"));
        menu.inv.setItem(11, button(Material.SENTRY_ARMOR_TRIM_SMITHING_TEMPLATE, "Custom Trims"));
        menu.inv.setItem(15, button(Material.CHEST, "Custom Kits"));
        p.openInventory(menu.inv);
    }

    @EventHandler
    public void onAnvilUse(PlayerInteractEvent e) {
        if (!isAnvil(e.getItem()) || !e.getAction().isRightClick()) return;
        e.setCancelled(true); // empeche de poser l'enclume
        if (e.getHand() != EquipmentSlot.HAND) return;
        String custom = e.getItem().getItemMeta().getPersistentDataContainer().get(itemKey(), PersistentDataType.STRING);
        if (custom != null) runActions(e.getPlayer(), custom);
        else if (e.getPlayer().hasPermission("kit.use")) openCustomMenu(e.getPlayer());
    }

    @EventHandler
    public void onCustomClick(InventoryClickEvent e) {
        Player p = (Player) e.getWhoClicked();
        int hotbar = e.getHotbarButton();
        if (isAnvil(e.getCurrentItem()) || isAnvil(e.getCursor())
                || (hotbar >= 0 && isAnvil(p.getInventory().getItem(hotbar)))
                || (e.getClick() == ClickType.SWAP_OFFHAND && isAnvil(p.getInventory().getItemInOffHand()))) {
            e.setCancelled(true);
        }
        if (!(e.getView().getTopInventory().getHolder() instanceof CustomMenu menu)) return;
        e.setCancelled(true);
        if (e.getClickedInventory() != menu.inv) return;
        if (e.getSlot() == 11) Bukkit.getScheduler().runTask(this, () -> openTrim(p, null));
        if (e.getSlot() == 15) Bukkit.getScheduler().runTask(this, () -> openList(p, false));
    }

    @EventHandler
    public void onCustomDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof CustomMenu) e.setCancelled(true);
    }

    @EventHandler
    public void onAnvilDrop(PlayerDropItemEvent e) {
        if (isAnvil(e.getItemDrop().getItemStack())) e.setCancelled(true);
    }

    @EventHandler
    public void onAnvilSwap(PlayerSwapHandItemsEvent e) {
        if (isAnvil(e.getMainHandItem()) || isAnvil(e.getOffHandItem())) e.setCancelled(true);
    }

    @EventHandler
    public void onAnvilDeath(PlayerDeathEvent e) {
        e.getDrops().removeIf(this::isAnvil);
    }

    private int[] layout(Player p, String name, Kit kit) {
        int[] def = new int[SIZE];
        for (int i = 0; i < SIZE; i++) def[i] = kit.items().containsKey(i) ? i : -1;
        List<Integer> saved = players.getIntegerList(p.getUniqueId() + ".layouts." + name);
        if (saved.size() != SIZE) return def;
        int[] result = saved.stream().mapToInt(Integer::intValue).toArray();
        // Securite : la disposition doit contenir exactement les memes objets que le kit
        int[] a = result.clone(), b = def.clone();
        Arrays.sort(a);
        Arrays.sort(b);
        return Arrays.equals(a, b) ? result : def;
    }

    private final Set<UUID> countingDown = new HashSet<>();
    private final Set<UUID> frozen = new HashSet<>();

    // 1 s de pause, puis 3, 2, 1, puis le kit
    private void give(Player p, String name, Kit kit) {
        UUID id = p.getUniqueId();
        long left = players.getLong(id + ".used." + name) + kit.cooldown() * 1000 - System.currentTimeMillis();
        if (left > 0 && !p.hasPermission("kit.admin")) {
            msg(p, "Please wait " + (left + 999) / 1000 + " s.", NamedTextColor.RED);
            return;
        }
        if (!countingDown.add(id)) return; // deja en cours
        // apres la pause de 1 s : obscurite et blocage
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (!p.isOnline() || kits.get(name) != kit) return;
            p.getInventory().clear(); // vide apres la pause de 1 s, avant le 3, 2, 1
            frozen.add(id);
            p.addPotionEffect(new PotionEffect(PotionEffectType.DARKNESS, 60, 0, false, false, false));
        }, 20L);
        for (int i = 3; i >= 1; i--) {
            int number = i;
            Bukkit.getScheduler().runTaskLater(this, () -> {
                if (p.isOnline()) p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_HAT, 1f, 1f);
                if (p.isOnline()) p.showTitle(Title.title(Component.text(number, NamedTextColor.GOLD), Component.empty(),
                        Title.Times.times(Duration.ZERO, Duration.ofSeconds(1), Duration.ZERO)));
            }, 20L * (4 - i));
        }
        Bukkit.getScheduler().runTaskLater(this, () -> {
            countingDown.remove(id);
            frozen.remove(id);
            // le joueur a pu se deconnecter, et le kit changer, pendant le compte a rebours
            if (p.isOnline() && kits.get(name) == kit) deliver(p, name, kit);
        }, 80L);
    }

    // Bloque les deplacements pendant le compte a rebours (on peut regarder autour et tomber)
    @EventHandler
    public void onFreeze(PlayerMoveEvent e) {
        if (!frozen.contains(e.getPlayer().getUniqueId())) return;
        Location from = e.getFrom();
        Location to = e.getTo();
        if (from.getX() == to.getX() && from.getZ() == to.getZ() && to.getY() <= from.getY()) return;
        Location stay = from.clone();
        stay.setY(Math.min(from.getY(), to.getY()));
        stay.setYaw(to.getYaw());
        stay.setPitch(to.getPitch());
        e.setTo(stay);
    }

    private void deliver(Player p, String name, Kit kit) {
        String path = p.getUniqueId() + ".used." + name;
        long left = players.getLong(path) + kit.cooldown() * 1000 - System.currentTimeMillis();
        if (left > 0 && !p.hasPermission("kit.admin")) {
            msg(p, "Please wait " + (left + 999) / 1000 + " s.", NamedTextColor.RED);
            return;
        }
        int[] layout = layout(p, name, kit);
        PlayerInventory inv = p.getInventory();
        inv.clear(); // vide inventaire, armure et main gauche
        List<ItemStack> overflow = new ArrayList<>();
        for (int i = 0; i < SIZE; i++) {
            if (layout[i] < 0) continue;
            ItemStack item = kit.items().get(layout[i]).clone();
            applyTrim(p, item);
            ItemStack current = inv.getItem(i);
            if (current == null || current.isEmpty()) inv.setItem(i, item);
            else overflow.add(item);
        }
        inv.addItem(overflow.toArray(ItemStack[]::new)).values()
                .forEach(rest -> p.getWorld().dropItemNaturally(p.getLocation(), rest));
        players.set(path, System.currentTimeMillis());
        savePlayers();
        msg(p, "Kit " + title(name) + " received!", NamedTextColor.GREEN);
        p.playSound(p.getLocation(), Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1f, 1f);
    }

    // Menu : lignes 1-3 = inventaire, ligne 4 = barre rapide, ligne 5 = main gauche + bouton
    private static int toPlayerSlot(int gui) {
        if (gui >= 0 && gui < 27) return gui + 9;
        if (gui >= 27 && gui < 36) return gui - 27;
        return gui == 36 ? OFFHAND : -1;
    }

    private void openEditor(Player p, String name, Kit kit) {
        Editor ed = new Editor();
        ed.name = name;
        ed.kit = kit;
        ed.layout = layout(p, name, kit);
        ed.inv = Bukkit.createInventory(ed, 45, Component.text("Editing: " + title(name)));
        for (int gui = 37; gui < 44; gui++) ed.inv.setItem(gui, button(Material.GRAY_STAINED_GLASS_PANE, " "));
        ed.inv.setItem(SAVE_BUTTON, button(Material.LIME_CONCRETE, "Save"));
        render(ed);
        p.openInventory(ed.inv);
        msg(p, "Click two slots to swap them. Bottom-left slot = off hand.", NamedTextColor.YELLOW);
    }

    private void render(Editor ed) {
        for (int gui = 0; gui <= 36; gui++) {
            int src = ed.layout[toPlayerSlot(gui)];
            ed.inv.setItem(gui, src < 0 ? null : ed.kit.items().get(src).clone());
        }
    }

    private ItemStack button(Material type, String text) {
        ItemStack item = new ItemStack(type);
        ItemMeta meta = item.getItemMeta();
        meta.displayName(Component.text(text));
        item.setItemMeta(meta);
        return item;
    }

    // Tous les clics sont annules : aucun objet ne peut sortir du menu (pas de duplication)
    @EventHandler
    public void onClick(InventoryClickEvent e) {
        if (!(e.getView().getTopInventory().getHolder() instanceof Editor ed)) return;
        e.setCancelled(true);
        if (e.getClickedInventory() != ed.inv || !e.isLeftClick() || e.isShiftClick()) return;
        Player p = (Player) e.getWhoClicked();
        if (e.getSlot() == SAVE_BUTTON) {
            if (kits.get(ed.name) != ed.kit) {
                msg(p, "An admin changed this kit, please reopen the menu.", NamedTextColor.RED);
            } else {
                players.set(p.getUniqueId() + ".layouts." + ed.name, Arrays.stream(ed.layout).boxed().toList());
                savePlayers();
                msg(p, "Your kit layout has been saved.", NamedTextColor.GREEN);
            }
            Bukkit.getScheduler().runTask(this, () -> p.closeInventory());
            return;
        }
        int slot = toPlayerSlot(e.getSlot());
        if (slot < 0) return;
        if (ed.selected < 0) {
            ed.selected = slot;
            p.sendActionBar(Component.text("Slot selected, click the destination."));
        } else {
            int tmp = ed.layout[ed.selected];
            ed.layout[ed.selected] = ed.layout[slot];
            ed.layout[slot] = tmp;
            ed.selected = -1;
            render(ed);
        }
    }

    @EventHandler
    public void onDrag(InventoryDragEvent e) {
        if (e.getView().getTopInventory().getHolder() instanceof Editor
                || e.getView().getTopInventory().getHolder() instanceof TrimMenu
                || e.getView().getTopInventory().getHolder() instanceof KitList) e.setCancelled(true);
    }

    private void saveKits() {
        YamlConfiguration yml = new YamlConfiguration();
        kits.forEach((name, kit) -> {
            yml.set(name + ".cooldown", kit.cooldown());
            yml.set(name + ".title", title(name));
            kit.items().forEach((slot, item) -> yml.set(name + ".items." + slot, item));
        });
        save(yml, "kits.yml");
    }

    private void savePlayers() {
        save(players, "players.yml");
    }

    private void save(YamlConfiguration yml, String file) {
        try {
            yml.save(new File(getDataFolder(), file));
        } catch (IOException ex) {
            getLogger().severe("Could not save " + file + " : " + ex.getMessage());
        }
    }

    private void msg(CommandSender to, String text, NamedTextColor color) {
        to.sendMessage(Component.text(text, color));
    }
}
