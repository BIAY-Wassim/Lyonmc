package fr.lyonmc.achievements.core;

import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.util.logging.Level;

/**
 * Fichiers de configuration additionnels (missions.yml, recompenses.yml, evenements.yml)
 * et fichier d'état du serveur (state.yml).
 */
public final class Configs {

    /**
     * Section d'un fichier de config, en prenant celle du .jar si le fichier du serveur ne l'a pas encore
     * (Bukkit renverrait sinon une section vide, sans les valeurs par défaut).
     */
    public static org.bukkit.configuration.ConfigurationSection section(org.bukkit.configuration.Configuration root, String path) {
        if (root.isSet(path)) return root.getConfigurationSection(path);
        org.bukkit.configuration.Configuration defaults = root.getDefaults();
        return defaults == null ? null : defaults.getConfigurationSection(path);
    }

    /**
     * Ajoute (en mémoire, sans toucher au fichier) les éléments du .jar absents d'une section du serveur :
     * sinon un nouveau titre ou une nouvelle mission n'apparaîtrait jamais sur un serveur déjà installé.
     */
    static void mergeChildren(YamlConfiguration yaml, String... paths) {
        org.bukkit.configuration.Configuration def = yaml.getDefaults();
        if (def == null) return;
        for (String path : paths) {
            if (!yaml.isSet(path)) continue; // la section entière vient déjà du .jar
            org.bukkit.configuration.ConfigurationSection mine = yaml.getConfigurationSection(path);
            org.bukkit.configuration.ConfigurationSection theirs = def.getConfigurationSection(path);
            if (mine == null || theirs == null) continue;
            java.util.Set<String> have = mine.getKeys(false);
            for (String k : theirs.getKeys(false)) {
                if (have.contains(k)) continue;
                Object v = theirs.get(k);
                if (v instanceof org.bukkit.configuration.ConfigurationSection s) copy(s, mine.createSection(k));
                else mine.set(k, v);
            }
        }
    }

    private static void copy(org.bukkit.configuration.ConfigurationSection from, org.bukkit.configuration.ConfigurationSection to) {
        for (String k : from.getKeys(false)) {
            Object v = from.get(k);
            if (v instanceof org.bukkit.configuration.ConfigurationSection s) copy(s, to.createSection(k));
            else to.set(k, v);
        }
    }

    private final JavaPlugin plugin;
    private YamlConfiguration missions;
    private YamlConfiguration rewards;
    private YamlConfiguration events;
    private YamlConfiguration jobs;
    private YamlConfiguration news;
    private YamlConfiguration state;
    private YamlConfiguration noel;
    private final File stateFile;

    public Configs(JavaPlugin plugin) {
        this.plugin = plugin;
        this.stateFile = new File(plugin.getDataFolder(), "state.yml");
    }

    public void load() {
        missions = loadOrCreate("missions.yml");
        rewards = loadOrCreate("recompenses.yml");
        // Les nouveautés des mises à jour (titres, couleurs, paliers, missions...) s'ajoutent aux anciens fichiers
        mergeChildren(rewards, "titles", "colors", "trails", "paliers", "grades");
        mergeChildren(missions, "daily.easy", "daily.medium", "daily.hard", "weekly");
        events = loadOrCreate("evenements.yml");
        upgradeBoss();
        addBossKeys();
        rebalanceBoss();
        jobs = loadOrCreate("metiers.yml");
        news = loadOrCreate("actualites.yml");
        noel = loadOrCreate("noel.yml");
        upgradeNoel();
        mergeChildren(jobs, "metiers");
        state = stateFile.exists() ? YamlConfiguration.loadConfiguration(stateFile) : new YamlConfiguration();
    }

    /**
     * Boss plus dur (7.1) : ajoute les nouveaux réglages du boss dans evenements.yml (avec leurs commentaires)
     * et retire les anciens (vie limitée à 1024).
     */
    private void upgradeBoss() {
        org.bukkit.configuration.Configuration def = events.getDefaults();
        ConfigurationSection boss = events.getConfigurationSection("boss");
        if (def == null || boss == null || events.isSet("boss.vie-base")) return;
        for (String k : new String[]{"vie-base", "vie-par-joueur", "degats-distance", "phases", "gardiens-par-joueur", "gardiens-max",
                "gardien-vie", "sbire-vie", "sbires-max", "xp-boss", "xp-gardien", "xp-sbire"}) {
            String path = "boss." + k;
            if (events.isSet(path) || !def.isSet(path)) continue;
            events.set(path, def.get(path));
            if (def instanceof YamlConfiguration y) events.setComments(path, y.getComments(path));
        }
        events.set("boss.health-base", null);
        events.set("boss.health-per-player", null);
        try {
            events.save(new File(plugin.getDataFolder(), "evenements.yml"));
            plugin.getLogger().info("Boss mondial : nouveaux réglages ajoutés à evenements.yml (vie, phases, gardiens, XP).");
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Impossible de mettre à jour evenements.yml", e);
        }
    }

    /**
     * 7.2 : difficulté qui suit les joueurs et protection du stuff dans l'arène. Les réglages sont ajoutés
     * à evenements.yml avec leurs explications (sans eux, les valeurs du .jar s'appliquent quand même).
     */
    private void addBossKeys() {
        org.bukkit.configuration.Configuration def = events.getDefaults();
        if (!(def instanceof YamlConfiguration y) || events.getConfigurationSection("boss") == null) return;
        boolean changed = false;
        for (String k : new String[]{"poids-connectes", "combattants-max", "force-par-joueur", "force-max", "protection"}) {
            String path = "boss." + k;
            if (events.isSet(path) || !y.isSet(path)) continue;
            ConfigurationSection sec = y.getConfigurationSection(path);
            if (sec != null) {
                copy(sec, events.createSection(path));
                for (String sub : sec.getKeys(true)) events.setComments(path + "." + sub, y.getComments(path + "." + sub));
            } else {
                events.set(path, y.get(path));
            }
            events.setComments(path, y.getComments(path));
            changed = true;
        }
        // Ancienne explication de la vie (« par joueur présent au début ») remplacée par la nouvelle
        if (String.join(" ", events.getComments("boss.vie-base")).contains("présent au début")) {
            events.setComments("boss.vie-base", y.getComments("boss.vie-base"));
            changed = true;
        }
        if (!changed) return;
        try {
            events.save(new File(plugin.getDataFolder(), "evenements.yml"));
            plugin.getLogger().info("Boss mondial : réglages ajoutés à evenements.yml (difficulté selon les joueurs, stuff protégé dans l'arène).");
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Impossible de mettre à jour evenements.yml", e);
        }
    }

    /** noel.yml v2 : boss le 26 décembre, décor de Noël (MOTD, icône) dès le 20 novembre. */
    private void upgradeNoel() {
        if (noel.isSet("version")) return;
        org.bukkit.configuration.Configuration def = noel.getDefaults();
        if ("12-24".equals(noel.getString("boss.date"))) noel.set("boss.date", "12-26");
        if (!noel.isSet("periode.visuel-debut")) {
            noel.set("periode.visuel-debut", "11-20");
            noel.setComments("periode.visuel-debut", java.util.List.of("Le décor de Noël (MOTD, icône du serveur) commence plus tôt, avant les activités"));
        }
        if (!noel.isSet("motd.line2-avant") && def != null) {
            noel.set("motd.line2-avant", def.getStringList("motd.line2-avant"));
            noel.setComments("motd.line2-avant", java.util.List.of("Avant le 1er décembre (décor seulement) : l'événement arrive"));
        }
        noel.set("version", 2);
        try {
            noel.save(new File(plugin.getDataFolder(), "noel.yml"));
            plugin.getLogger().info("noel.yml mis à jour : boss de Noël le 26 décembre, MOTD et icône de Noël dès le 20 novembre.");
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Impossible de mettre à jour noel.yml", e);
        }
    }

    /**
     * 7.3.6 : boss plus juste pour les petits groupes (4 joueurs ne doivent plus le voir s'enfuir) :
     * moins de vie par joueur, moins de gardiens, 30 minutes, bouclier limité.
     * Seules les valeurs encore à leur ancien réglage d'origine sont changées.
     */
    private void rebalanceBoss() {
        org.bukkit.configuration.Configuration def = events.getDefaults();
        if (!(def instanceof YamlConfiguration y) || events.getConfigurationSection("boss") == null) return;
        int version = events.getInt("boss.reglages-version", 0);
        if (version >= 3) return;
        if (version < 2) {
            Object[][] changes = {{"vie-par-joueur", 2000, 1400}, {"gardiens-par-joueur", 2, 1}, {"gardiens-max", 12, 8}, {"duration-minutes", 20, 30}};
            for (Object[] c : changes) {
                String path = "boss." + c[0];
                if (events.isSet(path) && events.getDouble(path) == ((Integer) c[1]).doubleValue()) events.set(path, c[2]);
            }
        }
        // 7.3.7 : plus de prolongations comptées. Après la durée normale, le boss reste tant qu'on le frappe
        // et part après « attente-sans-degats-minutes » sans dégâts.
        events.set("boss.prolongations", null);
        events.set("boss.prolongation-minutes", null);
        for (String k : new String[]{"bouclier-max-secondes", "attente-sans-degats-minutes", "duree-max-minutes"}) {
            String path = "boss." + k;
            if (events.isSet(path)) continue;
            events.set(path, y.get(path));
            events.setComments(path, y.getComments(path));
        }
        events.setComments("boss.duration-minutes", y.getComments("boss.duration-minutes"));
        events.set("boss.reglages-version", 3);
        events.setComments("boss.reglages-version", y.getComments("boss.reglages-version"));
        try {
            events.save(new File(plugin.getDataFolder(), "evenements.yml"));
            plugin.getLogger().info("Boss mondial : après 30 min, il reste tant qu'on le frappe et part après 5 min sans dégâts.");
        } catch (IOException e) {
            plugin.getLogger().log(Level.WARNING, "Impossible de mettre à jour evenements.yml", e);
        }
    }

    private YamlConfiguration loadOrCreate(String name) {
        File file = new File(plugin.getDataFolder(), name);
        if (!file.exists()) plugin.saveResource(name, false);
        YamlConfiguration yaml = YamlConfiguration.loadConfiguration(file);
        // Valeurs par défaut (pour les clés absentes d'un ancien fichier)
        try (Reader r = new InputStreamReader(plugin.getResource(name), StandardCharsets.UTF_8)) {
            yaml.setDefaults(YamlConfiguration.loadConfiguration(r));
        } catch (Exception e) {
            plugin.getLogger().log(Level.WARNING, "Valeurs par défaut introuvables pour " + name, e);
        }
        return yaml;
    }

    public YamlConfiguration missions() {
        return missions;
    }

    public YamlConfiguration rewards() {
        return rewards;
    }

    public YamlConfiguration events() {
        return events;
    }

    /** actualites.yml (sans valeurs par défaut : la liste est celle du fichier) */
    public YamlConfiguration news() {
        return news;
    }

    public void saveNews() {
        try {
            news.save(new File(plugin.getDataFolder(), "actualites.yml"));
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Impossible d'enregistrer actualites.yml", e);
        }
    }

    /** noel.yml : calendrier de l'Avent, chasse au trésor, boss de Noël, MOTD et icône de Noël. */
    public YamlConfiguration noel() {
        return noel;
    }

    /** metiers.yml */
    public YamlConfiguration jobs() {
        return jobs;
    }

    /** État persistant du serveur (saison en cours, spawn, hologrammes...). */
    public YamlConfiguration state() {
        return state;
    }

    public void saveState() {
        try {
            state.save(stateFile);
        } catch (IOException e) {
            plugin.getLogger().log(Level.SEVERE, "Impossible d'enregistrer state.yml", e);
        }
    }
}
