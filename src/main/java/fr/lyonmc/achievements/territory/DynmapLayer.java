package fr.lyonmc.achievements.territory;

import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Calque « Territoires » de la Dynmap : un rectangle par territoire, dans la couleur de l'équipe. Sans dépendance
 * pour compiler (l'API de Dynmap est appelée par réflexion) ; si Dynmap n'est pas là, il ne se passe rien.
 */
final class DynmapLayer {

    /** Ce qu'il faut dessiner pour un territoire. */
    record Area(String id, String world, int minX, int minZ, int maxX, int maxZ, String label, String html, int color) {
    }

    private static final String SET_ID = "lyonmc.territoires";

    private final Logger log;
    private Object set;
    private Method createArea, findArea, areas, setCorners, setLabel, setDescription, setLine, setFill, delete, markerId;
    private boolean warned;

    DynmapLayer(Logger log) {
        this.log = log;
    }

    boolean ready() {
        return set != null;
    }

    /** Se branche sur Dynmap (si présent et démarré). Renvoie vrai si le calque est prêt. */
    boolean connect(String label, boolean hidden) {
        if (set != null) return true;
        Plugin dynmap = Bukkit.getPluginManager().getPlugin("dynmap");
        if (dynmap == null || !dynmap.isEnabled()) return false;
        try {
            Object api = dynmap.getClass().getMethod("getMarkerAPI").invoke(dynmap);
            if (api == null) return false; // pas encore prêt
            ClassLoader cl = dynmap.getClass().getClassLoader();
            Class<?> apiClass = Class.forName("org.dynmap.markers.MarkerAPI", true, cl);
            Class<?> setClass = Class.forName("org.dynmap.markers.MarkerSet", true, cl);
            Class<?> areaClass = Class.forName("org.dynmap.markers.AreaMarker", true, cl);
            Class<?> markerClass = Class.forName("org.dynmap.markers.GenericMarker", true, cl);
            Object s = apiClass.getMethod("getMarkerSet", String.class).invoke(api, SET_ID);
            if (s == null) s = apiClass.getMethod("createMarkerSet", String.class, String.class, Set.class, boolean.class)
                    .invoke(api, SET_ID, label, null, false);
            if (s == null) return false;
            setClass.getMethod("setMarkerSetLabel", String.class).invoke(s, label);
            setClass.getMethod("setLayerPriority", int.class).invoke(s, 12);
            setClass.getMethod("setHideByDefault", boolean.class).invoke(s, hidden);
            createArea = setClass.getMethod("createAreaMarker", String.class, String.class, boolean.class, String.class,
                    double[].class, double[].class, boolean.class);
            findArea = setClass.getMethod("findAreaMarker", String.class);
            areas = setClass.getMethod("getAreaMarkers");
            setCorners = areaClass.getMethod("setCornerLocations", double[].class, double[].class);
            setLabel = areaClass.getMethod("setLabel", String.class, boolean.class);
            setDescription = areaClass.getMethod("setDescription", String.class);
            setLine = areaClass.getMethod("setLineStyle", int.class, double.class, int.class);
            setFill = areaClass.getMethod("setFillStyle", double.class, int.class);
            delete = markerClass.getMethod("deleteMarker");
            markerId = markerClass.getMethod("getMarkerID");
            set = s;
            log.info("Territoires : calque « " + label + " » ajouté à la Dynmap.");
            return true;
        } catch (Throwable t) {
            if (!warned) {
                warned = true;
                log.log(Level.WARNING, "Territoires : Dynmap non reconnu, pas de calque sur la carte", t);
            }
            return false;
        }
    }

    /** Met la carte à jour : ajoute ou modifie ces territoires, retire les autres. Renvoie le nombre affiché. */
    int update(List<Area> list) {
        if (set == null) return 0;
        try {
            Set<String> keep = new HashSet<>();
            for (Area a : list) {
                keep.add(a.id());
                double[] xs = {a.minX(), a.maxX() + 1}, zs = {a.minZ(), a.maxZ() + 1};
                Object m = findArea.invoke(set, a.id());
                if (m == null) {
                    m = createArea.invoke(set, a.id(), a.label(), false, a.world(), xs, zs, false);
                    if (m == null) continue;
                } else {
                    setCorners.invoke(m, xs, zs);
                    setLabel.invoke(m, a.label(), false);
                }
                setDescription.invoke(m, a.html());
                setLine.invoke(m, 2, 0.9, a.color());
                setFill.invoke(m, 0.22, a.color());
            }
            Object all = areas.invoke(set);
            if (all instanceof Collection<?> col) {
                for (Object m : new ArrayList<>(col)) {
                    if (!keep.contains(String.valueOf(markerId.invoke(m)))) delete.invoke(m);
                }
            }
            return keep.size();
        } catch (Throwable t) {
            log.log(Level.WARNING, "Territoires : mise à jour de la Dynmap impossible", t);
            set = null;
            return 0;
        }
    }
}
