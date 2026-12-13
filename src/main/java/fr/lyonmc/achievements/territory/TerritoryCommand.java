package fr.lyonmc.achievements.territory;

import fr.lyonmc.achievements.LyonAchievements;
import fr.lyonmc.achievements.team.Team;
import org.bukkit.command.Command;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabExecutor;
import org.bukkit.entity.Player;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** /territoire : la liste des territoires de l'équipe, l'aide, la pelle, les limites. */
public final class TerritoryCommand implements TabExecutor {

    private final LyonAchievements plugin;
    private final TerritoryService service;

    public TerritoryCommand(LyonAchievements plugin, TerritoryService service) {
        this.plugin = plugin;
        this.service = service;
    }

    @Override
    public boolean onCommand(CommandSender sender, Command command, String label, String[] args) {
        if (args.length == 1 && args[0].equalsIgnoreCase("reload") && sender.hasPermission("lyonmc.admin")) {
            service.reload();
            plugin.msg(sender, "<gray>Réglages des territoires rechargés.");
            return true;
        }
        if (!(sender instanceof Player p)) {
            plugin.msg(sender, "<gray>Commande réservée aux joueurs.");
            return true;
        }
        if (!service.enabled()) {
            plugin.msg(p, "<gray>Les territoires ne sont pas disponibles pour le moment.");
            return true;
        }
        String sub = args.length == 0 ? "" : args[0].toLowerCase(Locale.ROOT);
        switch (sub) {
            case "" -> {
                GpBridge.Info here = service.gp.at(p.getLocation());
                Territory t = here == null ? null : service.territory(here.id());
                Team team = service.team(p.getUniqueId());
                if (t != null && team != null && t.team.equals(team.id)) service.menus.manage(p, t);
                else service.menus.main(p);
            }
            case "liste", "list" -> service.menus.main(p);
            case "aide", "help" -> service.help(p);
            case "pelle", "shovel" -> service.giveShovel(p, false);
            case "annuler", "cancel" -> service.cancel(p);
            case "voir", "limites" -> {
                GpBridge.Info here = service.gp.at(p.getLocation());
                if (here == null) {
                    plugin.msg(p, "<gray>Tu n'es sur aucun terrain protégé. Pelle de territoire en main, tu vois les terrains autour de toi.");
                } else {
                    service.showBorders(p, here.id(), 30);
                    plugin.msg(p, "<gray>Ici, c'est " + service.label(here, p) + " <gray>: le contour s'affiche pendant 30 secondes.");
                }
            }
            case "gerer", "gérer" -> {
                Territory t = byArg(p, args);
                if (t != null) service.menus.manage(p, t);
            }
            case "agrandir" -> {
                Territory t = byArg(p, args);
                if (t == null) return true;
                if (!service.canManage(p, t)) {
                    plugin.msg(p, "<gray>Seuls le chef d'équipe et " + plugin.teams().memberName(t.creator) + " peuvent agrandir ce territoire.");
                    return true;
                }
                service.startResize(p, t);
            }
            default -> service.help(p);
        }
        return true;
    }

    /** Le territoire donné par son numéro, ou celui où l'on se trouve. */
    private Territory byArg(Player p, String[] args) {
        Territory t = null;
        if (args.length >= 2) {
            try {
                t = service.territory(Long.parseLong(args[1]));
            } catch (NumberFormatException ignored) {
            }
        } else {
            GpBridge.Info here = service.gp.at(p.getLocation());
            t = here == null ? null : service.territory(here.id());
        }
        Team team = service.team(p.getUniqueId());
        if (t == null || ((team == null || !t.team.equals(team.id)) && !p.hasPermission("lyonmc.admin"))) {
            plugin.msg(p, "<gray>Va dans un territoire de ton équipe, ou ouvre " +
                    "<click:run_command:'/territoire liste'><accent><u>la liste</u></accent></click>.");
            return null;
        }
        return t;
    }

    @Override
    public List<String> onTabComplete(CommandSender sender, Command command, String alias, String[] args) {
        List<String> out = new ArrayList<>();
        if (args.length == 1) {
            for (String s : List.of("liste", "aide", "pelle", "voir", "agrandir", "annuler")) {
                if (s.startsWith(args[0].toLowerCase(Locale.ROOT))) out.add(s);
            }
        }
        return out;
    }
}
