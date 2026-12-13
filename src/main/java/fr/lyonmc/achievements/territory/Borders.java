package fr.lyonmc.achievements.territory;

import org.bukkit.Color;
import org.bukkit.HeightMap;
import org.bukkit.Location;
import org.bukkit.Particle;
import org.bukkit.World;
import org.bukkit.entity.Player;

/** Les limites d'un terrain en particules, visibles seulement par le joueur, posées sur le sol. */
final class Borders {

    /** Pas plus de points par dessin (le réseau du serveur n'a pas à souffrir des grands terrains). */
    private static final int MAX_POINTS = 140;
    private static final double VIEW = 72;

    private Borders() {
    }

    static void draw(Player p, World w, int minX, int minZ, int maxX, int maxZ, Color color, boolean corners) {
        if (!p.getWorld().equals(w)) return;
        Location eye = p.getLocation();
        int py = eye.getBlockY();
        double ex = eye.getX(), ez = eye.getZ();
        Particle.DustOptions dust = new Particle.DustOptions(color, 1.3f);
        // Seulement la partie proche du joueur, et assez espacée pour rester sous MAX_POINTS
        int visible = 0;
        for (int pass = 0; pass < 2; pass++) {
            int step = pass == 0 ? 1 : (int) Math.max(1, Math.ceil(visible / (double) MAX_POINTS));
            int i = 0;
            for (int x = minX; x <= maxX; x++) {
                visible += point(p, w, x, minZ, py, ex, ez, dust, pass, step, i++);
                if (maxZ != minZ) visible += point(p, w, x, maxZ, py, ex, ez, dust, pass, step, i++);
            }
            for (int z = minZ + 1; z < maxZ; z++) {
                visible += point(p, w, minX, z, py, ex, ez, dust, pass, step, i++);
                if (maxX != minX) visible += point(p, w, maxX, z, py, ex, ez, dust, pass, step, i++);
            }
        }
        if (corners) {
            corner(p, w, minX, minZ, color);
            corner(p, w, minX, maxZ, color);
            corner(p, w, maxX, minZ, color);
            corner(p, w, maxX, maxZ, color);
        }
    }

    /** Passe 0 : compte les points visibles. Passe 1 : dessine un point sur « step ». */
    private static int point(Player p, World w, int x, int z, int py, double ex, double ez, Particle.DustOptions dust, int pass, int step, int index) {
        double dx = x + 0.5 - ex, dz = z + 0.5 - ez;
        if (dx * dx + dz * dz > VIEW * VIEW) return 0;
        if (pass == 0) return 1;
        if (index % step != 0) return 0;
        p.spawnParticle(Particle.DUST, x + 0.5, ground(w, x, z, py) + 0.15, z + 0.5, 1, 0, 0, 0, 0, dust);
        return 0;
    }

    /** Une colonne lumineuse sur un coin. */
    static void corner(Player p, World w, int x, int z, Color color) {
        if (!p.getWorld().equals(w)) return;
        double dx = x + 0.5 - p.getLocation().getX(), dz = z + 0.5 - p.getLocation().getZ();
        if (dx * dx + dz * dz > VIEW * VIEW * 2) return;
        int y = ground(w, x, z, p.getLocation().getBlockY());
        Particle.DustOptions big = new Particle.DustOptions(color, 2.0f);
        for (int k = 0; k < 4; k++) p.spawnParticle(Particle.DUST, x + 0.5, y + 0.3 + k * 0.7, z + 0.5, 1, 0, 0, 0, 0, big);
        p.spawnParticle(Particle.END_ROD, x + 0.5, y + 3.2, z + 0.5, 1, 0, 0, 0, 0);
    }

    /** Hauteur du sol à cet endroit (ou celle du joueur s'il est sous terre, loin du sol). */
    private static int ground(World w, int x, int z, int py) {
        if (!w.isChunkLoaded(x >> 4, z >> 4)) return py;
        int h = w.getHighestBlockYAt(x, z, HeightMap.MOTION_BLOCKING_NO_LEAVES) + 1;
        return Math.abs(h - py) <= 12 ? h : py;
    }
}
