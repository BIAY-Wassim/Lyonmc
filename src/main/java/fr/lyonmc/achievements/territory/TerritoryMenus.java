package fr.lyonmc.achievements.territory;

import fr.lyonmc.achievements.LyonAchievements;
import fr.lyonmc.achievements.core.Items;
import fr.lyonmc.achievements.menu.ConfirmMenu;
import fr.lyonmc.achievements.menu.MenuHolder;
import fr.lyonmc.achievements.team.Team;
import fr.lyonmc.achievements.util.Text;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.format.TextDecoration;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.Inventory;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Map;

/** Les fenêtres des territoires : liste de l'équipe, gestion (règles), confirmation avec le prix. */
final class TerritoryMenus {

    private static final TextColor GOLD = TextColor.color(0xFFC83D), GREEN = TextColor.color(0x5CE65C), RED = TextColor.color(0xFF6B6B);

    private final LyonAchievements plugin;
    private final TerritoryService service;

    TerritoryMenus(LyonAchievements plugin, TerritoryService service) {
        this.plugin = plugin;
        this.service = service;
    }

    private Component title(String s) {
        return Component.text(s, Text.WHITE).decorate(TextDecoration.BOLD);
    }

    // ───────────────────────────── Liste ─────────────────────────────

    void main(Player p) {
        if (!service.enabled()) {
            plugin.msg(p, "<gray>Les territoires ne sont pas disponibles pour le moment.");
            return;
        }
        Team team = service.team(p.getUniqueId());
        MenuHolder holder = new MenuHolder();
        Inventory inv = Bukkit.createInventory(holder, 54, Component.text(team == null ? "Territoires" : "Territoires · " + team.name));
        holder.inventory(inv);
        TextColor accent = plugin.text().accent();

        inv.setItem(4, Items.item(Material.BOOK, title("Comment ça marche"), List.of(
                Items.line("1. Il faut une équipe (/equipe)"),
                Items.line("2. Prends la pelle de territoire (en bas)"),
                Items.line("3. Clic droit sur un coin de ton terrain,"),
                Items.line("   puis sur le coin opposé"),
                Items.line("4. La zone s'affiche en particules, avec"),
                Items.line("   son prix : clic droit, puis Payer"),
                Items.EMPTY,
                Items.line("Toute ton équipe peut y construire."),
                Items.line("Les autres joueurs ne peuvent rien y"),
                Items.line("casser, ouvrir ni faire exploser,"),
                Items.line("sauf si tu changes les règles."),
                Items.EMPTY,
                Items.action("Clic : l'aide dans le chat", accent)), false));
        holder.action(4, pl -> {
            pl.closeInventory();
            service.help(pl);
        });

        if (team == null) {
            inv.setItem(22, Items.item(Material.WHITE_BANNER, Component.text("Il te faut une équipe", RED).decorate(TextDecoration.BOLD), List.of(
                    Items.line("Un territoire appartient à une équipe :"),
                    Items.line("tous ses membres peuvent y construire."),
                    Items.EMPTY,
                    Items.line("Crée ton équipe (même seul) ou"),
                    Items.line("demande à un chef de t'inviter."),
                    Items.EMPTY,
                    Items.action("Clic : ouvrir les équipes", accent)), true));
            holder.action(22, pl -> plugin.teamCommand().openMenu(pl));
        } else {
            List<Territory> list = service.territoriesOf(team);
            int[] slots = {19, 20, 21, 22, 23, 24, 25, 28, 29, 30, 31, 32, 33, 34};
            int i = 0;
            for (Territory t : list) {
                if (i >= slots.length) break;
                GpBridge.Info c = service.gp.byId(t.id);
                if (c == null) continue;
                int slot = slots[i++];
                inv.setItem(slot, Items.item(Material.GRASS_BLOCK, Component.text("Territoire n°" + i, Text.WHITE), List.of(
                        Items.kv("Taille", c.width() + " × " + c.length() + " blocs"),
                        Items.kv("Surface", TerritoryService.fmt(c.area()) + " blocs"),
                        Items.kv("Position", c.world().getName() + "  " + (c.minX() + c.maxX()) / 2 + " " + (c.minZ() + c.maxZ()) / 2),
                        Items.kv("Payé par", plugin.teams().memberName(t.creator)),
                        Items.EMPTY,
                        Items.action("Clic : règles et options", accent),
                        Items.dark("Clic droit : voir ses limites")), false));
                holder.click(slot, (pl, click) -> {
                    if (click.isRightClick()) {
                        pl.closeInventory();
                        service.showBorders(pl, t.id, 20);
                        plugin.msg(pl, "<gray>Les limites s'affichent en particules pendant 20 secondes (si tu es à côté).");
                    } else manage(pl, t);
                });
            }
            if (list.isEmpty()) {
                inv.setItem(22, Items.item(Material.MAP, Component.text("Pas encore de territoire", Text.WHITE), List.of(
                        Items.line("Prends la pelle de territoire et fais"),
                        Items.line("clic droit sur un coin de ton terrain."),
                        Items.EMPTY,
                        Items.line("Tu verras la zone et son prix"),
                        Items.line("avant de payer.")), false));
            }
        }

        inv.setItem(48, Items.item(Material.GOLDEN_SHOVEL, Component.text("Recevoir la pelle de territoire", GOLD), List.of(
                Items.line("La pelle pour choisir ton terrain."),
                Items.line("Une pelle en or normale reste"),
                Items.line("un outil normal : seule celle-ci"),
                Items.line("sert à protéger un terrain."),
                Items.EMPTY,
                Items.action("Clic : la recevoir", accent)), true));
        holder.action(48, pl -> {
            pl.closeInventory();
            service.giveShovel(pl, false);
        });
        inv.setItem(50, priceItem(team));
        Items.fill(inv);
        p.openInventory(inv);
    }

    /** Le tableau des prix, avec la surface déjà protégée par l'équipe. */
    private org.bukkit.inventory.ItemStack priceItem(Team team) {
        long have = team == null ? 0 : service.teamArea(team);
        List<Component> lore = new ArrayList<>();
        lore.add(Items.line("Le prix dépend de la surface"));
        lore.add(Items.line("(largeur × longueur, toute la hauteur)."));
        lore.add(Items.line("Plus ton équipe a de terrain, plus"));
        lore.add(Items.line("le bloc suivant coûte cher :"));
        lore.add(Items.EMPTY);
        long from = 0;
        for (Map<?, ?> tier : service.cfg().getMapList("prix")) {
            long upto = toLong(tier.get("jusqua")), per = toLong(tier.get("par-bloc"));
            String range = upto > 0 ? "de " + TerritoryService.fmt(from) + " à " + TerritoryService.fmt(upto) + " blocs" : "au-delà de " + TerritoryService.fmt(from) + " blocs";
            boolean here = team != null && have >= from && (upto <= 0 || have < upto);
            lore.add(Component.text((here ? "➤ " : "  ") + range + " : ", here ? GOLD : Text.GRAY)
                    .append(Component.text(service.money(per) + " le bloc", Text.WHITE)));
            if (upto <= 0) break;
            from = upto;
        }
        lore.add(Items.EMPTY);
        lore.add(Items.kv("Exemple 20 × 20", service.money(service.price(have, 400))));
        if (team != null) {
            lore.add(Items.kv("Déjà protégé par l'équipe", TerritoryService.fmt(have) + " blocs"));
            long max = service.cfg().getLong("surface-max-equipe", 40000);
            if (max > 0) lore.add(Items.kv("Maximum par équipe", TerritoryService.fmt(max) + " blocs"));
        }
        lore.add(Items.kv("Remboursé si supprimé", service.cfg().getInt("remboursement-pourcent", 50) + " %"));
        return Items.item(Material.GOLD_INGOT, title("Prix des terrains"), lore, false);
    }

    private static long toLong(Object o) {
        if (o instanceof Number n) return n.longValue();
        try {
            return o == null ? 0 : Long.parseLong(o.toString().trim());
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    // ───────────────────────────── Gestion d'un territoire ─────────────────────────────

    void manage(Player p, Territory t) {
        GpBridge.Info c = service.gp.byId(t.id);
        Team team = service.teamOf(t);
        if (c == null || team == null) {
            plugin.msg(p, "<gray>Ce territoire n'existe plus.");
            return;
        }
        boolean member = team.members.contains(p.getUniqueId()) || p.hasPermission("lyonmc.admin");
        if (!member) {
            plugin.msg(p, "<gray>Ce territoire n'est pas à ton équipe.");
            return;
        }
        boolean boss = service.canManage(p, t);
        MenuHolder holder = new MenuHolder();
        Inventory inv = Bukkit.createInventory(holder, 54, Component.text("Territoire · " + team.name));
        holder.inventory(inv);
        TextColor accent = plugin.text().accent();
        String date = new SimpleDateFormat("dd/MM/yyyy").format(new Date(t.created));

        inv.setItem(4, Items.item(Material.FILLED_MAP, title("Ton territoire"), List.of(
                Items.kv("Taille", c.width() + " × " + c.length() + " blocs"),
                Items.kv("Surface", TerritoryService.fmt(c.area()) + " blocs (toute la hauteur)"),
                Items.kv("Coins", c.minX() + " " + c.minZ() + "  →  " + c.maxX() + " " + c.maxZ()),
                Items.kv("Monde", c.world().getName()),
                Items.kv("Payé par", plugin.teams().memberName(t.creator) + " le " + date),
                Items.kv("Total payé", service.money(t.paid)),
                Items.EMPTY,
                Items.line("Toute l'équipe " + team.name + " (" + team.members.size() + " membre" + (team.members.size() > 1 ? "s" : "") + ")"),
                Items.line("peut construire et tout ouvrir ici.")), false));

        inv.setItem(13, Items.item(Material.OAK_SIGN, title("Règles pour les visiteurs"), List.of(
                Items.line("Ce que les joueurs qui ne sont pas"),
                Items.line("dans ton équipe ont le droit de faire."),
                Items.EMPTY,
                boss ? Items.action("Clique sur une règle pour la changer", accent)
                        : Items.dark("Seuls le chef et " + plugin.teams().memberName(t.creator) + " peuvent les changer")), false));

        boolean[] r = service.rules(c);
        String[] names = {"Portes, boutons et leviers", "Coffres, fours et tonneaux", "Construire et casser", "Explosions"};
        Material[] icons = {Material.OAK_DOOR, Material.CHEST, Material.BRICKS, Material.TNT};
        String[][] help = {
                {"Ouvrir les portes et portillons,", "appuyer sur les boutons et leviers."},
                {"Ouvrir les coffres, fours, tonneaux", "et autres rangements (et les portes)."},
                {"Poser et casser des blocs, et tout", "le reste (coffres et portes compris)."},
                {"Les creepers et la TNT abîment", "le terrain (pour tout le monde)."}};
        int[] slots = {19, 21, 23, 25};
        for (int i = 0; i < 4; i++) {
            int rule = i;
            boolean on = r[i];
            List<Component> lore = new ArrayList<>();
            lore.add(Items.line(help[i][0]));
            lore.add(Items.line(help[i][1]));
            lore.add(Items.EMPTY);
            lore.add(Component.text(on ? "✔ Autorisé" : "✘ Interdit", on ? GREEN : RED));
            if (boss) lore.add(Items.action("Clic : " + (on ? "interdire" : "autoriser"), accent));
            inv.setItem(slots[i], Items.item(icons[i], Component.text(names[i], Text.WHITE), lore, on));
            inv.setItem(slots[i] + 9, Items.item(on ? Material.LIME_STAINED_GLASS_PANE : Material.RED_STAINED_GLASS_PANE,
                    Component.text(on ? "✔ Autorisé" : "✘ Interdit", on ? GREEN : RED), boss ? List.of(Items.action("Clic : changer", accent)) : List.of(), false));
            if (boss) {
                holder.action(slots[i], pl -> {
                    service.toggle(pl, t, rule);
                    manage(pl, t);
                });
                holder.action(slots[i] + 9, pl -> {
                    service.toggle(pl, t, rule);
                    manage(pl, t);
                });
            }
        }

        inv.setItem(39, Items.item(Material.NAME_TAG, Component.text("Un ami hors de l'équipe ?", Text.WHITE), List.of(
                Items.line("Pour qu'un joueur précis puisse"),
                Items.line("construire ici sans être dans l'équipe,"),
                Items.line(c.ownerName() + " (propriétaire du terrain) se met"),
                Items.line("dans le territoire et tape :"),
                Items.EMPTY,
                Component.text("/trust <pseudo>", Text.WHITE),
                Items.dark("/untrust <pseudo> pour retirer")), false));
        inv.setItem(41, Items.item(Material.ENDER_EYE, Component.text("Voir les limites", Text.WHITE), List.of(
                Items.line("Affiche le contour en particules"),
                Items.line("pendant 30 secondes."),
                Items.EMPTY,
                Items.action("Clic : voir", accent)), false));
        holder.action(41, pl -> {
            pl.closeInventory();
            service.showBorders(pl, t.id, 30);
            plugin.msg(pl, "<gray>Le contour s'affiche en particules pendant 30 secondes : <white>" + c.minX() + " " + c.minZ() + "</white> → <white>"
                    + c.maxX() + " " + c.maxZ() + "</white>.");
        });

        if (boss) {
            Team mine = service.team(p.getUniqueId());
            long next = service.nextBlockPrice(service.teamArea(team));
            inv.setItem(47, Items.item(Material.GOLDEN_SHOVEL, Component.text("Agrandir", GOLD), List.of(
                    Items.line("Vise un bloc en dehors du territoire :"),
                    Items.line("il s'agrandit jusque-là."),
                    Items.line("Tu ne paies que les blocs en plus"),
                    Items.line("(" + service.money(next) + " le bloc pour l'instant)."),
                    Items.EMPTY,
                    Items.action("Clic : agrandir", accent)), false));
            if (mine != null && mine.id.equals(team.id)) holder.action(47, pl -> service.startResize(pl, t));
            long refund = service.refund(t);
            inv.setItem(51, Items.item(Material.BARRIER, Component.text("Supprimer le territoire", RED), List.of(
                    Items.line("Le terrain n'est plus protégé."),
                    Items.kv("Rendu à " + plugin.teams().memberName(t.creator), service.money(refund)),
                    Items.EMPTY,
                    Items.action("Clic : supprimer", accent)), false));
            holder.action(51, pl -> ConfirmMenu.open(pl, "Supprimer ce territoire ?",
                    Items.item(Material.BARRIER, Component.text("Supprimer le territoire", RED), List.of(), false),
                    List.of(Items.line("Le terrain ne sera plus protégé."), Items.kv("Rendu", service.money(refund))),
                    pl2 -> service.delete(pl2, t), pl2 -> manage(pl2, t)));
        }
        inv.setItem(49, Items.item(Material.ARROW, Component.text("Retour", Text.WHITE), List.of(), false));
        holder.action(49, this::main);
        Items.fill(inv);
        p.openInventory(inv);
    }

    // ───────────────────────────── Confirmation ─────────────────────────────

    void confirm(Player p, Team team, TerritoryService.Rect r, long extra, long cost, String detail, boolean resize) {
        MenuHolder holder = new MenuHolder();
        Inventory inv = Bukkit.createInventory(holder, 45, Component.text(resize ? "Agrandir le territoire ?" : "Protéger ce terrain ?"));
        holder.inventory(inv);
        long balance = plugin.economy().balance(p.getUniqueId());
        boolean enough = balance >= cost;

        List<Component> info = new ArrayList<>();
        info.add(Items.kv("Taille", r.width() + " × " + r.length() + " blocs"));
        info.add(Items.kv("Surface", TerritoryService.fmt(r.area()) + " blocs (toute la hauteur)"));
        if (resize) info.add(Items.kv("Blocs en plus", TerritoryService.fmt(extra)));
        info.add(Items.kv("Centre", r.centerX() + " " + r.centerZ()));
        info.add(Items.kv("Équipe", team.name));
        info.add(Items.EMPTY);
        info.add(Component.text("Prix  ", Text.GRAY).append(Component.text(service.money(cost), GOLD).decorate(TextDecoration.BOLD)));
        info.add(Items.dark(detail + " (pièces par bloc)"));
        info.add(Items.kv("Ton argent", service.money(balance) + (enough ? "  →  " + service.money(balance - cost) : "")));
        inv.setItem(13, Items.item(Material.FILLED_MAP, title(resize ? "Ton territoire agrandi" : "Ton futur territoire"), info, false));

        inv.setItem(22, Items.item(Material.OAK_SIGN, Component.text("Ce qui sera protégé", Text.WHITE), List.of(
                Items.line("Le contour doré que tu vois en particules,"),
                Items.line("du sous-sol jusqu'au ciel."),
                Items.EMPTY,
                Items.line("Ton équipe : construire, coffres, portes."),
                Items.line("Les autres : rien du tout (pas de casse,"),
                Items.line("pas de vol, pas d'explosion)."),
                Items.EMPTY,
                Items.dark("Tu pourras changer ces règles après :"),
                Items.dark("/territoire")), false));

        if (enough) {
            inv.setItem(29, Items.item(Material.LIME_CONCRETE, Component.text("✔ Payer " + service.money(cost), GREEN).decorate(TextDecoration.BOLD),
                    List.of(Items.line(resize ? "et agrandir le territoire" : "et protéger ce terrain")), true));
            holder.action(29, service::confirm);
        } else {
            inv.setItem(29, Items.item(Material.GRAY_CONCRETE, Component.text("Pas assez de pièces", RED), List.of(
                    Items.kv("Il te manque", service.money(cost - balance)),
                    Items.line("Choisis un terrain plus petit.")), false));
        }
        inv.setItem(31, Items.item(Material.YELLOW_CONCRETE, Component.text("↺ Choisir un autre " + (resize ? "bloc" : "coin"), GOLD), List.of(
                Items.line(resize ? "Vise un autre bloc et fais clic droit." : "Le 1er coin reste, vise un autre coin"),
                resize ? Items.EMPTY : Items.line("opposé et fais clic droit.")), false));
        holder.action(31, service::retry);
        inv.setItem(33, Items.item(Material.RED_CONCRETE, Component.text("✘ Annuler", RED), List.of(), false));
        holder.action(33, service::cancel);
        Items.fill(inv);
        p.openInventory(inv);
        p.playSound(p.getLocation(), org.bukkit.Sound.BLOCK_NOTE_BLOCK_CHIME, 0.6f, 1.2f);
    }
}
