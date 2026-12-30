package fr.kits;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import org.bukkit.Bukkit;
import org.bukkit.Material;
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
        }
        getServer().getPluginManager().registerEvents(this, this);
    }

    @Override
    public void onDisable() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getOpenInventory().getTopInventory().getHolder() instanceof Editor
                    || p.getOpenInventory().getTopInventory().getHolder() instanceof TrimMenu) p.closeInventory();
        }
    }

    @Override
    public boolean onCommand(CommandSender sender, Command cmd, String label, String[] args) {
        if (cmd.getName().equals("kitadmin")) return admin(sender, args);
        if (!(sender instanceof Player p)) {
            msg(sender, "Commande reservee aux joueurs.", NamedTextColor.RED);
            return true;
        }
        if (cmd.getName().equals("trim")) {
            openTrim(p, null);
            return true;
        }
        boolean perso = args.length > 0 && (args[0].equalsIgnoreCase("edit") || args[0].equalsIgnoreCase("reset"));
        if (!perso && !p.hasPermission("kit.admin")) {
            msg(p, "Tu n'as pas la permission.", NamedTextColor.RED);
            return true;
        }
        if (args.length == 0) {
            msg(p, "Kits : " + (kits.isEmpty() ? "aucun" : String.join(", ", kits.keySet())), NamedTextColor.GOLD);
            return true;
        }
        boolean edit = args[0].equalsIgnoreCase("edit");
        boolean reset = args[0].equalsIgnoreCase("reset");
        if ((edit || reset) && args.length < 2) return false;
        String name = args[edit || reset ? 1 : 0].toLowerCase(Locale.ROOT);
        Kit kit = kits.get(name);
        if (kit == null) {
            msg(p, "Ce kit n'existe pas.", NamedTextColor.RED);
        } else if (edit) {
            openEditor(p, name, kit);
        } else if (reset) {
            players.set(p.getUniqueId() + ".layouts." + name, null);
            savePlayers();
            msg(p, "Kit remis par defaut.", NamedTextColor.GREEN);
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
        if (args.length < 2) return false;
        String action = args[0].toLowerCase(Locale.ROOT);
        String name = args[1].toLowerCase(Locale.ROOT);
        if (!name.matches("[a-z0-9_-]+") || name.equals("edit") || name.equals("reset")) {
            msg(sender, "Nom invalide.", NamedTextColor.RED);
            return true;
        }
        Kit old = kits.get(name);
        if (action.equals("npc")) {
            if (!(sender instanceof Player p) || old == null) {
                msg(sender, "Il faut etre en jeu et le kit doit exister.", NamedTextColor.RED);
            } else {
                spawnNpc(p, name);
            }
            return true;
        }
        if (action.equals("delete")) {
            if (old == null) {
                msg(sender, "Ce kit n'existe pas.", NamedTextColor.RED);
                return true;
            }
            kits.remove(name);
        } else if (action.equals("create") || action.equals("update")) {
            if (!(sender instanceof Player p)) {
                msg(sender, "Il faut etre en jeu.", NamedTextColor.RED);
                return true;
            }
            if (action.equals("create") == (old != null)) {
                msg(sender, old != null ? "Ce kit existe deja (utilise update)." : "Ce kit n'existe pas.", NamedTextColor.RED);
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
                if (item != null && !item.isEmpty()) items.put(i, item.clone());
            }
            if (items.isEmpty()) {
                msg(sender, "Ton inventaire est vide.", NamedTextColor.RED);
                return true;
            }
            kits.put(name, new Kit(items, cooldown));
        } else {
            return false;
        }
        // Le contenu a change : les anciennes dispositions ne sont plus valables
        for (String uuid : players.getKeys(false)) players.set(uuid + ".layouts." + name, null);
        savePlayers();
        saveKits();
        msg(sender, "Kit " + name + " : " + action + " OK.", NamedTextColor.GREEN);
        return true;
    }

    private void spawnNpc(Player p, String name) {
        p.getWorld().spawn(p.getLocation(), Villager.class, v -> {
            v.getPersistentDataContainer().set(npcKey(), PersistentDataType.STRING, name);
            v.customName(Component.text("Kit " + name, NamedTextColor.GOLD));
            v.setCustomNameVisible(true);
            v.setAI(false);
            v.setInvulnerable(true);
            v.setSilent(true);
            v.setCollidable(false);
            v.setPersistent(true);
            v.setRemoveWhenFarAway(false);
        });
        msg(p, "PNJ du kit " + name + " place.", NamedTextColor.GREEN);
    }

    private void removeNpc(CommandSender sender) {
        if (sender instanceof Player p) {
            Entity target = p.getTargetEntity(5);
            if (target != null && target.getPersistentDataContainer().has(npcKey())) {
                target.remove();
                msg(p, "PNJ supprime.", NamedTextColor.GREEN);
                return;
            }
        }
        msg(sender, "Regarde un PNJ de kit (5 blocs maximum).", NamedTextColor.RED);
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
        if (!p.hasPermission("kit.use")) return;
        if (kit == null) msg(p, "Ce kit n'existe plus.", NamedTextColor.RED);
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
        menu.inv = Bukkit.createInventory(menu, 27, Component.text(pattern == null ? "Trim : motif" : "Trim : matiere"));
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
        menu.inv.setItem(26, button(Material.BARRIER, "Retirer mon trim"));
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
            msg(p, "Trim retire pour tes prochains kits.", NamedTextColor.GREEN);
            Bukkit.getScheduler().runTask(this, () -> p.closeInventory());
        } else if (choice instanceof TrimPattern pattern) {
            Bukkit.getScheduler().runTask(this, () -> openTrim(p, pattern));
        } else if (choice instanceof TrimMaterial material) {
            players.set(path + ".pattern", patterns().getKey(menu.pattern).getKey());
            players.set(path + ".material", materials().getKey(material).getKey());
            savePlayers();
            msg(p, "Trim sauvegarde pour tous tes kits.", NamedTextColor.GREEN);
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

    private void give(Player p, String name, Kit kit) {
        String path = p.getUniqueId() + ".used." + name;
        long left = players.getLong(path) + kit.cooldown() * 1000 - System.currentTimeMillis();
        if (left > 0 && !p.hasPermission("kit.admin")) {
            msg(p, "Attends encore " + (left + 999) / 1000 + " s.", NamedTextColor.RED);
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
        msg(p, "Kit " + name + " recu !", NamedTextColor.GREEN);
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
        ed.inv = Bukkit.createInventory(ed, 45, Component.text("Modifier : " + name));
        for (int gui = 37; gui < 44; gui++) ed.inv.setItem(gui, button(Material.GRAY_STAINED_GLASS_PANE, " "));
        ed.inv.setItem(SAVE_BUTTON, button(Material.LIME_CONCRETE, "Sauvegarder"));
        render(ed);
        p.openInventory(ed.inv);
        msg(p, "Clique sur deux cases pour les echanger. Case en bas a gauche = main gauche.", NamedTextColor.YELLOW);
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
                msg(p, "Le kit a ete modifie par un admin, rouvre le menu.", NamedTextColor.RED);
            } else {
                players.set(p.getUniqueId() + ".layouts." + ed.name, Arrays.stream(ed.layout).boxed().toList());
                savePlayers();
                msg(p, "Ta version du kit est sauvegardee.", NamedTextColor.GREEN);
            }
            Bukkit.getScheduler().runTask(this, () -> p.closeInventory());
            return;
        }
        int slot = toPlayerSlot(e.getSlot());
        if (slot < 0) return;
        if (ed.selected < 0) {
            ed.selected = slot;
            p.sendActionBar(Component.text("Case choisie, clique sur la destination."));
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
                || e.getView().getTopInventory().getHolder() instanceof TrimMenu) e.setCancelled(true);
    }

    private void saveKits() {
        YamlConfiguration yml = new YamlConfiguration();
        kits.forEach((name, kit) -> {
            yml.set(name + ".cooldown", kit.cooldown());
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
            getLogger().severe("Impossible de sauvegarder " + file + " : " + ex.getMessage());
        }
    }

    private void msg(CommandSender to, String text, NamedTextColor color) {
        to.sendMessage(Component.text(text, color));
    }
}
