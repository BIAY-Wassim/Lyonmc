package fr.lyonmc.achievements.territory;

import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;

/** Un territoire d'équipe : une protection GriefPrevention payée par un membre, ouverte à toute l'équipe. */
final class Territory {

    final long id;
    String team;
    UUID creator;
    /** Total payé (création et agrandissements), pour le remboursement. */
    long paid;
    long created;
    /** Membres de l'équipe à qui on a donné l'accès « construire » (pour le retirer s'ils partent). */
    final Set<UUID> granted = new LinkedHashSet<>();

    Territory(long id, String team, UUID creator) {
        this.id = id;
        this.team = team;
        this.creator = creator;
        this.created = System.currentTimeMillis();
    }
}
