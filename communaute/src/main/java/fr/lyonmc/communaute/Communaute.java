package fr.lyonmc.communaute;

import fr.lyonmc.achievements.LyonAchievements;
import fr.lyonmc.achievements.rewards.Bundle;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.JoinConfiguration;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.entity.Player;
import org.bukkit.plugin.ServicePriority;
import org.bukkit.plugin.java.JavaPlugin;
import org.bukkit.scheduler.BukkitTask;

import java.time.LocalDate;
import java.time.YearMonth;
import java.time.ZoneId;
import java.time.temporal.IsoFields;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * COMMUNAUTE (par wassdead) : accueil des nouveaux, centre d'aide, règlement, votes, parrainage, fidélité,
 * amis, messages privés et signalements.
 * S'appuie sur LyonAchievements pour les pièces, les lots, les profils et l'affichage.
 */
public final class Communaute extends JavaPlugin implements TabExecutor {

    private LyonAchievements lyon;
    private Store store;
    private Welcome welcome;
    private Votes votes;
    private Referral referral;
    private Loyalty loyalty;
    private Goals goals;
    private HappyHours happyHours;
    private WebExport export;
    private Help help;
    private Friends friends;
    private Messages messages;
    private Reports reports;
    private Moderation moderation;
    private Site site;
    private Suggestions suggestions;
    private final List<BukkitTask> tasks = new ArrayList<>();

    @Override
    public void onEnable() {
        lyon = JavaPlugin.getPlugin(LyonAchievements.class);
        saveDefaultConfig();
        addMissingSections();
        store = new Store(this);
        store.load();

        welcome = new Welcome(this);
        votes = new Votes(this);
        referral = new Referral(this);
        loyalty = new Loyalty(this);
        goals = new Goals(this);
        happyHours = new HappyHours(this);
        export = new WebExport(this);
        help = new Help(this);
        friends = new Friends(this);
        messages = new Messages(this);
        reports = new Reports(this);
        moderation = new Moderation(this);
        suggestions = new Suggestions(this);
        suggestions.load();
        site = new Site(this);
        site.load();

        var pm = getServer().getPluginManager();
        pm.registerEvents(welcome, this);
        pm.registerEvents(votes, this);
        pm.registerEvents(loyalty, this);
        pm.registerEvents(goals, this);
        pm.registerEvents(help, this);
        pm.registerEvents(friends, this);
        pm.registerEvents(messages, this);
        pm.registerEvents(reports, this);
        pm.registerEvents(moderation, this);
        pm.registerEvents(site, this);
        votes.hookVotifier();
        votes.logSites();

        // LyonAchievements affiche « AFK » dans TAB et un panneau « Communauté » sur le grand écran du hub
        getServer().getServicesManager().register(fr.lyonmc.achievements.api.AfkProvider.class, loyalty, this, ServicePriority.Normal);
        getServer().getServicesManager().register(fr.lyonmc.achievements.api.ScreenPanel.class, new Panel(this), this, ServicePriority.Normal);

        for (String c : List.of("vote", "premierspas", "parrain", "objectif", "bienvenue", "communaute", "aide", "regles", "astuces",
                "ami", "msg", "r", "ignorer", "espion", "report", "signalements", "mute", "unmute", "avertir", "tempban", "sanctions", "suggestion")) {
            var cmd = getCommand(c);
            if (cmd != null) {
                cmd.setExecutor(this);
                cmd.setTabCompleter(this);
            }
        }
        for (Player p : Bukkit.getOnlinePlayers()) loyalty.joined(p, 0);
        // Site : page Suggestions (lien donné en jeu par /suggestion)
        site.start();
        suggestions.export();
        startTasks();
        getLogger().info("COMMUNAUTE activé : " + store.all().size() + " joueurs connus.");
    }

    @Override
    public void onDisable() {
        if (site != null) site.stop();
        for (BukkitTask t : tasks) t.cancel();
        tasks.clear();
        if (welcome != null) welcome.hideAll();
        if (store != null) {
            for (Player p : Bukkit.getOnlinePlayers()) store.get(p).lastSeen = System.currentTimeMillis();
            store.save(false);
        }
        getServer().getServicesManager().unregisterAll(this);
    }

    private void startTasks() {
        for (BukkitTask t : tasks) t.cancel();
        tasks.clear();
        tasks.add(Bukkit.getScheduler().runTaskTimer(this, loyalty::tickSecond, 20L, 20L));
        tasks.add(Bukkit.getScheduler().runTaskTimer(this, welcome::tick, 40L, 40L));
        tasks.add(Bukkit.getScheduler().runTaskTimer(this, () -> {
            referral.tick();
            votes.tick();
            goals.tick();
            happyHours.tick();
            help.tick();
            friends.tick();
        }, 100L, 600L));
        tasks.add(Bukkit.getScheduler().runTaskTimer(this, export::export, 200L, 1200L));
        tasks.add(Bukkit.getScheduler().runTaskTimer(this, votes::tickChecks, 40L, 30L));
        tasks.add(Bukkit.getScheduler().runTaskTimer(this, votes::tickWatch, 600L, 600L));
        tasks.add(Bukkit.getScheduler().runTaskTimer(this, site::cleanup, 600L, 600L));
        tasks.add(Bukkit.getScheduler().runTaskTimer(this, () -> store.save(true), 2400L, 2400L));
    }

    /** Ajoute au config.yml du serveur les nouvelles parties d'une mise à jour, sans toucher au reste. */
    /** Recopie les commentaires du fichier du .jar pour une partie ajoutée (le fichier reste expliqué). */
    private static void copyComments(org.bukkit.configuration.Configuration from, org.bukkit.configuration.Configuration to, String key) {
        to.setComments(key, from.getComments(key));
        to.setInlineComments(key, from.getInlineComments(key));
        org.bukkit.configuration.ConfigurationSection sec = from.getConfigurationSection(key);
        if (sec == null) return;
        for (String sub : sec.getKeys(true)) {
            String path = key + "." + sub;
            to.setComments(path, from.getComments(path));
            to.setInlineComments(path, from.getInlineComments(path));
        }
    }

    private void addMissingSections() {
        var cfg = getConfig();
        var defaults = cfg.getDefaults();
        if (defaults == null) return;
        boolean changed = false;
        // Lu avant d'ajouter les clés manquantes (sinon la version du .jar serait prise pour celle du fichier)
        int version = cfg.isSet("config-version") ? cfg.getInt("config-version") : 1;
        for (String key : defaults.getKeys(false)) {
            if (!cfg.isSet(key)) {
                cfg.set(key, defaults.get(key));
                copyComments(defaults, cfg, key);
                changed = true;
            }
        }
        // 1.1 : nouvelle étape « métier » des premiers pas, et guide de départ avec les métiers, l'aide et les règles
        if (version < 2) {
            var steps = cfg.getConfigurationSection("accueil.etapes");
            var defSteps = defaults.getConfigurationSection("accueil.etapes");
            if (steps != null && defSteps != null) {
                for (String k : defSteps.getKeys(false)) {
                    if (!steps.isSet(k)) steps.set(k, defSteps.get(k));
                }
            }
            List<String> pages = cfg.getStringList("accueil.livre.pages");
            boolean untouched = pages.size() == 7 && pages.get(6).contains("Bon jeu") && pages.stream().noneMatch(x -> x.contains("/regles"));
            if (untouched) cfg.set("accueil.livre.pages", defaults.getStringList("accueil.livre.pages"));
            cfg.set("config-version", 2);
            changed = true;
        }
        // 1.4.2 / 1.4.3 : protéger sa base = territoire d'équipe payé, avec la pelle de territoire
        // (textes encore d'origine, ou ceux de la 1.4.2, seulement)
        if (version < 4) {
            for (String old : new String[]{"clic droit avec la pelle en or sur deux coins opposés", "avec une équipe, pelle en or sur 2 coins"}) {
                replaceIfUnchanged(cfg, defaults, "accueil.etapes.protection.texte", old);
            }
            for (String old : new String[]{"Avec la pelle en or : clic droit sur deux coins opposés de ta base.",
                    "Avec la pelle en or : clic droit sur un coin de ta base, puis sur le coin opposé."}) {
                replaceIfUnchanged(cfg, defaults, "faq", old);
            }
            for (String old : new String[]{"Tu gagnes des blocs de protection en jouant.", "Pelle en or : clic droit sur un coin, puis vise le coin opposé."}) {
                replaceIfUnchanged(cfg, defaults, "aide.sujets.protection.pages", old);
            }
            List<String> pages = cfg.getStringList("accueil.livre.pages");
            List<String> def = defaults.getStringList("accueil.livre.pages");
            for (int i = 0; i < pages.size(); i++) {
                String pg = pages.get(i);
                if (pg.contains("Avec la pelle en or : clic droit sur deux coins opposés de ta base.")
                        || pg.contains("Pelle en or : clic droit sur un coin, puis sur le coin opposé. La zone et son prix s'affichent")) {
                    for (String d : def) if (d.startsWith("<bold>Protéger ta base</bold>")) pages.set(i, d);
                }
            }
            cfg.set("accueil.livre.pages", pages);
            cfg.set("config-version", 4);
            changed = true;
        }
        if (changed) saveConfig();
    }

    /** Remplace un réglage par celui du .jar s'il contient encore l'ancien texte d'origine. */
    private static void replaceIfUnchanged(org.bukkit.configuration.Configuration cfg, org.bukkit.configuration.Configuration defaults,
                                           String path, String oldText) {
        Object cur = cfg.get(path);
        if (cur == null || !String.valueOf(cur).contains(oldText)) return;
        if (cur instanceof List<?> list && path.equals("faq")) {
            // Seulement la réponse sur la protection
            List<Object> out = new java.util.ArrayList<>(list);
            List<?> defList = defaults.getList("faq", List.of());
            for (int i = 0; i < out.size(); i++) {
                if (!String.valueOf(out.get(i)).contains(oldText)) continue;
                for (Object d : defList) if (String.valueOf(d).contains("Comment protéger ma maison")) out.set(i, d);
            }
            cfg.set(path, out);
            return;
        }
        cfg.set(path, defaults.get(path));
    }

    // ───────────────────────────── Outils communs ─────────────────────────────

    public LyonAchievements lyon() {
        return lyon;
    }

    public Store store() {
        return store;
    }

    public Votes votes() {
        return votes;
    }

    public Referral referral() {
        return referral;
    }

    public Loyalty loyalty() {
        return loyalty;
    }

    public Goals goals() {
        return goals;
    }

    public HappyHours happyHours() {
        return happyHours;
    }

    public Welcome welcome() {
        return welcome;
    }

    public Help help() {
        return help;
    }

    public Friends friends() {
        return friends;
    }

    public Moderation moderation() {
        return moderation;
    }

    Site site() {
        return site;
    }

    Suggestions suggestions() {
        return suggestions;
    }

    WebExport webExport() {
        return export;
    }

    /** Section de la config (celle du .jar si le fichier du serveur ne l'a pas). */
    public ConfigurationSection section(String path) {
        if (getConfig().isSet(path)) return getConfig().getConfigurationSection(path);
        return getConfig().getDefaults() == null ? null : getConfig().getDefaults().getConfigurationSection(path);
    }

    public Bundle bundle(String path) {
        return Bundle.of(section(path));
    }

    /** « 150 pièces, 15 points de saison » */
    public Component describe(String path) {
        List<Component> parts = lyon.rewards().describe(bundle(path));
        return parts.isEmpty() ? Component.empty() : Component.join(JoinConfiguration.separator(Component.text(", ", fr.lyonmc.achievements.util.Text.GRAY)), parts);
    }

    /** Donne un lot de la config à un joueur connecté. */
    public void give(Player p, String path) {
        lyon.rewards().grant(p, bundle(path));
    }

    /** Donne un lot maintenant, ou à la prochaine connexion si le joueur est hors ligne. */
    public void giveOrQueue(UUID uuid, String name, String path) {
        Player online = Bukkit.getPlayer(uuid);
        if (online != null) {
            give(online, path);
            online.sendMessage(lyon.prefixed("<gray>Récompense : ").append(describe(path)));
        } else {
            store.getOrCreate(uuid, name).pending.add(path);
        }
    }

    public void deliverPending(Player p) {
        PlayerData d = store.get(p);
        if (d.pending.isEmpty()) return;
        List<String> list = new ArrayList<>(d.pending);
        d.pending.clear();
        for (String path : list) {
            give(p, path);
            p.sendMessage(lyon.prefixed("<gray>Récompense reçue pendant ton absence : ").append(describe(path)));
        }
    }

    public Component parse(String mini, TagResolver... resolvers) {
        return lyon.text().parse(mini, resolvers);
    }

    public void msg(CommandSender to, String mini, TagResolver... resolvers) {
        lyon.msg(to, mini, resolvers);
    }

    public boolean sameIpAllowed() {
        return getConfig().getBoolean("anti-triche.meme-ip-autorise", false);
    }

    public boolean inHub(Player p) {
        return lyon.spawnHub() != null && lyon.spawnHub().inHub(p.getLocation());
    }

    public boolean isMine(World w) {
        World mine = lyon.resources() == null ? null : lyon.resources().world();
        return w != null && mine != null && w.equals(mine);
    }

    public ZoneId zone() {
        return lyon.text().zone();
    }

    public String month() {
        return YearMonth.now(zone()).toString();
    }

    public String week() {
        LocalDate d = LocalDate.now(zone());
        return d.get(IsoFields.WEEK_BASED_YEAR) + "-S" + String.format("%02d", d.get(IsoFields.WEEK_OF_WEEK_BASED_YEAR));
    }

    public static String num(long n) {
        return String.format(Locale.FRANCE, "%,d", n).replace(' ', ' ').replace(' ', ' ');
    }

    // ───────────────────────────── Commandes ─────────────────────────────

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("communaute")) {
            admin(sender, args);
            return true;
        }
        if (name.equals("signalements") && !(sender instanceof Player)) {
            reports.staffCommand(sender, args);
            return true;
        }
        // Modération (aussi depuis la console)
        switch (name) {
            case "mute" -> {
                moderation.mute(sender, args);
                return true;
            }
            case "unmute" -> {
                moderation.unmute(sender, args);
                return true;
            }
            case "avertir" -> {
                moderation.warn(sender, args);
                return true;
            }
            case "tempban" -> {
                moderation.tempban(sender, args);
                return true;
            }
            case "sanctions" -> {
                moderation.list(sender, args);
                return true;
            }
            default -> {
            }
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage("Commande réservée aux joueurs.");
            return true;
        }
        switch (name) {
            case "vote" -> votes.command(p, args);
            case "premierspas" -> welcome.command(p, args);
            case "parrain" -> referral.command(p, args);
            case "objectif" -> goals.command(p);
            case "bienvenue" -> welcome.welcomeCommand(p);
            case "aide" -> help.command(p, args);
            case "regles" -> help.openRules(p);
            case "astuces" -> help.toggleTips(p);
            case "ami" -> friends.command(p, args);
            case "msg" -> messages.msg(p, args);
            case "r" -> messages.reply(p, args);
            case "ignorer" -> messages.ignore(p, args);
            case "espion" -> messages.spy(p);
            case "report" -> reports.command(p, args);
            case "signalements" -> reports.staffCommand(p, args);
            case "suggestion" -> site.command(p, args);
            default -> {
            }
        }
        return true;
    }

    private void admin(CommandSender s, String[] args) {
        String sub = args.length > 0 ? args[0].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "reload" -> {
                reloadConfig();
                addMissingSections();
                votes.logSites();
                happyHours.reload();
                site.start();
                msg(s, "<gray>COMMUNAUTE rechargé.");
            }
            case "vote" -> {
                if (args.length < 2) {
                    msg(s, "<gray>Usage : <white>/communaute vote <joueur> [site]");
                    return;
                }
                votes.handleVote(args[1], args.length > 2 ? args[2] : "test");
                msg(s, "<gray>Vote simulé pour <white>" + args[1] + "</white>.");
            }
            case "bonus" -> {
                int minutes = 60;
                try {
                    if (args.length > 1) minutes = Integer.parseInt(args[1]);
                } catch (NumberFormatException ignored) {
                }
                happyHours.start("manuel", minutes * 60_000L);
                msg(s, "<gray>Heure bonus lancée pour <white>" + minutes + "</white> min.");
            }
            case "objectif" -> {
                goals.next(true);
                msg(s, "<gray>Nouvel objectif : <white>" + goals.currentName());
            }
            case "premierspas" -> {
                if (args.length < 3 || !args[1].equalsIgnoreCase("reset")) {
                    msg(s, "<gray>Usage : <white>/communaute premierspas reset <joueur>");
                    return;
                }
                Player t = Bukkit.getPlayerExact(args[2]);
                if (t == null) {
                    msg(s, "<gray>Joueur non connecté.");
                    return;
                }
                welcome.reset(t);
                msg(s, "<gray>Premiers pas remis à zéro pour <white>" + t.getName() + "</white>.");
            }
            default -> {
                msg(s, "<white><bold>COMMUNAUTE</bold></white> <dark_gray>par wassdead");
                for (String l : List.of(
                        "<white>/communaute reload</white> <dark_gray>recharger la config",
                        "<white>/communaute vote <joueur> [site]</white> <dark_gray>simuler un vote",
                        "<white>/communaute bonus [minutes]</white> <dark_gray>lancer une heure bonus",
                        "<white>/communaute objectif</white> <dark_gray>passer à l'objectif suivant",
                        "<white>/communaute premierspas reset <joueur></white> <dark_gray>recommencer les premiers pas",
                        "<white>/mute <joueur> [durée] [raison]</white> <dark_gray>réduire au silence (/unmute pour annuler)",
                        "<white>/avertir <joueur> <raison></white> <dark_gray>avertissement (noté dans l'historique)",
                        "<white>/tempban <joueur> <durée> [raison]</white> <dark_gray>exclure pour un temps (2h, 1j, 1sem)",
                        "<white>/sanctions <joueur></white> <dark_gray>historique des sanctions",
                        "<white>/signalements</white> <dark_gray>signalements en attente · <white>/espion</white> <dark_gray>voir les messages privés")) {
                    s.sendMessage(parse("  " + l));
                }
            }
        }
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        String name = command.getName().toLowerCase(Locale.ROOT);
        if (name.equals("communaute") && args.length == 1) out.addAll(List.of("reload", "vote", "bonus", "objectif", "premierspas"));
        else if (name.equals("parrain") && args.length == 1) {
            out.add("top");
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (name.equals("premierspas") && args.length == 1) out.addAll(List.of("cacher", "afficher"));
        else if (name.equals("suggestion") && args.length == 1) out.add("deconnexion");
        else if (name.equals("communaute") && args.length == 2 && args[0].equalsIgnoreCase("vote")) Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        else if (name.equals("aide") && args.length == 1) {
            var sec = section("aide.sujets");
            if (sec != null) out.addAll(sec.getKeys(false));
        } else if (name.equals("ami")) {
            if (args.length == 1) out.addAll(List.of("ajouter", "accepter", "refuser", "retirer", "liste"));
            else if (args.length == 2) Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if ((name.equals("msg") || name.equals("ignorer")) && args.length == 1) {
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (name.equals("report") && args.length == 1) {
            out.add("bug");
            Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
        } else if (name.equals("signalements") && args.length == 1) out.add("traiter");
        else if (List.of("mute", "unmute", "avertir", "tempban", "sanctions").contains(name)) {
            if (args.length == 1) Bukkit.getOnlinePlayers().forEach(p -> out.add(p.getName()));
            else if (args.length == 2 && (name.equals("mute") || name.equals("tempban"))) out.addAll(List.of("10m", "30m", "1h", "2h", "1j", "3j", "1sem"));
        }
        String last = args.length == 0 ? "" : args[args.length - 1].toLowerCase(Locale.ROOT);
        out.removeIf(x -> !x.toLowerCase(Locale.ROOT).startsWith(last));
        return out;
    }
}
