package fr.lyonmc.hub.player;

import fr.lyonmc.hub.world.HubWorlds;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.entity.PlayerDeathEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerChangedWorldEvent;
import org.bukkit.event.player.PlayerDropItemEvent;
import org.bukkit.event.player.PlayerGameModeChangeEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerRespawnEvent;
import org.bukkit.event.player.PlayerSwapHandItemsEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.potion.PotionEffect;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;

/**
 * Les joueurs au hub : leur inventaire de survie est mis de côté (jamais supprimé) dans
 * plugins/HUB/inventaires/, ils reçoivent les objets du hub et passent en mode aventure.
 * En quittant le hub, tout leur est rendu (objets, armure, expérience, vie, faim, effets, mode de jeu).
 */
public final class HubPlayers implements Listener {

    private static final MiniMessage MM = MiniMessage.miniMessage();

    private final JavaPlugin plugin;
    private final HubWorlds worlds;
    private final HubMenus menus;
    private final SurvivalPositions positions;
    private final Parkour parkour;
    private final NamespacedKey itemKey;
    /** Objets d'un jeu du hub (boules de neige de la bataille) : jamais rapportés en survie, mais utilisables. */
    private final NamespacedKey gameKey;
    private fr.lyonmc.hub.noel.ChristmasVillage noel;
    private final File folder;
    private final Map<UUID, Location> returnPoints = new HashMap<>();
    private final Set<UUID> builders = new HashSet<>();
    private final Set<UUID> switching = new HashSet<>();

    public HubPlayers(JavaPlugin plugin, HubWorlds worlds) {
        this.plugin = plugin;
        this.worlds = worlds;
        this.itemKey = new NamespacedKey(plugin, "objet");
        this.gameKey = new NamespacedKey(plugin, "jeu");
        this.folder = new File(plugin.getDataFolder(), "inventaires");
        if (!folder.isDirectory()) folder.mkdirs();
        this.positions = new SurvivalPositions(plugin, worlds);
        this.menus = new HubMenus(plugin, this);
        this.parkour = new Parkour(plugin, worlds, this);
    }

    public Parkour parkour() {
        return parkour;
    }

    public HubMenus menus() {
        return menus;
    }

    public fr.lyonmc.hub.noel.ChristmasVillage noel() {
        return noel;
    }

    public void noel(fr.lyonmc.hub.noel.ChristmasVillage village) {
        this.noel = village;
    }

    public SurvivalPositions positions() {
        return positions;
    }

    public boolean inHub(Player p) {
        return worlds.isHub(p.getWorld());
    }

    private File file(UUID uuid) {
        return new File(folder, uuid + ".yml");
    }

    public boolean building(Player p) {
        return builders.contains(p.getUniqueId());
    }

    // ───────────────────────────── Entrée et sortie du hub ─────────────────────────────

    /** Met l'inventaire de survie de côté (s'il ne l'est pas déjà) puis donne les objets du hub. */
    public void enter(Player p, Location returnPoint) {
        File f = file(p.getUniqueId());
        if (!f.exists()) {
            if (!save(p, returnPoint, f)) {
                p.sendMessage(Component.text("Ton inventaire n'a pas pu être mis de côté : il reste avec toi.", net.kyori.adventure.text.format.NamedTextColor.RED));
                return;
            }
        } else {
            // Déjà de côté (déconnexion au hub) : ce qui avait été reçu au hub rejoint l'inventaire de survie
            YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
            if (returnPoint != null) writeLocation(y, returnPoint);
            stashReceived(p, y);
            try {
                y.save(f);
            } catch (IOException e) {
                plugin.getLogger().log(Level.SEVERE, "Impossible d'enregistrer " + f.getName(), e);
                p.sendMessage(Component.text("Ton inventaire n'a pas pu être mis de côté : il reste avec toi.", net.kyori.adventure.text.format.NamedTextColor.RED));
                return;
            }
        }
        applyHubState(p);
    }

    /**
     * Range dans le fichier de survie les objets et l'XP reçus pendant un passage au hub (récompenses, achats...),
     * pour qu'ils soient rendus en repartant. Rien en créatif ou spectateur (mode construction).
     */
    private void stashReceived(Player p, YamlConfiguration y) {
        GameMode gm = p.getGameMode();
        if (gm == GameMode.CREATIVE || gm == GameMode.SPECTATOR || building(p)) return;
        List<String> rec = new ArrayList<>(y.getStringList("recus"));
        for (ItemStack it : p.getInventory().getContents()) {
            if (it != null && !it.getType().isAir() && !isHubItem(it)) rec.add(Base64.getEncoder().encodeToString(it.serializeAsBytes()));
        }
        y.set("recus", rec);
        int xp = p.calculateTotalExperiencePoints();
        if (xp > 0) y.set("xp-recue", y.getInt("xp-recue") + xp);
    }

    /** Range tout de suite un objet reçu au hub qui n'a plus de place (rendu en repartant en survie). */
    private void stashItem(Player p, ItemStack it) {
        File f = file(p.getUniqueId());
        if (!f.exists()) {
            p.getWorld().dropItemNaturally(p.getLocation(), it);
            return;
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        List<String> rec = new ArrayList<>(y.getStringList("recus"));
        rec.add(Base64.getEncoder().encodeToString(it.serializeAsBytes()));
        y.set("recus", rec);
        try {
            y.save(f);
        } catch (IOException e) {
            p.getWorld().dropItemNaturally(p.getLocation(), it);
        }
    }

    /**
     * Chaque seconde : un vrai objet arrivé dans l'inventaire du hub (récompense, achat, cadeau du calendrier...)
     * est rangé tout de suite avec l'inventaire de survie. Il est rendu en repartant en survie, jamais en double.
     */
    public void sweepAll() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (!inHub(p) || building(p) || p.getGameMode() == GameMode.CREATIVE) continue;
            File f = file(p.getUniqueId());
            if (!f.exists()) continue;
            PlayerInventory inv = p.getInventory();
            ItemStack[] contents = inv.getContents();
            List<String> moved = new ArrayList<>();
            List<Integer> slots = new ArrayList<>();
            for (int i = 0; i < contents.length; i++) {
                ItemStack it = contents[i];
                if (it == null || it.getType().isAir() || isHubItem(it)) continue;
                moved.add(Base64.getEncoder().encodeToString(it.serializeAsBytes()));
                slots.add(i);
            }
            if (moved.isEmpty()) continue;
            YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
            List<String> rec = new ArrayList<>(y.getStringList("recus"));
            rec.addAll(moved);
            y.set("recus", rec);
            try {
                y.save(f);
            } catch (IOException e) {
                plugin.getLogger().log(Level.WARNING, "Impossible de ranger les objets reçus au hub de " + p.getName(), e);
                continue; // on ne retire rien tant que ce n'est pas enregistré
            }
            for (int i : slots) inv.setItem(i, null);
            p.sendMessage(MM.deserialize("<#e8c872>✦</#e8c872> <gray>" + (moved.size() == 1 ? "Un objet reçu au hub est rangé" : moved.size() + " objets reçus au hub sont rangés")
                    + " avec ton inventaire de survie : tu les retrouves en repartant en survie <dark_gray>(/survie)</dark_gray>."));
        }
    }

    /** Pose un objet du hub dans une case, en déplaçant ce qui s'y trouvait (un objet reçu n'est jamais écrasé). */
    public void placeHubItem(Player p, int slot, ItemStack it) {
        PlayerInventory inv = p.getInventory();
        ItemStack old = inv.getItem(slot);
        inv.setItem(slot, it);
        if (old == null || old.getType().isAir() || isHubItem(old)) return;
        for (ItemStack left : inv.addItem(old).values()) stashItem(p, left);
    }

    /** Rend l'inventaire de survie (si le joueur en avait un de côté). */
    public void leave(Player p) {
        boolean wasBuilding = builders.remove(p.getUniqueId());
        File f = file(p.getUniqueId());
        if (!f.exists()) {
            removeHubItems(p);
            if (p.getGameMode() == GameMode.ADVENTURE) setMode(p, GameMode.SURVIVAL);
            return;
        }
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        PlayerInventory inv = p.getInventory();
        List<String> items = y.getStringList("objets");
        ItemStack[] contents = new ItemStack[inv.getContents().length];
        for (int i = 0; i < contents.length && i < items.size(); i++) {
            String s = items.get(i);
            if (s == null || s.isEmpty()) continue;
            try {
                contents[i] = ItemStack.deserializeBytes(Base64.getDecoder().decode(s));
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.SEVERE, "Objet illisible dans " + f.getName() + " (case " + i + ") : le fichier est gardé.", e);
                p.sendMessage(Component.text("Un objet n'a pas pu être rendu : préviens un admin (fichier gardé).", net.kyori.adventure.text.format.NamedTextColor.RED));
                return;
            }
        }
        // Ce qui a été reçu pendant le passage au hub (récompense de palier, de vote, achat à l'HDV...) est gardé.
        // En mode construction (créatif), l'inventaire du hub n'est pas rapporté en survie.
        List<ItemStack> received = new ArrayList<>();
        int receivedXp = 0;
        if (!wasBuilding) {
            for (ItemStack it : inv.getContents()) if (it != null && !it.getType().isAir() && !isHubItem(it)) received.add(it.clone());
            receivedXp = p.calculateTotalExperiencePoints();
        }
        inv.clear();
        inv.setContents(contents);
        p.setLevel(y.getInt("niveau"));
        p.setExp((float) y.getDouble("experience"));
        for (String r : y.getStringList("recus")) {
            try {
                received.add(ItemStack.deserializeBytes(Base64.getDecoder().decode(r)));
            } catch (RuntimeException e) {
                plugin.getLogger().log(Level.WARNING, "Objet reçu illisible dans " + f.getName(), e);
            }
        }
        receivedXp += y.getInt("xp-recue");
        if (receivedXp > 0) p.giveExp(receivedXp);
        if (!received.isEmpty()) giveBack(p, received);
        var max = p.getAttribute(Attribute.MAX_HEALTH);
        double health = y.getDouble("vie", 20);
        p.setHealth(Math.max(1, Math.min(max == null ? 20 : max.getValue(), health)));
        p.setFoodLevel(y.getInt("faim", 20));
        p.setSaturation((float) y.getDouble("saturation", 5));
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        List<?> effects = y.getList("effets");
        if (effects != null) for (Object o : effects) if (o instanceof PotionEffect e) p.addPotionEffect(e);
        GameMode mode;
        try {
            mode = GameMode.valueOf(y.getString("mode", "SURVIVAL"));
        } catch (IllegalArgumentException e) {
            mode = GameMode.SURVIVAL;
        }
        setMode(p, mode);
        // Le fichier n'est supprimé qu'une fois tout rendu
        if (!f.delete()) plugin.getLogger().warning("Impossible de supprimer " + f.getName());
    }

    /** Rend les objets reçus au hub : inventaire, puis coffre de l'Ender, puis au sol en dernier recours. */
    private void giveBack(Player p, List<ItemStack> items) {
        List<ItemStack> left = new ArrayList<>(p.getInventory().addItem(items.toArray(new ItemStack[0])).values());
        int ender = 0;
        if (!left.isEmpty()) {
            int before = left.size();
            left = new ArrayList<>(p.getEnderChest().addItem(left.toArray(new ItemStack[0])).values());
            ender = before - left.size();
        }
        for (ItemStack it : left) p.getWorld().dropItemNaturally(p.getLocation(), it);
        p.sendMessage(MM.deserialize("<#e8c872>✦</#e8c872> <gray>Les objets reçus au hub sont dans ton inventaire"
                + (ender > 0 ? " <dark_gray>(inventaire plein : " + ender + " dans ton coffre de l'Ender)</dark_gray>" : "")
                + (left.isEmpty() ? "" : " <dark_gray>(" + left.size() + " à tes pieds)</dark_gray>") + "<gray>."));
    }

    private boolean save(Player p, Location returnPoint, File f) {
        YamlConfiguration y = new YamlConfiguration();
        y.set("pseudo", p.getName());
        List<String> items = new ArrayList<>();
        for (ItemStack it : p.getInventory().getContents()) {
            items.add(it == null || it.getType().isAir() || isHubItem(it) ? "" : Base64.getEncoder().encodeToString(it.serializeAsBytes()));
        }
        y.set("objets", items);
        y.set("niveau", p.getLevel());
        y.set("experience", (double) p.getExp());
        y.set("vie", p.getHealth());
        y.set("faim", p.getFoodLevel());
        y.set("saturation", (double) p.getSaturation());
        y.set("effets", new ArrayList<>(p.getActivePotionEffects()));
        y.set("mode", (p.getGameMode() == GameMode.ADVENTURE ? GameMode.SURVIVAL : p.getGameMode()).name());
        writeLocation(y, returnPoint);
        try {
            y.save(f);
            return true;
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Impossible d'enregistrer l'inventaire de " + p.getName(), e);
            return false;
        }
    }

    private static void writeLocation(YamlConfiguration y, Location l) {
        if (l == null || l.getWorld() == null) return;
        y.set("retour.monde", l.getWorld().getName());
        y.set("retour.x", l.getX());
        y.set("retour.y", l.getY());
        y.set("retour.z", l.getZ());
        y.set("retour.yaw", (double) l.getYaw());
        y.set("retour.pitch", (double) l.getPitch());
    }

    private void updateReturnPoint(File f, Location l) {
        YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
        writeLocation(y, l);
        try {
            y.save(f);
        } catch (IOException ignored) {
        }
    }

    /** Endroit où le joueur était en survie (là où « Jouer » le ramène), ou null. */
    public Location returnPoint(Player p) {
        File f = file(p.getUniqueId());
        if (f.exists()) {
            YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
            World w = Bukkit.getWorld(y.getString("retour.monde", ""));
            if (w != null && !worlds.isHub(w)) {
                return new Location(w, y.getDouble("retour.x"), y.getDouble("retour.y"), y.getDouble("retour.z"),
                        (float) y.getDouble("retour.yaw"), (float) y.getDouble("retour.pitch"));
            }
        }
        Location mem = returnPoints.get(p.getUniqueId());
        return mem != null && mem.getWorld() != null && !worlds.isHub(mem.getWorld()) ? mem : null;
    }

    private void applyHubState(Player p) {
        PlayerInventory inv = p.getInventory();
        inv.clear();
        p.setLevel(0);
        p.setExp(0);
        for (PotionEffect e : p.getActivePotionEffects()) p.removePotionEffect(e.getType());
        var max = p.getAttribute(Attribute.MAX_HEALTH);
        p.setHealth(max == null ? 20 : max.getValue());
        p.setFoodLevel(20);
        p.setSaturation(20);
        p.setFireTicks(0);
        p.setFallDistance(0);
        if (building(p)) {
            setMode(p, GameMode.CREATIVE);
            return;
        }
        setMode(p, GameMode.ADVENTURE);
        giveHubItems(p);
    }

    public void setMode(Player p, GameMode mode) {
        switching.add(p.getUniqueId());
        try {
            p.setGameMode(mode);
        } finally {
            switching.remove(p.getUniqueId());
        }
    }

    // ───────────────────────────── Objets du hub ─────────────────────────────

    public boolean isHubItem(ItemStack it) {
        if (it == null || !it.hasItemMeta()) return false;
        var pdc = it.getItemMeta().getPersistentDataContainer();
        return pdc.has(itemKey, PersistentDataType.STRING) || pdc.has(gameKey, PersistentDataType.BYTE);
    }

    /** Marque un objet de jeu du hub (il reste utilisable, mais disparaît en quittant le hub ou la partie). */
    public ItemStack gameItem(ItemStack it) {
        ItemMeta meta = it.getItemMeta();
        meta.getPersistentDataContainer().set(gameKey, PersistentDataType.BYTE, (byte) 1);
        it.setItemMeta(meta);
        return it;
    }

    public boolean isGameItem(ItemStack it) {
        return it != null && it.hasItemMeta() && it.getItemMeta().getPersistentDataContainer().has(gameKey, PersistentDataType.BYTE);
    }

    private String action(ItemStack it) {
        return it == null || !it.hasItemMeta() ? null : it.getItemMeta().getPersistentDataContainer().get(itemKey, PersistentDataType.STRING);
    }

    public void removeHubItems(Player p) {
        PlayerInventory inv = p.getInventory();
        for (int i = 0; i < inv.getSize(); i++) if (isHubItem(inv.getItem(i))) inv.setItem(i, null);
    }

    /** Objet du hub (non déplaçable, action au clic droit). */
    public ItemStack hubItem(Material m, String name, List<String> description, String action) {
        ItemStack it = new ItemStack(m);
        ItemMeta meta = it.getItemMeta();
        meta.displayName(MM.deserialize(name).decoration(TextDecoration.ITALIC, false));
        List<Component> lore = new ArrayList<>();
        for (String l : description) lore.add(MM.deserialize(l).decoration(TextDecoration.ITALIC, false));
        meta.lore(lore);
        meta.getPersistentDataContainer().set(itemKey, PersistentDataType.STRING, action);
        meta.addItemFlags(org.bukkit.inventory.ItemFlag.values());
        it.setItemMeta(meta);
        return it;
    }

    public void giveHubItems(Player p) {
        var cfg = plugin.getConfig();
        var sec = cfg.isSet("objets") ? cfg.getConfigurationSection("objets")
                : cfg.getDefaults() == null ? null : cfg.getDefaults().getConfigurationSection("objets");
        if (sec == null) return;
        for (String key : sec.getKeys(false)) {
            var c = sec.getConfigurationSection(key);
            if (c == null) continue;
            Material m = Material.matchMaterial(c.getString("objet", "STONE"));
            if (m == null || m.isAir()) continue;
            ItemStack it = hubItem(m, c.getString("nom", key), c.getStringList("description"), c.getString("action", "menu"));
            if (m == Material.PLAYER_HEAD && it.getItemMeta() instanceof SkullMeta skull) {
                skull.setPlayerProfile(p.getPlayerProfile());
                it.setItemMeta(skull);
            }
            int slot = c.getInt("case", 0);
            if (slot >= 0 && slot < 36) placeHubItem(p, slot, it);
        }
        // Arène de Noël : rejoindre la bataille de boules de neige d'un clic
        if (noel != null && noel.open() && plugin.getConfig().getBoolean("noel.objet-hub.actif", true)) {
            int slot = plugin.getConfig().getInt("noel.objet-hub.case", 1);
            if (slot >= 0 && slot < 36) placeHubItem(p, slot, hubItem(Material.SNOWBALL, "<#9fd3ff><bold>Arène de Noël</bold> <gray>(clic droit)",
                    List.of("<gray>Bataille de boules de neige :", "<gray>entre dans la file (re-clic : la quitter),",
                            "<gray>téléportation dès qu'il y a assez de joueurs", "",
                            "<#ffd86b>Des pièces à chaque partie, un défi", "<#ffd86b>du jour et des titres à débloquer"), "bataille:jouer"));
        }
        p.getInventory().setHeldItemSlot(Math.max(0, Math.min(8, plugin.getConfig().getInt("case-en-main", 4))));
    }

    /** Mode construction (admins) : créatif au hub, sans les objets du hub. */
    public void toggleBuild(Player p) {
        if (!inHub(p)) {
            p.sendMessage(MM.deserialize("<gray>Va d'abord au hub."));
            return;
        }
        if (builders.remove(p.getUniqueId())) {
            applyHubState(p);
            p.sendMessage(MM.deserialize("<gray>Mode construction <red>désactivé</red>."));
        } else {
            File f = file(p.getUniqueId());
            if (f.exists()) {
                YamlConfiguration y = YamlConfiguration.loadConfiguration(f);
                stashReceived(p, y);
                try {
                    y.save(f);
                } catch (IOException e) {
                    plugin.getLogger().log(Level.WARNING, "Impossible d'enregistrer " + f.getName(), e);
                }
            }
            builders.add(p.getUniqueId());
            applyHubState(p);
            p.sendMessage(MM.deserialize("<gray>Mode construction <green>activé</green> : créatif, inventaire libre. Ton inventaire de survie reste de côté."));
        }
    }

    // ───────────────────────────── Évènements ─────────────────────────────

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        // On retient où le joueur était en survie avant d'arriver au hub
        if (!worlds.isHub(e.getFrom().getWorld()) && worlds.isHub(e.getTo().getWorld())) {
            returnPoints.put(e.getPlayer().getUniqueId(), e.getFrom().clone());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onRespawn(PlayerRespawnEvent e) {
        Player p = e.getPlayer();
        if (!worlds.isHub(p.getWorld()) && worlds.isHub(e.getRespawnLocation().getWorld())) {
            returnPoints.put(p.getUniqueId(), p.getLocation().clone());
        }
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onWorld(PlayerChangedWorldEvent e) {
        Player p = e.getPlayer();
        boolean fromHub = worlds.isHub(e.getFrom()), toHub = worlds.isHub(p.getWorld());
        if (toHub && !fromHub) enter(p, returnPoints.remove(p.getUniqueId()));
        else if (fromHub && !toHub) leave(p);
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onJoin(PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (inHub(p)) {
            enter(p, null);
        } else if (file(p.getUniqueId()).exists()) {
            // Déconnecté au hub puis arrivé ailleurs : on rend l'inventaire tout de suite
            leave(p);
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST, ignoreCancelled = true)
    public void onGameMode(PlayerGameModeChangeEvent e) {
        Player p = e.getPlayer();
        if (switching.contains(p.getUniqueId()) || !inHub(p) || building(p)) return;
        // Au hub on reste en aventure (sauf mode construction)
        if (e.getNewGameMode() != GameMode.ADVENTURE && e.getNewGameMode() != GameMode.SPECTATOR) {
            e.setCancelled(true);
            p.sendMessage(MM.deserialize("<gray>Au hub, tout le monde est en aventure. <white>/lyonhub construire</white> pour construire."));
        }
    }

    @EventHandler(priority = EventPriority.HIGHEST)
    public void onDeath(PlayerDeathEvent e) {
        if (!inHub(e.getEntity())) return;
        e.getDrops().clear();
        e.setKeepInventory(true);
        e.setKeepLevel(true);
        e.setDroppedExp(0);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onUse(PlayerInteractEvent e) {
        Player p = e.getPlayer();
        if (!inHub(p) || building(p)) return;
        String action = action(e.getItem());
        if (action == null) return;
        e.setCancelled(true);
        if (e.getAction() == Action.PHYSICAL) return;
        if (e.getHand() != org.bukkit.inventory.EquipmentSlot.HAND) return;
        menus.run(p, action);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onClick(InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p) || !inHub(p) || building(p)) return;
        if (e.getInventory().getHolder() instanceof HubMenus.Holder) return; // géré par les menus
        if (e.getClickedInventory() == p.getInventory() || e.isShiftClick() || isHubItem(e.getCurrentItem()) || isHubItem(e.getCursor())) {
            e.setCancelled(true);
            String action = action(e.getCurrentItem());
            if (action != null) Bukkit.getScheduler().runTask(plugin, () -> menus.run(p, action));
        }
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrag(InventoryDragEvent e) {
        if (e.getWhoClicked() instanceof Player p && inHub(p) && !building(p)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onDrop(PlayerDropItemEvent e) {
        if (inHub(e.getPlayer()) && !building(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onSwap(PlayerSwapHandItemsEvent e) {
        if (inHub(e.getPlayer()) && !building(e.getPlayer())) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onPickup(EntityPickupItemEvent e) {
        if (e.getEntity() instanceof Player p && inHub(p) && !building(p)) e.setCancelled(true);
    }

    /** À l'arrêt du serveur : tout le monde récupère son inventaire (rien ne reste coincé si le plugin est retiré). */
    public void restoreAll() {
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (file(p.getUniqueId()).exists()) leave(p);
        }
    }
}
