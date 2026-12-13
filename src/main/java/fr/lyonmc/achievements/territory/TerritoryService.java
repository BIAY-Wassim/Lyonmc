package fr.lyonmc.achievements.territory;

import fr.lyonmc.achievements.LyonAchievements;
import fr.lyonmc.achievements.team.Team;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FluidCollisionMode;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.Particle;
import org.bukkit.Sound;
import org.bukkit.World;
import org.bukkit.block.Block;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.player.PlayerCommandPreprocessEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerItemHeldEvent;
import org.bukkit.event.player.PlayerMoveEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.player.PlayerTeleportEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.ItemStack;
import org.bukkit.scheduler.BukkitTask;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.logging.Level;

/**
 * Territoires d'équipe. La pelle de territoire (une pelle en or spéciale, donnée par /territoire : une pelle en or
 * normale reste un outil normal) montre le terrain choisi en particules (clic droit sur deux coins), sa taille
 * et son prix, puis une fenêtre de confirmation. Il faut une équipe ; le prix dépend de la surface. Toute l'équipe
 * peut construire sur le territoire, et les règles pour les autres joueurs se changent dans /territoire.
 * La protection elle-même est faite par GriefPrevention.
 */
public final class TerritoryService implements Listener {

    static final Color SELECTION = Color.fromRGB(0xFFC83D), MINE = Color.fromRGB(0x5CE65C), OTHER = Color.fromRGB(0xFF5A5A),
            PLAYER = Color.fromRGB(0xFF9F3D), ADMIN = Color.fromRGB(0x6FB7FF);
    private static final Set<String> BLOCKED_GP = Set.of("extendclaim", "buyclaimblocks", "sellclaimblocks");

    /** Coins choisis avec la pelle (resize = id du territoire à agrandir). */
    static final class Selection {
        final World world;
        final int ax, ay, az;
        final Long resize;
        int bx, by, bz;
        long confirmingUntil;

        Selection(World world, int ax, int ay, int az, Long resize) {
            this.world = world;
            this.ax = ax;
            this.ay = ay;
            this.az = az;
            this.resize = resize;
        }
    }

    /** Un rectangle (coins compris). */
    record Rect(World world, int minX, int minZ, int maxX, int maxZ) {
        int width() {
            return maxX - minX + 1;
        }

        int length() {
            return maxZ - minZ + 1;
        }

        long area() {
            return (long) width() * length();
        }

        int centerX() {
            return (minX + maxX) / 2;
        }

        int centerZ() {
            return (minZ + maxZ) / 2;
        }
    }

    private record View(long claimId, long until) {
    }

    private final LyonAchievements plugin;
    final GpBridge gp;
    private final File configFile, dataFile;
    private YamlConfiguration cfg;
    private final Map<Long, Territory> territories = new LinkedHashMap<>();
    private final Map<UUID, Selection> selections = new HashMap<>();
    private final Map<UUID, View> views = new HashMap<>();
    private final Map<UUID, Long> inside = new HashMap<>();
    private final Map<UUID, Long> lastClick = new HashMap<>();
    private final Map<UUID, Long> shovelGiven = new HashMap<>();
    private final Set<UUID> hinted = new HashSet<>();
    final TerritoryMenus menus;
    private final DynmapLayer map;
    private final org.bukkit.NamespacedKey shovelKey;
    private boolean syncQueued, dirty, mapDirty = true;
    private BukkitTask task;
    private int ticks;

    public TerritoryService(LyonAchievements plugin) {
        this.plugin = plugin;
        this.gp = new GpBridge(plugin.getLogger());
        this.configFile = new File(plugin.getDataFolder(), "territoires.yml");
        this.dataFile = new File(plugin.getDataFolder(), "territoires-donnees.yml");
        this.menus = new TerritoryMenus(plugin, this);
        this.map = new DynmapLayer(plugin.getLogger());
        this.shovelKey = new org.bukkit.NamespacedKey(plugin, "pelle-territoire");
    }

    /** La pelle de territoire : une pelle en or marquée. Une pelle en or normale ne fait rien de spécial. */
    public ItemStack shovelItem() {
        ItemStack shovel = fr.lyonmc.achievements.core.Items.item(Material.GOLDEN_SHOVEL, plugin.text().parse("<#ffc83d>Pelle de territoire"),
                List.of(fr.lyonmc.achievements.core.Items.line("Clic droit sur 2 coins opposés"),
                        fr.lyonmc.achievements.core.Items.line("pour protéger un terrain d'équipe"),
                        fr.lyonmc.achievements.core.Items.dark("/territoire")), true);
        var meta = shovel.getItemMeta();
        meta.getPersistentDataContainer().set(shovelKey, org.bukkit.persistence.PersistentDataType.BYTE, (byte) 1);
        shovel.setItemMeta(meta);
        return shovel;
    }

    public boolean isShovel(ItemStack it) {
        return it != null && it.getType() == Material.GOLDEN_SHOVEL && it.hasItemMeta()
                && it.getItemMeta().getPersistentDataContainer().has(shovelKey, org.bukkit.persistence.PersistentDataType.BYTE);
    }

    private boolean hasShovel(Player p) {
        for (ItemStack it : p.getInventory().getContents()) if (isShovel(it)) return true;
        return false;
    }

    // ───────────────────────────── Démarrage ─────────────────────────────

    public void start() {
        loadConfig();
        load();
        if (gp.connect()) {
            gp.takeOver(tool(), cfg.getBoolean("pas-de-protection-coffre", true));
            plugin.getLogger().info("Territoires : " + territories.size() + " territoires d'équipe (GriefPrevention " + gp.version() + ").");
        } else {
            plugin.getLogger().info("Territoires désactivés : " + gp.problem() + ".");
        }
        if (task != null) task.cancel();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::tick, 20L, 2L);
        syncQueued = true;
    }

    public void stop() {
        if (task != null) task.cancel();
        task = null;
        if (dirty) save();
    }

    public void reload() {
        loadConfig();
        if (gp.ready()) gp.takeOver(tool(), cfg.getBoolean("pas-de-protection-coffre", true));
        mapDirty = true;
    }

    private void loadConfig() {
        if (!configFile.exists()) plugin.saveResource("territoires.yml", false);
        cfg = YamlConfiguration.loadConfiguration(configFile);
        var in = plugin.getResource("territoires.yml");
        if (in == null) return;
        YamlConfiguration def = YamlConfiguration.loadConfiguration(new InputStreamReader(in, StandardCharsets.UTF_8));
        cfg.setDefaults(def);
        // Nouveaux réglages (avec leurs explications) ajoutés au fichier
        boolean added = false;
        for (String k : def.getKeys(false)) {
            if (cfg.isSet(k)) continue;
            cfg.set(k, def.get(k));
            cfg.setComments(k, def.getComments(k));
            added = true;
        }
        if (added) {
            try {
                cfg.save(configFile);
            } catch (IOException e) {
                plugin.getLogger().log(Level.WARNING, "Impossible de compléter territoires.yml", e);
            }
        }
    }

    YamlConfiguration cfg() {
        return cfg;
    }

    /** Les territoires marchent : réglage actif et GriefPrevention présent. */
    public boolean enabled() {
        return cfg != null && cfg.getBoolean("actif", true) && gp.ready();
    }

    private Material tool() {
        Material m = Material.matchMaterial(cfg.getString("outil-admin", "STRUCTURE_VOID"));
        return m == null || m == Material.GOLDEN_SHOVEL || m.isAir() ? Material.STRUCTURE_VOID : m;
    }

    private void load() {
        territories.clear();
        YamlConfiguration y = YamlConfiguration.loadConfiguration(dataFile);
        ConfigurationSection root = y.getConfigurationSection("territoires");
        if (root == null) return;
        for (String k : root.getKeys(false)) {
            ConfigurationSection c = root.getConfigurationSection(k);
            if (c == null) continue;
            try {
                Territory t = new Territory(Long.parseLong(k), c.getString("equipe", ""), UUID.fromString(c.getString("createur", "")));
                t.paid = c.getLong("paye");
                t.created = c.getLong("cree", System.currentTimeMillis());
                for (String u : c.getStringList("acces")) t.granted.add(UUID.fromString(u));
                territories.put(t.id, t);
            } catch (Exception e) {
                plugin.getLogger().warning("Territoire " + k + " illisible : " + e.getMessage());
            }
        }
    }

    void save() {
        dirty = false;
        YamlConfiguration y = new YamlConfiguration();
        for (Territory t : territories.values()) {
            String b = "territoires." + t.id;
            y.set(b + ".equipe", t.team);
            y.set(b + ".createur", t.creator.toString());
            y.set(b + ".paye", t.paid);
            y.set(b + ".cree", t.created);
            List<String> acc = new ArrayList<>();
            for (UUID u : t.granted) acc.add(u.toString());
            y.set(b + ".acces", acc);
        }
        try {
            y.save(dataFile);
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Impossible d'enregistrer territoires-donnees.yml", e);
        }
    }

    // ───────────────────────────── Équipes ─────────────────────────────

    /** Appelé quand une équipe change (membre en plus ou en moins, chef, dissolution). */
    public void teamsChanged() {
        syncQueued = true;
        mapDirty = true;
    }

    Team team(UUID u) {
        return plugin.teams() == null ? null : plugin.teams().teamOf(u);
    }

    Team teamOf(Territory t) {
        return plugin.teams() == null ? null : plugin.teams().byName(t.team);
    }

    List<Territory> territoriesOf(Team team) {
        List<Territory> out = new ArrayList<>();
        if (team == null) return out;
        for (Territory t : territories.values()) if (t.team.equals(team.id)) out.add(t);
        return out;
    }

    Territory territory(long id) {
        return territories.get(id);
    }

    long teamArea(Team team) {
        long sum = 0;
        for (Territory t : territoriesOf(team)) {
            GpBridge.Info c = gp.byId(t.id);
            if (c != null) sum += c.area();
        }
        return sum;
    }

    boolean canManage(Player p, Territory t) {
        if (p.hasPermission("lyonmc.admin")) return true;
        Team team = teamOf(t);
        if (team == null || !team.members.contains(p.getUniqueId())) return false;
        if ("equipe".equalsIgnoreCase(cfg.getString("gestion", "chef"))) return true;
        return team.isOwner(p.getUniqueId()) || t.creator.equals(p.getUniqueId());
    }

    /** Toute l'équipe peut construire ; si celui qui a payé quitte l'équipe, le territoire passe au chef. */
    private void syncAll() {
        syncQueued = false;
        if (!gp.ready()) return;
        for (Territory t : new ArrayList<>(territories.values())) {
            GpBridge.Info c = gp.byId(t.id);
            if (c == null) {
                // Supprimé autrement (/abandonclaim, admin, expiration)
                territories.remove(t.id);
                dirty = true;
                continue;
            }
            sync(t, c);
        }
    }

    void sync(Territory t, GpBridge.Info c) {
        mapDirty = true;
        Team team = teamOf(t);
        boolean changed = false;
        Set<UUID> want = new HashSet<>();
        if (team != null) {
            if (!team.members.contains(c.owner()) && team.owner != null && gp.changeOwner(c, team.owner)) {
                GpBridge.Info moved = gp.byId(t.id);
                if (moved != null) c = moved;
                changed = true;
                plugin.getLogger().info("Territoire " + t.id + " : passé à " + plugin.teams().memberName(team.owner) + " (chef de " + team.name + ").");
            }
            want.addAll(team.members);
            want.remove(c.owner());
        }
        for (UUID u : want) {
            if (t.granted.add(u)) {
                gp.level(c, u.toString(), "Build");
                changed = true;
            }
        }
        for (Iterator<UUID> it = t.granted.iterator(); it.hasNext(); ) {
            UUID u = it.next();
            if (!want.contains(u)) {
                gp.level(c, u.toString(), null);
                it.remove();
                changed = true;
            }
        }
        if (changed) {
            gp.save(c);
            dirty = true;
        }
        if (team == null) {
            // Équipe dissoute : le terrain reste à son propriétaire, comme une protection normale
            territories.remove(t.id);
            dirty = true;
        }
    }

    // ───────────────────────────── Prix ─────────────────────────────

    /** Prix de « extra » blocs pour une équipe qui en a déjà « before ». */
    long price(long before, long extra) {
        long total = 0, pos = before, left = extra, last = 1;
        for (Map<?, ?> tier : cfg.getMapList("prix")) {
            long upto = num(tier.get("jusqua")), per = Math.max(0, num(tier.get("par-bloc")));
            last = per;
            if (left <= 0) break;
            if (upto > 0 && pos >= upto) continue;
            long n = upto > 0 ? Math.min(left, upto - pos) : left;
            total += n * per;
            pos += n;
            left -= n;
        }
        if (left > 0) total += left * last;
        return total;
    }

    /** « 600 × 1 + 200 × 2 » */
    String priceDetail(long before, long extra) {
        List<String> parts = new ArrayList<>();
        long pos = before, left = extra, last = 1;
        for (Map<?, ?> tier : cfg.getMapList("prix")) {
            long upto = num(tier.get("jusqua")), per = Math.max(0, num(tier.get("par-bloc")));
            last = per;
            if (left <= 0) break;
            if (upto > 0 && pos >= upto) continue;
            long n = upto > 0 ? Math.min(left, upto - pos) : left;
            parts.add(fmt(n) + " × " + per);
            pos += n;
            left -= n;
        }
        if (left > 0) parts.add(fmt(left) + " × " + last);
        return String.join(" + ", parts);
    }

    /** Prix du prochain bloc pour une équipe qui a déjà « before » blocs. */
    long nextBlockPrice(long before) {
        return price(before, 1);
    }

    private static long num(Object o) {
        if (o instanceof Number n) return n.longValue();
        try {
            return o == null ? 0 : Long.parseLong(o.toString().trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    static String fmt(long n) {
        return String.format(Locale.FRANCE, "%,d", n).replace('\u202f', ' ').replace('\u00a0', ' ');
    }

    String money(long n) {
        return plugin.economy().format(n);
    }

    // ───────────────────────────── Pelle de territoire ─────────────────────────────

    /** Raison pour laquelle on ne peut pas protéger dans ce monde (null = possible). */
    String worldProblem(World w) {
        if (plugin.spawnHub() != null && plugin.spawnHub().inHubWorld(w)) return "On ne protège pas de terrain au hub.";
        if (plugin.resources() != null && w.getName().equals(plugin.resources().name()))
            return "La mine est remise à neuf chaque mois : on n'y protège pas de terrain.";
        for (String n : cfg.getStringList("mondes-interdits")) if (n.equalsIgnoreCase(w.getName())) return "On ne peut pas protéger de terrain dans ce monde.";
        if (!gp.enabledIn(w)) return "On ne peut pas protéger de terrain dans ce monde.";
        return null;
    }

    @EventHandler(priority = EventPriority.LOW)
    public void onInteract(PlayerInteractEvent e) {
        if (e.getHand() != EquipmentSlot.HAND) return;
        ItemStack it = e.getItem();
        if (!isShovel(it) || !enabled()) return;
        Player p = e.getPlayer();
        if (plugin.spawnHub() != null && plugin.spawnHub().inHubWorld(p.getWorld())) return;
        Action a = e.getAction();
        if (a == Action.LEFT_CLICK_BLOCK || a == Action.LEFT_CLICK_AIR) {
            if (selections.remove(p.getUniqueId()) != null) {
                plugin.msg(p, "<gray>Sélection annulée. Clic droit sur un bloc pour recommencer.");
                p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 0.8f);
            }
            return;
        }
        if (a != Action.RIGHT_CLICK_BLOCK && a != Action.RIGHT_CLICK_AIR) return;
        e.setCancelled(true); // pas de chemin de terre
        long now = System.currentTimeMillis();
        Long last = lastClick.put(p.getUniqueId(), now);
        if (last != null && now - last < 300) return;
        Block b = a == Action.RIGHT_CLICK_BLOCK ? e.getClickedBlock() : p.getTargetBlockExact(120, FluidCollisionMode.NEVER);
        if (b == null) {
            plugin.msg(p, "<gray>Vise un bloc (jusqu'à 120 blocs de loin) et fais clic droit.");
            return;
        }
        click(p, b);
    }

    private void click(Player p, Block b) {
        Selection s = selections.get(p.getUniqueId());
        if (s == null) {
            GpBridge.Info c = gp.at(b.getLocation());
            if (c != null) {
                showClaim(p, c);
                return;
            }
            String why = worldProblem(b.getWorld());
            if (why != null) {
                plugin.msg(p, "<gray>" + why);
                return;
            }
            Team team = team(p.getUniqueId());
            if (team == null) {
                needTeam(p);
                return;
            }
            int max = cfg.getInt("territoires-max-equipe", 6);
            if (max > 0 && territoriesOf(team).size() >= max) {
                plugin.msg(p, "<gray>Ton équipe a déjà <white>" + max + "</white> territoires (le maximum). Agrandis-en un : "
                        + "<click:run_command:'/territoire'><accent><u>/territoire</u></accent></click>");
                return;
            }
            startSelection(p, new Selection(b.getWorld(), b.getX(), b.getY(), b.getZ(), null));
            return;
        }
        if (!b.getWorld().equals(s.world)) {
            selections.remove(p.getUniqueId());
            plugin.msg(p, "<gray>Les deux coins doivent être dans le même monde. Sélection annulée.");
            return;
        }
        s.bx = b.getX();
        s.by = b.getY();
        s.bz = b.getZ();
        if (s.resize == null) secondCorner(p, s);
        else resizeCorner(p, s);
    }

    private void startSelection(Player p, Selection s) {
        selections.put(p.getUniqueId(), s);
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_PLING, 0.7f, 1.4f);
        if (s.resize == null) {
            p.showTitle(Title.title(Component.empty(), plugin.text().parse("<#ffc83d>1er coin posé</#ffc83d> <gray>· clic droit sur le coin opposé"),
                    Title.Times.times(Duration.ZERO, Duration.ofMillis(1800), Duration.ofMillis(300))));
            plugin.msg(p, "<gray>1er coin posé en <white>" + s.ax + " " + s.az + "</white>. Vise le <white>coin opposé</white> (même de loin) : "
                    + "la zone et son prix s'affichent en direct. Clic droit pour valider, clic gauche pour annuler.");
        } else {
            p.showTitle(Title.title(Component.empty(), plugin.text().parse("<#ffc83d>Agrandir</#ffc83d> <gray>· clic droit jusqu'où aller"),
                    Title.Times.times(Duration.ZERO, Duration.ofMillis(1800), Duration.ofMillis(300))));
        }
    }

    void startResize(Player p, Territory t) {
        GpBridge.Info c = gp.byId(t.id);
        if (c == null) return;
        selections.put(p.getUniqueId(), new Selection(c.world(), c.minX(), c.minY(), c.minZ(), t.id));
        views.put(p.getUniqueId(), new View(t.id, System.currentTimeMillis() + 120_000L));
        p.closeInventory();
        if (!isShovel(p.getInventory().getItemInMainHand()) && !hasShovel(p)) giveShovel(p, true);
        startSelection(p, selections.get(p.getUniqueId()));
        plugin.msg(p, "<gray>Pelle de territoire en main, vise un bloc <white>en dehors</white> du territoire et fais clic droit : il s'agrandira jusque-là. "
                + "Le prix des blocs en plus s'affiche en direct. Clic gauche pour annuler.");
    }

    void needTeam(Player p) {
        plugin.msg(p, "<gray>Pour protéger un terrain, il faut <white>une équipe</white> : le terrain est à toute l'équipe. "
                + "<click:run_command:'/equipe'><hover:show_text:'<gray>Créer ou rejoindre une équipe'><accent><u>/equipe</u></accent></hover></click>");
        p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6f, 1f);
    }

    /** Le rectangle visé : entre le 1er coin et le bloc, ou le territoire agrandi jusqu'au bloc. */
    Rect rect(Selection s, int x, int z) {
        if (s.resize == null) return new Rect(s.world, Math.min(s.ax, x), Math.min(s.az, z), Math.max(s.ax, x), Math.max(s.az, z));
        GpBridge.Info c = gp.byId(s.resize);
        if (c == null) return null;
        return new Rect(s.world, Math.min(c.minX(), x), Math.min(c.minZ(), z), Math.max(c.maxX(), x), Math.max(c.maxZ(), z));
    }

    /** Ce qui empêche ce terrain (null = rien). extra = surface en plus pour l'équipe. */
    String problem(Team team, Rect r, long extra, Long resizing) {
        int min = Math.max(1, cfg.getInt("largeur-min", 5));
        if (r.width() < min || r.length() < min) return "Trop petit : au moins " + min + " × " + min + " blocs";
        long maxOne = cfg.getLong("surface-max", 10000);
        if (maxOne > 0 && r.area() > maxOne) return "Trop grand : " + fmt(maxOne) + " blocs maximum par territoire";
        long maxTeam = cfg.getLong("surface-max-equipe", 40000);
        if (maxTeam > 0 && teamArea(team) + extra > maxTeam) return "Ton équipe dépasserait " + fmt(maxTeam) + " blocs protégés";
        return null;
    }

    private void secondCorner(Player p, Selection s) {
        Team team = team(p.getUniqueId());
        if (team == null) {
            selections.remove(p.getUniqueId());
            needTeam(p);
            return;
        }
        Rect r = rect(s, s.bx, s.bz);
        String why = problem(team, r, r.area(), null);
        if (why != null) {
            plugin.msg(p, "<red>" + why + ".</red> <gray>Choisis un autre coin (clic droit) ou annule (clic gauche).");
            p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6f, 1f);
            return;
        }
        // Le terrain touche-t-il une autre protection ?
        int y = Math.max(s.world.getMinHeight(), Math.min(s.ay, s.by) - gp.extendIntoGround());
        GpBridge.Result check = gp.create(s.world, r.minX(), r.maxX(), y, r.minZ(), r.maxZ(), p.getUniqueId(), null, true);
        if (check != null && !check.ok()) {
            blocked(p, check.claim());
            return;
        }
        long before = teamArea(team), cost = price(before, r.area());
        s.confirmingUntil = System.currentTimeMillis() + 60_000L;
        menus.confirm(p, team, r, r.area(), cost, priceDetail(before, r.area()), false);
    }

    private void resizeCorner(Player p, Selection s) {
        Territory t = territories.get(s.resize);
        GpBridge.Info c = t == null ? null : gp.byId(t.id);
        Team team = team(p.getUniqueId());
        if (c == null || team == null || !t.team.equals(team.id)) {
            selections.remove(p.getUniqueId());
            plugin.msg(p, "<gray>Ce territoire n'est plus à ton équipe.");
            return;
        }
        Rect r = rect(s, s.bx, s.bz);
        long extra = r.area() - c.area();
        if (extra <= 0) {
            plugin.msg(p, "<gray>Ce bloc est déjà dans le territoire : vise un bloc <white>en dehors</white>.");
            return;
        }
        String why = problem(team, r, extra, t.id);
        if (why != null) {
            plugin.msg(p, "<red>" + why + ".</red> <gray>Choisis un autre bloc ou annule (clic gauche).");
            p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6f, 1f);
            return;
        }
        long before = teamArea(team), cost = price(before, extra);
        s.confirmingUntil = System.currentTimeMillis() + 60_000L;
        menus.confirm(p, team, r, extra, cost, priceDetail(before, extra), true);
    }

    private void blocked(Player p, GpBridge.Info other) {
        String who = other == null ? "une zone protégée" : label(other, p);
        if (other != null && !other.admin() && p.getUniqueId().equals(other.owner()) && !territories.containsKey(other.id())) {
            plugin.msg(p, "<red>Ce terrain touche ta propre ancienne protection.</red> <gray>Pour la remplacer par un territoire d'équipe, "
                    + "va dedans et tape <white>/abandonclaim</white>, puis recommence.");
        } else {
            plugin.msg(p, "<red>Ce terrain touche " + who + ".</red> <gray>Choisis un autre coin (clic droit) ou annule (clic gauche).");
        }
        p.playSound(p.getLocation(), Sound.ENTITY_VILLAGER_NO, 0.6f, 1f);
        if (other != null) views.put(p.getUniqueId(), new View(other.id(), System.currentTimeMillis() + 10_000L));
    }

    /** Clic sur « Recommencer » : on garde le 1er coin. */
    void retry(Player p) {
        Selection s = selections.get(p.getUniqueId());
        p.closeInventory();
        if (s == null) return;
        s.confirmingUntil = 0;
        plugin.msg(p, "<gray>Vise un autre " + (s.resize == null ? "coin opposé" : "bloc") + " et fais clic droit.");
    }

    void cancel(Player p) {
        p.closeInventory();
        if (selections.remove(p.getUniqueId()) != null) plugin.msg(p, "<gray>Sélection annulée.");
    }

    /** Clic sur « Payer et protéger ». */
    void confirm(Player p) {
        p.closeInventory();
        Selection s = selections.get(p.getUniqueId());
        Team team = team(p.getUniqueId());
        if (s == null || team == null || !enabled()) return;
        if (s.resize != null) {
            confirmResize(p, s, team);
            return;
        }
        Rect r = rect(s, s.bx, s.bz);
        String why = problem(team, r, r.area(), null);
        if (why != null) {
            plugin.msg(p, "<red>" + why + ".");
            return;
        }
        long cost = price(teamArea(team), r.area());
        if (!plugin.economy().withdraw(p.getUniqueId(), cost)) {
            plugin.msg(p, "<gray>Il te manque <white>" + money(cost - plugin.economy().balance(p.getUniqueId())) + "</white>. Prends un terrain plus petit.");
            return;
        }
        int y = Math.max(s.world.getMinHeight(), Math.min(s.ay, s.by) - gp.extendIntoGround());
        GpBridge.Result res = gp.create(s.world, r.minX(), r.maxX(), y, r.minZ(), r.maxZ(), p.getUniqueId(), p, false);
        if (res == null || !res.ok() || res.claim() == null) {
            plugin.economy().deposit(p.getUniqueId(), p.getName(), cost, false);
            blocked(p, res == null ? null : res.claim());
            return;
        }
        GpBridge.Info c = res.claim();
        Territory t = new Territory(c.id(), team.id, p.getUniqueId());
        t.paid = cost;
        territories.put(t.id, t);
        applyStartRules(c);
        sync(t, c);
        gp.save(c);
        save();
        selections.remove(p.getUniqueId());
        views.put(p.getUniqueId(), new View(c.id(), System.currentTimeMillis() + 20_000L));
        p.showTitle(Title.title(plugin.text().parse("<#5ce65c>Territoire protégé !"),
                plugin.text().parse("<gray>" + r.width() + " × " + r.length() + " blocs pour l'équipe <white>" + team.name),
                Title.Times.times(Duration.ofMillis(200), Duration.ofMillis(2500), Duration.ofMillis(600))));
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.6f, 1.3f);
        plugin.msg(p, "<gray>Territoire protégé : <white>" + fmt(r.area()) + " blocs</white> pour <white>" + money(cost)
                + "</white>. Toute ton équipe peut y construire, les autres joueurs ne peuvent rien y faire. "
                + "<click:run_command:'/territoire'><hover:show_text:'<gray>Règles, agrandir, supprimer'><accent><u>Gérer les règles</u></accent></hover></click>");
        plugin.teams().broadcastTeam(team, "<white>" + p.getName() + "</white> <gray>a protégé un territoire de <white>" + r.width() + " × " + r.length()
                + "</white> en <white>" + r.centerX() + " " + r.centerZ() + "</white> pour l'équipe. <dark_gray>(/territoire)");
        plugin.getLogger().info("Territoire " + c.id() + " créé par " + p.getName() + " (" + team.name + ") : " + r.width() + "x" + r.length()
                + " en " + r.world().getName() + " " + r.centerX() + " " + r.centerZ() + ", " + cost + " pièces.");
    }

    private void confirmResize(Player p, Selection s, Team team) {
        Territory t = territories.get(s.resize);
        GpBridge.Info c = t == null ? null : gp.byId(t.id);
        if (c == null || !t.team.equals(team.id)) return;
        Rect r = rect(s, s.bx, s.bz);
        long extra = r.area() - c.area();
        if (extra <= 0) return;
        String why = problem(team, r, extra, t.id);
        if (why != null) {
            plugin.msg(p, "<red>" + why + ".");
            return;
        }
        long cost = price(teamArea(team), extra);
        if (!plugin.economy().withdraw(p.getUniqueId(), cost)) {
            plugin.msg(p, "<gray>Il te manque <white>" + money(cost - plugin.economy().balance(p.getUniqueId())) + "</white>.");
            return;
        }
        GpBridge.Result res = gp.resize(c, r.minX(), r.maxX(), r.minZ(), r.maxZ(), p);
        if (res == null || !res.ok()) {
            plugin.economy().deposit(p.getUniqueId(), p.getName(), cost, false);
            blocked(p, res == null || res.claim() == null || res.claim().id() == c.id() ? null : res.claim());
            return;
        }
        t.paid += cost;
        mapDirty = true;
        save();
        selections.remove(p.getUniqueId());
        views.put(p.getUniqueId(), new View(t.id, System.currentTimeMillis() + 15_000L));
        p.playSound(p.getLocation(), Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.6f, 1.5f);
        plugin.msg(p, "<gray>Territoire agrandi : <white>" + r.width() + " × " + r.length() + "</white> (" + fmt(extra) + " blocs en plus pour "
                + money(cost) + ").");
        plugin.getLogger().info("Territoire " + t.id + " agrandi par " + p.getName() + " : " + r.width() + "x" + r.length() + ", " + cost + " pièces.");
    }

    private void applyStartRules(GpBridge.Info c) {
        ConfigurationSection r = cfg.getConfigurationSection("regles-depart");
        boolean doors = r != null && r.getBoolean("portes"), chests = r != null && r.getBoolean("coffres"),
                build = r != null && r.getBoolean("construire"), boom = r != null && r.getBoolean("explosions");
        String level = build ? "Build" : chests ? "Inventory" : doors ? "Access" : null;
        if (level != null) gp.level(c, "public", level);
        gp.explosions(c, boom);
    }

    // ───────────────────────────── Règles ─────────────────────────────

    /** portes, coffres, construire, explosions (pour les joueurs hors de l'équipe). */
    boolean[] rules(GpBridge.Info c) {
        String lvl = gp.publicLevel(c);
        boolean build = "Build".equals(lvl), chests = build || "Inventory".equals(lvl), doors = chests || "Access".equals(lvl);
        return new boolean[]{doors, chests, build, gp.explosions(c)};
    }

    /** Change une règle (0 portes, 1 coffres, 2 construire, 3 explosions). Construire comprend coffres et portes. */
    void toggle(Player p, Territory t, int rule) {
        GpBridge.Info c = gp.byId(t.id);
        if (c == null) return;
        if (!canManage(p, t)) {
            plugin.msg(p, "<gray>Seuls le chef d'équipe et " + plugin.teams().memberName(t.creator) + " peuvent changer les règles.");
            return;
        }
        boolean[] r = rules(c);
        mapDirty = true;
        if (rule == 3) {
            gp.explosions(c, !r[3]);
        } else {
            boolean on = !r[rule];
            if (rule == 0) {
                r[0] = on;
                if (!on) r[1] = r[2] = false;
            } else if (rule == 1) {
                r[1] = on;
                if (on) r[0] = true;
                else r[2] = false;
            } else {
                r[2] = on;
                if (on) r[0] = r[1] = true;
            }
            gp.level(c, "public", r[2] ? "Build" : r[1] ? "Inventory" : r[0] ? "Access" : null);
        }
        gp.save(c);
        p.playSound(p.getLocation(), Sound.UI_BUTTON_CLICK, 0.6f, 1.2f);
    }

    /** Supprime un territoire et rend une partie du prix à celui qui l'a payé. */
    void delete(Player p, Territory t) {
        GpBridge.Info c = gp.byId(t.id);
        if (!canManage(p, t)) {
            plugin.msg(p, "<gray>Seuls le chef d'équipe et " + plugin.teams().memberName(t.creator) + " peuvent supprimer ce territoire.");
            return;
        }
        long refund = refund(t);
        if (c != null) gp.delete(c);
        territories.remove(t.id);
        mapDirty = true;
        save();
        if (refund > 0) plugin.economy().deposit(t.creator, plugin.teams().memberName(t.creator), refund, false);
        p.playSound(p.getLocation(), Sound.BLOCK_ANVIL_LAND, 0.4f, 1.6f);
        plugin.msg(p, "<gray>Territoire supprimé." + (refund > 0 ? " <white>" + money(refund) + "</white> rendues à "
                + plugin.teams().memberName(t.creator) + "." : ""));
        Team team = teamOf(t);
        if (team != null) plugin.teams().broadcastTeam(team, "<white>" + p.getName() + "</white> <gray>a supprimé un territoire de l'équipe.");
        plugin.getLogger().info("Territoire " + t.id + " supprimé par " + p.getName() + " (remboursé : " + refund + ").");
    }

    long refund(Territory t) {
        return t.paid * Math.max(0, Math.min(100, cfg.getInt("remboursement-pourcent", 50))) / 100;
    }

    // ───────────────────────────── Dynmap ─────────────────────────────

    /** Toutes les 5 secondes : calque Dynmap à jour si quelque chose a changé (et toutes les 5 minutes de toute façon). */
    private void tickMap() {
        if (!cfg.getBoolean("dynmap", true)) return;
        if (!map.ready()) {
            if (ticks % 300 != 25 && ticks > 100) return; // nouvel essai toutes les 30 secondes
            if (!map.connect(cfg.getString("dynmap-calque", "Territoires"), cfg.getBoolean("dynmap-cache-par-defaut", false))) return;
            mapDirty = true;
        }
        if (!mapDirty && ticks % 3000 != 25) return;
        mapDirty = false;
        List<DynmapLayer.Area> list = new ArrayList<>();
        for (Territory t : territories.values()) {
            GpBridge.Info c = gp.byId(t.id);
            Team team = teamOf(t);
            if (c == null || team == null) continue;
            int color;
            try {
                color = Integer.parseInt(team.color.replace("#", ""), 16);
            } catch (NumberFormatException e) {
                color = 0xE8C872;
            }
            boolean[] r = rules(c);
            String visitors = r[2] ? "tout permis" : r[1] ? "portes et coffres" : r[0] ? "portes seulement" : "rien toucher";
            String name = esc("[" + team.tag + "] " + team.name);
            String html = "<div style=\"font:13px sans-serif;line-height:1.5\"><b style=\"color:" + esc(team.color) + "\">" + name + "</b><br>"
                    + "Territoire d'équipe · " + team.members.size() + " membre" + (team.members.size() > 1 ? "s" : "") + "<br>"
                    + "Taille : " + c.width() + " × " + c.length() + " (" + fmt(c.area()) + " blocs)<br>"
                    + "Visiteurs : " + visitors + (r[3] ? " · explosions permises" : "") + "</div>";
            list.add(new DynmapLayer.Area("t" + t.id, c.world().getName(), c.minX(), c.minZ(), c.maxX(), c.maxZ(),
                    "[" + team.tag + "] " + team.name, html, color));
        }
        int shown = map.update(list);
        if (ticks < 2000 || shown != lastShown) plugin.getLogger().info("Territoires : " + shown + " territoire(s) sur la Dynmap.");
        lastShown = shown;
    }

    private int lastShown = -1;

    private static String esc(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

    /** Une équipe a changé (couleur, membres...) : la carte aussi. */
    void mapChanged() {
        mapDirty = true;
    }

    // ───────────────────────────── Affichage ─────────────────────────────

    /** « le territoire de [TAG] Nom », « le terrain de Pseudo »... */
    String label(GpBridge.Info c, Player viewer) {
        if (c.admin()) return "une zone protégée du serveur";
        Territory t = territories.get(c.id());
        Team team = t == null ? null : teamOf(t);
        if (team != null) return "le territoire de <" + team.color + ">[" + team.tag + "] " + team.name + "</" + team.color + ">";
        return "le terrain de <white>" + c.ownerName() + "</white>";
    }

    Color colorFor(GpBridge.Info c, Player viewer) {
        if (c.admin()) return ADMIN;
        Territory t = territories.get(c.id());
        Team mine = team(viewer.getUniqueId());
        if (t != null && mine != null && t.team.equals(mine.id)) return MINE;
        if (c.owner() != null && c.owner().equals(viewer.getUniqueId())) return MINE;
        return t != null ? OTHER : PLAYER;
    }

    /** Clic droit avec la pelle sur un terrain déjà protégé. */
    private void showClaim(Player p, GpBridge.Info c) {
        views.put(p.getUniqueId(), new View(c.id(), System.currentTimeMillis() + 12_000L));
        Territory t = territories.get(c.id());
        Team mine = team(p.getUniqueId());
        String size = c.width() + " × " + c.length();
        if (t != null && mine != null && t.team.equals(mine.id)) {
            plugin.msg(p, "<gray>C'est un territoire de ton équipe (<white>" + size + "</white>). "
                    + "<click:run_command:'/territoire gerer " + c.id() + "'><hover:show_text:'<gray>Règles, agrandir, supprimer'><accent><u>Gérer</u></accent></hover></click>"
                    + " <dark_gray>·</dark_gray> <click:run_command:'/territoire agrandir " + c.id() + "'><hover:show_text:'<gray>Pousser une limite plus loin'><accent><u>Agrandir</u></accent></hover></click>");
        } else {
            plugin.msg(p, "<gray>Ici, c'est " + label(c, p) + " <gray>(" + size + "). Choisis un endroit libre pour ton 1er coin.");
        }
        p.playSound(p.getLocation(), Sound.BLOCK_NOTE_BLOCK_HAT, 0.6f, 1.2f);
    }

    void showBorders(Player p, long claimId, int seconds) {
        views.put(p.getUniqueId(), new View(claimId, System.currentTimeMillis() + seconds * 1000L));
    }

    private void tick() {
        ticks++;
        if (syncQueued && gp.ready()) syncAll();
        if (ticks % 600 == 0) {
            if (!gp.ready() && gp.connect()) syncQueued = true;
            if (gp.ready()) gp.takeOver(tool(), cfg.getBoolean("pas-de-protection-coffre", true));
        }
        if (dirty && ticks % 50 == 0) save();
        if (ticks % 50 == 25 && enabled()) tickMap();
        if (!enabled()) return;
        long now = System.currentTimeMillis();
        boolean borders = ticks % 4 == 0, slow = ticks % 10 == 0;
        for (Player p : Bukkit.getOnlinePlayers()) {
            UUID u = p.getUniqueId();
            Selection s = selections.get(u);
            boolean shovel = isShovel(p.getInventory().getItemInMainHand());
            if (s != null) {
                if (!p.getWorld().equals(s.world)) {
                    selections.remove(u);
                    continue;
                }
                preview(p, s, shovel, borders, now);
            } else if (shovel && slow && !(plugin.spawnHub() != null && plugin.spawnHub().inHubWorld(p.getWorld()))) {
                idleShovel(p);
            }
            View v = views.get(u);
            if (v != null) {
                if (now > v.until()) views.remove(u);
                else if (borders) {
                    GpBridge.Info c = gp.byId(v.claimId());
                    if (c != null) Borders.draw(p, c.world(), c.minX(), c.minZ(), c.maxX(), c.maxZ(), colorFor(c, p), true);
                }
            }
        }
    }

    /** Zone et prix en direct pendant qu'on choisit le 2e coin (ou l'agrandissement). */
    private void preview(Player p, Selection s, boolean shovel, boolean borders, long now) {
        int tx, ty, tz;
        if (now < s.confirmingUntil) {
            tx = s.bx;
            ty = s.by;
            tz = s.bz;
        } else {
            Block target = shovel ? p.getTargetBlockExact(120, FluidCollisionMode.NEVER) : null;
            if (target == null) {
                if (borders) Borders.corner(p, s.world, s.ax, s.az, SELECTION);
                if (ticks % 10 == 0) p.sendActionBar(plugin.text().parse(shovel
                        ? "<#ffc83d>Vise le coin opposé</#ffc83d> <gray>(jusqu'à 120 blocs) · clic gauche : annuler"
                        : "<gray>Reprends la <#ffc83d>pelle de territoire</#ffc83d> pour choisir le coin opposé"));
                return;
            }
            tx = target.getX();
            ty = target.getY();
            tz = target.getZ();
        }
        Rect r = rect(s, tx, tz);
        if (r == null) {
            selections.remove(p.getUniqueId());
            return;
        }
        Team team = team(p.getUniqueId());
        if (team == null) {
            selections.remove(p.getUniqueId());
            needTeam(p);
            return;
        }
        long extra = s.resize == null ? r.area() : extraOf(s, r);
        long before = teamArea(team);
        String why = extra <= 0 ? "Vise en dehors du territoire" : problem(team, r, extra, s.resize);
        GpBridge.Info under = gp.at(new Location(s.world, tx, ty, tz));
        if (why == null && under != null && (s.resize == null || under.id() != s.resize)) why = "Ce bloc est sur " + plainLabel(under);
        long cost = extra > 0 ? price(before, extra) : 0;
        long balance = plugin.economy().balance(p.getUniqueId());
        Color color = why != null ? OTHER : SELECTION;
        if (borders) {
            Borders.draw(p, s.world, r.minX(), r.minZ(), r.maxX(), r.maxZ(), color, true);
            Borders.corner(p, s.world, s.resize == null ? s.ax : tx, s.resize == null ? s.az : tz, SELECTION);
        }
        String size = "<white>" + r.width() + " × " + r.length() + "</white> <gray>= <white>" + fmt(r.area()) + "</white> blocs";
        String bar;
        if (why != null) {
            bar = size + " <dark_gray>·</dark_gray> <red>" + why;
        } else {
            String priceText = (balance >= cost ? "<#ffc83d>" : "<red>") + money(cost) + (balance >= cost ? "</#ffc83d>" : "</red>");
            bar = size + (s.resize != null ? " <gray>(+" + fmt(extra) + ")" : "") + " <dark_gray>·</dark_gray> <gray>prix " + priceText
                    + (balance >= cost ? " <dark_gray>·</dark_gray> <gray>clic droit : valider" : " <dark_gray>·</dark_gray> <red>pas assez de pièces");
        }
        if (ticks % 2 == 0) p.sendActionBar(plugin.text().parse(bar));
    }

    private long extraOf(Selection s, Rect r) {
        if (s.resize == null) return r.area();
        GpBridge.Info c = gp.byId(s.resize);
        return c == null ? 0 : r.area() - c.area();
    }

    private String plainLabel(GpBridge.Info c) {
        if (c.admin()) return "une zone du serveur";
        Territory t = territories.get(c.id());
        Team team = t == null ? null : teamOf(t);
        return team != null ? "le territoire de " + team.name : "le terrain de " + c.ownerName();
    }

    /** Pelle en main, sans sélection : les terrains autour et ce qu'il faut faire. */
    private void idleShovel(Player p) {
        for (GpBridge.Info c : gp.near(p.getLocation(), 2)) {
            Borders.draw(p, c.world(), c.minX(), c.minZ(), c.maxX(), c.maxZ(), colorFor(c, p), false);
        }
        if (ticks % 20 != 0) return;
        Team team = team(p.getUniqueId());
        String why = worldProblem(p.getWorld());
        String bar;
        if (why != null) bar = "<gray>" + why;
        else if (team == null) bar = "<#ffc83d>Pelle de territoire</#ffc83d> <dark_gray>·</dark_gray> <red>il te faut une équipe : /equipe";
        else bar = "<#ffc83d>Pelle de territoire</#ffc83d> <dark_gray>·</dark_gray> <gray>clic droit sur un 1er coin <dark_gray>·</dark_gray> <white>"
                    + money(nextBlockPrice(teamArea(team))) + "</white> <gray>le bloc";
        p.sendActionBar(plugin.text().parse(bar));
    }

    @EventHandler
    public void onHeld(PlayerItemHeldEvent e) {
        Player p = e.getPlayer();
        ItemStack it = p.getInventory().getItem(e.getNewSlot());
        if (!isShovel(it) || !enabled() || !hinted.add(p.getUniqueId())) return;
        if (plugin.spawnHub() != null && plugin.spawnHub().inHubWorld(p.getWorld())) {
            hinted.remove(p.getUniqueId());
            return;
        }
        help(p);
    }

    /** Les étapes, en chat. */
    void help(Player p) {
        Team team = team(p.getUniqueId());
        p.sendMessage(plugin.text().parse("<#ffc83d><bold>Protéger un terrain</bold></#ffc83d> <gray>avec la pelle de territoire :"));
        p.sendMessage(plugin.text().parse(" <#ffc83d>1.</#ffc83d> <gray>Il faut une équipe" + (team == null
                ? " <dark_gray>(</dark_gray><click:run_command:'/equipe'><accent><u>/equipe</u></accent></click><dark_gray>)</dark_gray>"
                : " <dark_gray>(</dark_gray><white>" + team.name + "</white> <#5ce65c>✔</#5ce65c><dark_gray>)</dark_gray>")));
        p.sendMessage(plugin.text().parse(" <#ffc83d>2.</#ffc83d> <gray>Prends la <#ffc83d>pelle de territoire</#ffc83d> "
                + "<dark_gray>(</dark_gray><click:run_command:'/territoire pelle'><accent><u>/territoire pelle</u></accent></click><dark_gray>)</dark_gray>"
                + " <gray>: clic droit sur un coin, puis vise le coin opposé"));
        p.sendMessage(plugin.text().parse(" <#ffc83d>3.</#ffc83d> <gray>La zone s'affiche en <#ffc83d>particules</#ffc83d> avec son <white>prix</white> (selon la surface)"));
        p.sendMessage(plugin.text().parse(" <#ffc83d>4.</#ffc83d> <gray>Clic droit pour valider, puis <white>Payer</white> dans la fenêtre"));
        p.sendMessage(plugin.text().parse(" <dark_gray>Toute ton équipe pourra y construire. Règles, agrandir, supprimer : </dark_gray>"
                + "<click:run_command:'/territoire'><accent><u>/territoire</u></accent></click>"));
    }

    boolean giveShovel(Player p, boolean quiet) {
        Long last = shovelGiven.get(p.getUniqueId());
        if (hasShovel(p)) {
            if (!quiet) plugin.msg(p, "<gray>Tu as déjà la <#ffc83d>pelle de territoire</#ffc83d> dans ton inventaire : prends-la en main.");
            return false;
        }
        if (last != null && System.currentTimeMillis() - last < 60_000L) {
            plugin.msg(p, "<gray>Attends un peu avant de redemander une pelle.");
            return false;
        }
        if (p.getInventory().firstEmpty() < 0) {
            plugin.msg(p, "<gray>Fais de la place dans ton inventaire pour recevoir la pelle de territoire.");
            return false;
        }
        shovelGiven.put(p.getUniqueId(), System.currentTimeMillis());
        p.getInventory().addItem(shovelItem());
        plugin.msg(p, "<gray>Voici la <#ffc83d>pelle de territoire</#ffc83d> : prends-la en main et fais clic droit sur un coin de ton terrain. "
                + "<dark_gray>(Une pelle en or normale reste un outil normal.)");
        return true;
    }

    // ───────────────────────────── La pelle de territoire n'est pas un outil ─────────────────────────────
    // Elle ne creuse pas, ne se fond pas, ne se répare pas, ne se range nulle part et disparaît si on la jette :
    // impossible d'en accumuler pour en faire des outils ou de l'or (une seule à la fois, redonnée par /territoire pelle).

    private final Map<UUID, Long> lastShovelHint = new HashMap<>();

    private void shovelOnly(Player p) {
        long now = System.currentTimeMillis();
        Long last = lastShovelHint.put(p.getUniqueId(), now);
        if (last != null && now - last < 2500) return;
        p.sendActionBar(plugin.text().parse("<#ffc83d>Pelle de territoire</#ffc83d> <gray>: elle sert seulement à protéger un terrain "
                + "<dark_gray>(une pelle en or normale, elle, creuse)"));
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onShovelDig(org.bukkit.event.block.BlockDamageEvent e) {
        if (!isShovel(e.getItemInHand())) return;
        e.setCancelled(true);
        shovelOnly(e.getPlayer());
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onShovelBreak(org.bukkit.event.block.BlockBreakEvent e) {
        if (!isShovel(e.getPlayer().getInventory().getItemInMainHand())) return;
        e.setCancelled(true);
        shovelOnly(e.getPlayer());
    }

    /** Elle ne va dans aucun autre inventaire (coffre, four, enclume, établi, sac...), ni dans la grille d'artisanat. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onShovelClick(org.bukkit.event.inventory.InventoryClickEvent e) {
        if (!(e.getWhoClicked() instanceof Player p)) return;
        ItemStack cursor = e.getCursor(), current = e.getCurrentItem();
        boolean onCursor = isShovel(cursor), clicked = isShovel(current), moved = false;
        if (e.getClick() == org.bukkit.event.inventory.ClickType.NUMBER_KEY && e.getHotbarButton() >= 0) {
            moved = isShovel(p.getInventory().getItem(e.getHotbarButton()));
        } else if (e.getClick() == org.bukkit.event.inventory.ClickType.SWAP_OFFHAND) {
            moved = isShovel(p.getInventory().getItemInOffHand());
        }
        if (!onCursor && !clicked && !moved) return;
        // Pas dans un sac
        if (onCursor && current != null && current.getType().name().endsWith("BUNDLE")
                || clicked && cursor != null && cursor.getType().name().endsWith("BUNDLE")) {
            e.setCancelled(true);
            return;
        }
        var top = e.getView().getTopInventory();
        boolean inTop = e.getRawSlot() >= 0 && e.getRawSlot() < top.getSize();
        boolean own = top.getType() == org.bukkit.event.inventory.InventoryType.CRAFTING; // son propre inventaire
        if (inTop && (onCursor || moved) || !own && clicked && e.isShiftClick()) {
            e.setCancelled(true);
            shovelOnly(p);
        }
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onShovelDrag(org.bukkit.event.inventory.InventoryDragEvent e) {
        if (!isShovel(e.getOldCursor())) return;
        int topSize = e.getView().getTopInventory().getSize();
        for (int slot : e.getRawSlots()) {
            if (slot < topSize) {
                e.setCancelled(true);
                return;
            }
        }
    }

    /** Jetée, elle disparaît (on en redemande une avec /territoire pelle). */
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    public void onShovelDrop(org.bukkit.event.player.PlayerDropItemEvent e) {
        if (!isShovel(e.getItemDrop().getItemStack())) return;
        e.getItemDrop().remove();
        plugin.msg(e.getPlayer(), "<gray>La <#ffc83d>pelle de territoire</#ffc83d> a disparu. "
                + "<click:run_command:'/territoire pelle'><accent><u>/territoire pelle</u></accent></click> pour la reprendre.");
    }

    @EventHandler(priority = EventPriority.HIGH)
    public void onShovelDeath(org.bukkit.event.entity.PlayerDeathEvent e) {
        e.getDrops().removeIf(this::isShovel);
    }

    /** Pas dans un cadre, sur un support d'armure ou donnée à un allay. */
    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onShovelEntity(org.bukkit.event.player.PlayerInteractEntityEvent e) {
        ItemStack it = e.getHand() == EquipmentSlot.OFF_HAND ? e.getPlayer().getInventory().getItemInOffHand()
                : e.getPlayer().getInventory().getItemInMainHand();
        if (isShovel(it)) e.setCancelled(true);
    }

    @EventHandler(priority = EventPriority.LOW, ignoreCancelled = true)
    public void onShovelStand(org.bukkit.event.player.PlayerArmorStandManipulateEvent e) {
        if (isShovel(e.getPlayerItem())) e.setCancelled(true);
    }

    // ───────────────────────────── Entrées, sorties ─────────────────────────────

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onMove(PlayerMoveEvent e) {
        Location from = e.getFrom(), to = e.getTo();
        if (from.getBlockX() == to.getBlockX() && from.getBlockZ() == to.getBlockZ() && from.getWorld() == to.getWorld()) return;
        enterLeave(e.getPlayer(), to);
    }

    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    public void onTeleport(PlayerTeleportEvent e) {
        enterLeave(e.getPlayer(), e.getTo());
    }

    private void enterLeave(Player p, Location to) {
        if (!enabled() || !cfg.getBoolean("messages-entree", true) || to.getWorld() == null) return;
        if (plugin.spawnHub() != null && plugin.spawnHub().inHubWorld(to.getWorld())) {
            inside.remove(p.getUniqueId());
            return;
        }
        GpBridge.Info c = gp.at(to);
        long id = c == null ? -1 : c.id();
        Long prev = inside.put(p.getUniqueId(), id);
        if (prev == null || prev == id || selections.containsKey(p.getUniqueId())) return;
        if (c != null) {
            Territory t = territories.get(c.id());
            Team mine = team(p.getUniqueId());
            boolean home = t != null && mine != null && t.team.equals(mine.id) || p.getUniqueId().equals(c.owner());
            String rules = "";
            if (!home && t != null) {
                boolean[] r = rules(c);
                rules = " <dark_gray>·</dark_gray> <gray>visiteurs : " + (r[2] ? "<#5ce65c>tout permis" : r[1] ? "<white>portes et coffres"
                        : r[0] ? "<white>portes seulement" : "<#ff6b6b>rien toucher");
            }
            p.sendActionBar(plugin.text().parse((home ? "<#5ce65c>⛨</#5ce65c> <gray>Chez toi : " : "<#ff9f3d>⛨</#ff9f3d> <gray>Tu entres sur ")
                    + label(c, p) + rules));
        } else {
            p.sendActionBar(plugin.text().parse("<dark_gray>⛨</dark_gray> <gray>Terrain libre"));
        }
    }

    /** Quand GriefPrevention refuse de casser ou poser chez une équipe : rappel en français, en bas de l'écran. */
    @EventHandler(priority = EventPriority.MONITOR)
    public void onBreakDenied(org.bukkit.event.block.BlockBreakEvent e) {
        if (e.isCancelled() && !isShovel(e.getPlayer().getInventory().getItemInMainHand())) denied(e.getPlayer(), e.getBlock().getLocation());
    }

    @EventHandler(priority = EventPriority.MONITOR)
    public void onPlaceDenied(org.bukkit.event.block.BlockPlaceEvent e) {
        if (e.isCancelled()) denied(e.getPlayer(), e.getBlock().getLocation());
    }

    private final Map<UUID, Long> lastDenied = new HashMap<>();

    private void denied(Player p, Location l) {
        if (!enabled()) return;
        long now = System.currentTimeMillis();
        Long last = lastDenied.get(p.getUniqueId());
        if (last != null && now - last < 2000) return;
        GpBridge.Info c = gp.at(l);
        Territory t = c == null ? null : territories.get(c.id());
        Team team = t == null ? null : teamOf(t);
        if (team == null || team.members.contains(p.getUniqueId())) return;
        lastDenied.put(p.getUniqueId(), now);
        p.sendActionBar(plugin.text().parse("<#ff6b6b>⛨</#ff6b6b> <gray>Territoire de <" + team.color + ">[" + team.tag + "] " + team.name
                + "</" + team.color + "> <gray>: tu ne peux pas construire ici"));
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        UUID u = e.getPlayer().getUniqueId();
        selections.remove(u);
        views.remove(u);
        inside.remove(u);
        lastClick.remove(u);
        lastDenied.remove(u);
        lastShovelHint.remove(u);
    }

    // ───────────────────────────── Commandes de GriefPrevention ─────────────────────────────

    /** Les commandes de GriefPrevention qui utilisaient les « blocs de protection » renvoient vers les territoires. */
    @EventHandler(priority = EventPriority.LOWEST, ignoreCancelled = true)
    public void onCommand(PlayerCommandPreprocessEvent e) {
        if (!enabled()) return;
        String msg = e.getMessage();
        if (msg.length() < 2) return;
        String label = msg.substring(1).split(" ", 2)[0].toLowerCase(Locale.ROOT);
        if (label.startsWith("griefprevention:")) label = label.substring("griefprevention:".length());
        Player p = e.getPlayer();
        if (p.hasPermission("lyonmc.admin") && p.isSneaking()) return; // un admin peut passer outre (accroupi)
        switch (label) {
            case "claim", "createclaim", "makeclaim", "newclaim" -> {
                e.setCancelled(true);
                menus.main(p);
            }
            case "abandonclaim", "unclaim", "declaim", "removeclaim", "disclaim", "abandontoplevelclaim" -> {
                GpBridge.Info c = gp.at(p.getLocation());
                Territory t = c == null ? null : territories.get(c.id());
                if (t == null) return;
                e.setCancelled(true);
                menus.manage(p, t);
                plugin.msg(p, "<gray>C'est un territoire d'équipe : supprime-le avec le bouton <white>Supprimer</white> (une partie du prix est rendue).");
            }
            case "abandonallclaims" -> {
                for (Territory t : territories.values()) {
                    GpBridge.Info c = gp.byId(t.id);
                    if (c != null && p.getUniqueId().equals(c.owner())) {
                        e.setCancelled(true);
                        plugin.msg(p, "<gray>Tu as des territoires d'équipe : supprime-les un par un dans "
                                + "<click:run_command:'/territoire'><accent><u>/territoire</u></accent></click> (une partie du prix est rendue).");
                        return;
                    }
                }
            }
            default -> {
                if (BLOCKED_GP.contains(label)) {
                    e.setCancelled(true);
                    plugin.msg(p, "<gray>Les terrains se protègent maintenant avec des pièces et la pelle de territoire : "
                            + "<click:run_command:'/territoire'><accent><u>/territoire</u></accent></click>.");
                }
            }
        }
    }
}
