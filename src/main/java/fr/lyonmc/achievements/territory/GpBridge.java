package fr.lyonmc.achievements.territory;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * Accès à GriefPrevention, sans en dépendre pour compiler : GriefPrevention protège les terrains (casse, coffres,
 * explosions...), LyonAchievements gère la pelle, le prix, l'équipe et les règles. Si GriefPrevention n'est pas
 * installé (ou si son API a changé), les territoires sont simplement désactivés.
 */
final class GpBridge {

    /** Une protection GriefPrevention, lue au moment de l'appel. */
    record Info(long id, UUID owner, String ownerName, World world, int minX, int minY, int minZ, int maxX, int maxY, int maxZ,
                boolean admin, boolean child, Object handle) {
        int width() {
            return maxX - minX + 1;
        }

        int length() {
            return maxZ - minZ + 1;
        }

        int area() {
            return width() * length();
        }

        boolean contains(World w, int x, int z) {
            return world.equals(w) && x >= minX && x <= maxX && z >= minZ && z <= maxZ;
        }
    }

    /** Résultat d'une création ou d'un agrandissement : la protection, ou celle qui gêne (peut être null). */
    record Result(boolean ok, Info claim) {
    }

    private final Logger log;
    private Plugin gp;
    private Object instance, store;
    private Class<?> claimClass, permClass;
    private Method getClaimAt, getClaim, createClaim, resizeClaim, deleteClaim, saveClaim, changeOwner, getPlayerData,
            playerClaims, claimsEnabled, setPermission, dropPermission, getPermissions, getId, getOwnerId, getOwnerName,
            lesser, greater, isAdmin, nearby;
    private boolean createHasDryRun;
    private Field explosives, parent, resultOk, resultClaim, toolField, extendField, chestRadiusField;
    private String problem;

    GpBridge(Logger log) {
        this.log = log;
    }

    /** (Re)lit GriefPrevention. Renvoie vrai s'il est utilisable. */
    boolean connect() {
        problem = null;
        gp = Bukkit.getPluginManager().getPlugin("GriefPrevention");
        if (gp == null || !gp.isEnabled()) {
            problem = "GriefPrevention n'est pas installé";
            return false;
        }
        try {
            ClassLoader cl = gp.getClass().getClassLoader();
            Class<?> main = gp.getClass();
            String pkg = main.getPackageName();
            claimClass = Class.forName(pkg + ".Claim", true, cl);
            permClass = Class.forName(pkg + ".ClaimPermission", true, cl);
            instance = main.getField("instance").get(null);
            store = main.getField("dataStore").get(instance);
            Class<?> ds = store.getClass();
            getClaimAt = method(ds, "getClaimAt", Location.class, boolean.class, claimClass);
            getClaim = method(ds, "getClaim", long.class);
            createClaim = find(ds, "createClaim", 12);
            createHasDryRun = createClaim != null;
            if (createClaim == null) createClaim = find(ds, "createClaim", 11);
            resizeClaim = find(ds, "resizeClaim", 8);
            deleteClaim = method(ds, "deleteClaim", claimClass);
            saveClaim = method(ds, "saveClaim", claimClass);
            changeOwner = method(ds, "changeClaimOwner", claimClass, UUID.class);
            getPlayerData = method(ds, "getPlayerData", UUID.class);
            nearby = optional(ds, "getClaims", int.class, int.class);
            claimsEnabled = method(main, "claimsEnabledForWorld", World.class);
            setPermission = method(claimClass, "setPermission", String.class, permClass);
            dropPermission = method(claimClass, "dropPermission", String.class);
            getPermissions = method(claimClass, "getPermissions", ArrayList.class, ArrayList.class, ArrayList.class, ArrayList.class);
            getId = method(claimClass, "getID");
            getOwnerId = method(claimClass, "getOwnerID");
            getOwnerName = method(claimClass, "getOwnerName");
            lesser = method(claimClass, "getLesserBoundaryCorner");
            greater = method(claimClass, "getGreaterBoundaryCorner");
            isAdmin = method(claimClass, "isAdminClaim");
            explosives = claimClass.getField("areExplosivesAllowed");
            parent = claimClass.getField("parent");
            Class<?> result = createClaim.getReturnType();
            resultOk = result.getField("succeeded");
            resultClaim = result.getField("claim");
            playerClaims = getPlayerData.getReturnType().getMethod("getClaims");
            toolField = main.getField("config_claims_modificationTool");
            extendField = optionalField(main, "config_claims_claimsExtendIntoGroundDistance");
            chestRadiusField = optionalField(main, "config_claims_automaticClaimsForNewPlayersRadius");
            return true;
        } catch (Throwable t) {
            problem = "API de GriefPrevention " + gp.getPluginMeta().getVersion() + " non reconnue (" + t + ")";
            log.log(Level.WARNING, "Territoires : " + problem, t);
            gp = null;
            return false;
        }
    }

    boolean ready() {
        return gp != null && gp.isEnabled();
    }

    String problem() {
        return problem;
    }

    String version() {
        return gp == null ? "?" : gp.getPluginMeta().getVersion();
    }

    // ───────────────────────────── Lecture ─────────────────────────────

    Info at(Location l) {
        if (!ready() || l.getWorld() == null) return null;
        try {
            Object c = getClaimAt.invoke(store, l, true, null);
            if (c == null) return null;
            // Les sous-zones comptent comme leur zone principale
            Object top = c;
            for (int i = 0; i < 8 && parent.get(top) != null; i++) top = parent.get(top);
            return info(top);
        } catch (Throwable t) {
            return fail("getClaimAt", t);
        }
    }

    Info byId(long id) {
        if (!ready()) return null;
        try {
            Object c = getClaim.invoke(store, id);
            return c == null ? null : info(c);
        } catch (Throwable t) {
            return fail("getClaim", t);
        }
    }

    /** Protections principales autour d'un endroit (dans les chunks à moins de « radius » chunks). */
    List<Info> near(Location l, int radius) {
        List<Info> out = new ArrayList<>();
        if (!ready() || nearby == null || l.getWorld() == null) return out;
        java.util.Set<Long> seen = new java.util.HashSet<>();
        try {
            int cx = l.getBlockX() >> 4, cz = l.getBlockZ() >> 4;
            for (int x = cx - radius; x <= cx + radius; x++) {
                for (int z = cz - radius; z <= cz + radius; z++) {
                    Object col = nearby.invoke(store, x, z);
                    if (!(col instanceof Collection<?> list)) continue;
                    for (Object c : list) {
                        Object top = c;
                        for (int i = 0; i < 8 && parent.get(top) != null; i++) top = parent.get(top);
                        Info info = info(top);
                        if (info.world().equals(l.getWorld()) && seen.add(info.id())) out.add(info);
                    }
                }
            }
        } catch (Throwable t) {
            fail("getClaims", t);
        }
        return out;
    }

    List<Info> claimsOf(UUID owner) {
        List<Info> out = new ArrayList<>();
        if (!ready()) return out;
        try {
            Object data = getPlayerData.invoke(store, owner);
            Object list = playerClaims.invoke(data);
            if (list instanceof Collection<?> col) for (Object c : new ArrayList<>(col)) out.add(info(c));
        } catch (Throwable t) {
            fail("getClaims", t);
        }
        return out;
    }

    boolean enabledIn(World w) {
        if (!ready()) return false;
        try {
            return (boolean) claimsEnabled.invoke(instance, w);
        } catch (Throwable t) {
            fail("claimsEnabledForWorld", t);
            return false;
        }
    }

    int extendIntoGround() {
        try {
            return extendField == null ? 5 : extendField.getInt(instance);
        } catch (Throwable t) {
            return 5;
        }
    }

    /** Niveau d'accès donné à tout le monde : null, "Access", "Inventory" ou "Build". */
    String publicLevel(Info c) {
        try {
            ArrayList<String> build = new ArrayList<>(), inv = new ArrayList<>(), access = new ArrayList<>(), manage = new ArrayList<>();
            getPermissions.invoke(c.handle(), build, inv, access, manage);
            if (build.contains("public")) return "Build";
            if (inv.contains("public")) return "Inventory";
            if (access.contains("public")) return "Access";
            return null;
        } catch (Throwable t) {
            fail("getPermissions", t);
            return null;
        }
    }

    /** Joueurs (UUID) qui ont un accès « construire » donné à la main (/trust). */
    List<String> builders(Info c) {
        ArrayList<String> build = new ArrayList<>();
        try {
            getPermissions.invoke(c.handle(), build, new ArrayList<String>(), new ArrayList<String>(), new ArrayList<String>());
        } catch (Throwable t) {
            fail("getPermissions", t);
        }
        return build;
    }

    boolean explosions(Info c) {
        try {
            return explosives.getBoolean(c.handle());
        } catch (Throwable t) {
            return false;
        }
    }

    // ───────────────────────────── Écriture ─────────────────────────────

    Result create(World w, int x1, int x2, int y, int z1, int z2, UUID owner, Player creator, boolean dryRun) {
        if (!ready()) return new Result(false, null);
        if (dryRun && !createHasDryRun) return null;
        try {
            int top = w.getMaxHeight() - 1;
            Object r = createHasDryRun
                    ? createClaim.invoke(store, w, x1, x2, y, top, z1, z2, owner, null, null, creator, dryRun)
                    : createClaim.invoke(store, w, x1, x2, y, top, z1, z2, owner, null, null, creator);
            Object c = resultClaim.get(r);
            return new Result(resultOk.getBoolean(r), c == null || (dryRun && resultOk.getBoolean(r)) ? null : info(c));
        } catch (Throwable t) {
            fail("createClaim", t);
            return new Result(false, null);
        }
    }

    Result resize(Info c, int x1, int x2, int z1, int z2, Player p) {
        if (!ready()) return new Result(false, null);
        try {
            Object r = resizeClaim.invoke(store, c.handle(), x1, x2, c.minY(), c.maxY(), z1, z2, p);
            Object other = resultClaim.get(r);
            return new Result(resultOk.getBoolean(r), other == null ? null : info(other));
        } catch (Throwable t) {
            fail("resizeClaim", t);
            return new Result(false, null);
        }
    }

    void delete(Info c) {
        try {
            deleteClaim.invoke(store, c.handle());
        } catch (Throwable t) {
            fail("deleteClaim", t);
        }
    }

    /** Donne un niveau d'accès (« Build », « Inventory », « Access ») à un joueur (UUID) ou à « public » ; null le retire. */
    void level(Info c, String who, String level) {
        try {
            dropPermission.invoke(c.handle(), who);
            if (level != null) {
                @SuppressWarnings({"unchecked", "rawtypes"})
                Object perm = Enum.valueOf((Class<Enum>) permClass, level);
                setPermission.invoke(c.handle(), who, perm);
            }
        } catch (Throwable t) {
            fail("setPermission", t);
        }
    }

    void explosions(Info c, boolean on) {
        try {
            explosives.setBoolean(c.handle(), on);
        } catch (Throwable t) {
            fail("areExplosivesAllowed", t);
        }
    }

    void save(Info c) {
        try {
            saveClaim.invoke(store, c.handle());
        } catch (Throwable t) {
            fail("saveClaim", t);
        }
    }

    boolean changeOwner(Info c, UUID owner) {
        try {
            changeOwner.invoke(store, c.handle(), owner);
            return true;
        } catch (Throwable t) {
            fail("changeClaimOwner", t);
            return false;
        }
    }

    /**
     * La pelle en or est à LyonAchievements : l'outil de GriefPrevention devient un objet introuvable en survie
     * (les admins peuvent le prendre pour les zones admin), et les protections gratuites autour du premier coffre
     * sont coupées. À refaire après un /gpreload.
     */
    void takeOver(Material tool, boolean noChestClaims) {
        if (!ready()) return;
        try {
            if (toolField.get(instance) != tool) {
                toolField.set(instance, tool);
                log.info("Territoires : la pelle en or est gérée par LyonAchievements (outil GriefPrevention : " + tool + ").");
            }
            if (noChestClaims && chestRadiusField != null && chestRadiusField.getInt(instance) >= 0) chestRadiusField.setInt(instance, -1);
        } catch (Throwable t) {
            fail("config_claims_modificationTool", t);
        }
    }

    // ───────────────────────────── Outils ─────────────────────────────

    private Info info(Object c) throws ReflectiveOperationException {
        Location lo = (Location) lesser.invoke(c), hi = (Location) greater.invoke(c);
        Long id = (Long) getId.invoke(c);
        UUID owner = (UUID) getOwnerId.invoke(c);
        String name;
        try {
            name = (String) getOwnerName.invoke(c);
        } catch (Throwable t) {
            name = "?";
        }
        return new Info(id == null ? -1 : id, owner, name, lo.getWorld(),
                Math.min(lo.getBlockX(), hi.getBlockX()), Math.min(lo.getBlockY(), hi.getBlockY()), Math.min(lo.getBlockZ(), hi.getBlockZ()),
                Math.max(lo.getBlockX(), hi.getBlockX()), Math.max(lo.getBlockY(), hi.getBlockY()), Math.max(lo.getBlockZ(), hi.getBlockZ()),
                (boolean) isAdmin.invoke(c), parent.get(c) != null, c);
    }

    private long lastWarn;

    private <T> T fail(String what, Throwable t) {
        long now = System.currentTimeMillis();
        if (now - lastWarn > 60_000L) {
            lastWarn = now;
            Throwable cause = t instanceof java.lang.reflect.InvocationTargetException ite && ite.getCause() != null ? ite.getCause() : t;
            log.log(Level.WARNING, "Territoires : erreur GriefPrevention (" + what + ")", cause);
        }
        return null;
    }

    private static Method method(Class<?> c, String name, Class<?>... args) throws NoSuchMethodException {
        return c.getMethod(name, args);
    }

    private static Method optional(Class<?> c, String name, Class<?>... args) {
        try {
            return c.getMethod(name, args);
        } catch (NoSuchMethodException e) {
            return null;
        }
    }

    private static Method find(Class<?> c, String name, int params) {
        for (Method m : c.getMethods()) if (m.getName().equals(name) && m.getParameterCount() == params) return m;
        return null;
    }

    private static Field optionalField(Class<?> c, String name) {
        try {
            return c.getField(name);
        } catch (NoSuchFieldException e) {
            return null;
        }
    }
}
