package io.github.bingkkni.dirtyshoe.core;

import java.lang.reflect.Method;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Zero-dependency reflective bridge for optional permission ecosystems:
 * LuckPerms API, Fabric Permissions API v0, CraftBukkit/Spigot Permissible (Arclight/CatServer/Mohist/Magma/Youer/Cardboard),
 * and Sponge Subject (SpongeForge/SpongeNeo).
 * Returns Boolean.TRUE, Boolean.FALSE, or null when no external permission decision applies.
 */
public final class PermissionBridge {
    private PermissionBridge() {}

    private static volatile boolean lpChecked;
    private static volatile Method lpProviderGet, lpGetUserManager, lpGetUser, lpGetCachedData, lpGetPermissionData, lpCheckPermission;

    private static volatile boolean fabricV0Checked;
    private static volatile Method fabricV0GetPermValue;

    private static final class BukkitEntityGetter {
        static final BukkitEntityGetter NONE = new BukkitEntityGetter(null);
        final Method getBukkitEntity;
        BukkitEntityGetter(Method getBukkitEntity) { this.getBukkitEntity = getBukkitEntity; }
    }
    private static final class PermissibleAccessor {
        static final PermissibleAccessor NONE = new PermissibleAccessor(null, null);
        final Method isPermissionSet, hasPermission;
        PermissibleAccessor(Method isPermissionSet, Method hasPermission) {
            this.isPermissionSet = isPermissionSet;
            this.hasPermission = hasPermission;
        }
    }
    private static final ConcurrentHashMap<Class<?>, BukkitEntityGetter> BUKKIT_GETTERS = new ConcurrentHashMap<Class<?>, BukkitEntityGetter>();
    private static final ConcurrentHashMap<Class<?>, PermissibleAccessor> PERMISSIBLE_CACHE = new ConcurrentHashMap<Class<?>, PermissibleAccessor>();

    private static final class SpongeAccessor {
        static final SpongeAccessor NONE = new SpongeAccessor(null, null, null);
        final Method permissionValue8, getActiveContexts7, getPermissionValue7;
        SpongeAccessor(Method permissionValue8, Method getActiveContexts7, Method getPermissionValue7) {
            this.permissionValue8 = permissionValue8;
            this.getActiveContexts7 = getActiveContexts7;
            this.getPermissionValue7 = getPermissionValue7;
        }
    }
    private static final ConcurrentHashMap<Class<?>, SpongeAccessor> SPONGE_CACHE = new ConcurrentHashMap<Class<?>, SpongeAccessor>();

    public static Boolean queryExternal(UUID uuid, Object playerEntity, DirtyPermission permission) {
        if (permission == null) return Boolean.FALSE;
        Boolean lp = queryLuckPerms(uuid, permission);
        if (lp != null) return lp;
        if (playerEntity != null) {
            Boolean fab = queryFabricPermissionsV0(playerEntity, permission);
            if (fab != null) return fab;
            Boolean bukkit = queryBukkit(playerEntity, permission);
            if (bukkit != null) return bukkit;
            Boolean sponge = querySponge(playerEntity, permission);
            if (sponge != null) return sponge;
        }
        return null;
    }

    private static Boolean parseTristate(Object tristate) {
        if (tristate == null) return null;
        String name = tristate.toString();
        if ("TRUE".equalsIgnoreCase(name)) return Boolean.TRUE;
        if ("FALSE".equalsIgnoreCase(name)) return Boolean.FALSE;
        if (tristate instanceof Enum<?>) {
            String enumName = ((Enum<?>) tristate).name();
            if ("TRUE".equals(enumName)) return Boolean.TRUE;
            if ("FALSE".equals(enumName)) return Boolean.FALSE;
        }
        return null;
    }

    private static Boolean queryLuckPerms(UUID uuid, DirtyPermission permission) {
        if (uuid == null) return null;
        if (!lpChecked) {
            synchronized (PermissionBridge.class) {
                if (!lpChecked) {
                    try {
                        Class<?> provider = Class.forName("net.luckperms.api.LuckPermsProvider");
                        Class<?> api = Class.forName("net.luckperms.api.LuckPerms");
                        Class<?> userMgr = Class.forName("net.luckperms.api.model.user.UserManager");
                        Class<?> user = Class.forName("net.luckperms.api.model.user.User");
                        Class<?> cachedData = Class.forName("net.luckperms.api.cacheddata.CachedDataManager");
                        Class<?> permData = Class.forName("net.luckperms.api.cacheddata.CachedPermissionData");
                        lpProviderGet = provider.getMethod("get");
                        lpGetUserManager = api.getMethod("getUserManager");
                        lpGetUser = userMgr.getMethod("getUser", UUID.class);
                        lpGetCachedData = user.getMethod("getCachedData");
                        lpGetPermissionData = cachedData.getMethod("getPermissionData");
                        lpCheckPermission = permData.getMethod("checkPermission", String.class);
                    } catch (Throwable ignored) {
                        lpCheckPermission = null;
                    }
                    lpChecked = true;
                }
            }
        }
        Method check = lpCheckPermission;
        if (check == null) return null;
        try {
            Object api = lpProviderGet.invoke(null);
            Object user = lpGetUser.invoke(lpGetUserManager.invoke(api), uuid);
            if (user == null) return null;
            Object permData = lpGetPermissionData.invoke(lpGetCachedData.invoke(user));
            Boolean direct = parseTristate(check.invoke(permData, permission.node));
            if (direct != null) return direct;
            return parseTristate(check.invoke(permData, DirtyPermission.WILDCARD_NODE));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Boolean queryFabricPermissionsV0(Object playerEntity, DirtyPermission permission) {
        if (!fabricV0Checked) {
            synchronized (PermissionBridge.class) {
                if (!fabricV0Checked) {
                    try {
                        Class<?> perms = Class.forName("me.lucko.fabric.api.permissions.v0.Permissions");
                        for (Method m : perms.getMethods()) {
                            if ("getPermissionValue".equals(m.getName()) && m.getParameterTypes().length == 2
                                    && m.getParameterTypes()[1] == String.class
                                    && m.getParameterTypes()[0].isAssignableFrom(playerEntity.getClass())) {
                                fabricV0GetPermValue = m;
                                break;
                            }
                        }
                    } catch (Throwable ignored) {
                        fabricV0GetPermValue = null;
                    }
                    fabricV0Checked = true;
                }
            }
        }
        Method getVal = fabricV0GetPermValue;
        if (getVal == null) return null;
        try {
            Boolean direct = parseTristate(getVal.invoke(null, playerEntity, permission.node));
            if (direct != null) return direct;
            return parseTristate(getVal.invoke(null, playerEntity, DirtyPermission.WILDCARD_NODE));
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static Boolean queryBukkit(Object playerEntity, DirtyPermission permission) {
        Class<?> cls = playerEntity.getClass();
        BukkitEntityGetter getter = BUKKIT_GETTERS.get(cls);
        if (getter == null) {
            getter = resolveBukkitGetter(cls);
            BUKKIT_GETTERS.put(cls, getter);
        }
        if (getter == BukkitEntityGetter.NONE) return null;
        try {
            Object bukkit = getter.getBukkitEntity.invoke(playerEntity);
            if (bukkit == null) return null;
            Class<?> bCls = bukkit.getClass();
            PermissibleAccessor acc = PERMISSIBLE_CACHE.get(bCls);
            if (acc == null) {
                acc = resolvePermissible(bCls);
                PERMISSIBLE_CACHE.put(bCls, acc);
            }
            if (acc == PermissibleAccessor.NONE) return null;
            // Check explicit permission attachment first to avoid Bukkit's unregistered PermissionDefault.OP trap.
            if (Boolean.TRUE.equals(acc.isPermissionSet.invoke(bukkit, permission.node))) {
                return (Boolean) acc.hasPermission.invoke(bukkit, permission.node);
            }
            if (Boolean.TRUE.equals(acc.isPermissionSet.invoke(bukkit, DirtyPermission.WILDCARD_NODE))) {
                return (Boolean) acc.hasPermission.invoke(bukkit, DirtyPermission.WILDCARD_NODE);
            }
            if (!permission.defaultAllowInMultiplayer) {
                if (Boolean.TRUE.equals(acc.hasPermission.invoke(bukkit, permission.node))
                        || Boolean.TRUE.equals(acc.hasPermission.invoke(bukkit, DirtyPermission.WILDCARD_NODE))) {
                    return Boolean.TRUE;
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Method findPublicMethod(Class<?> cls, String name, Class<?>... params) {
        for (Class<?> iface : cls.getInterfaces()) {
            try { return iface.getMethod(name, params); } catch (NoSuchMethodException ignored) {}
            Method sub = findPublicMethod(iface, name, params);
            if (sub != null) return sub;
        }
        Class<?> sup = cls.getSuperclass();
        if (sup != null) {
            Method sub = findPublicMethod(sup, name, params);
            if (sub != null) return sub;
        }
        try {
            Method m = cls.getMethod(name, params);
            try { m.setAccessible(true); } catch (Throwable ignored) {}
            return m;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    private static BukkitEntityGetter resolveBukkitGetter(Class<?> cls) {
        Method getBukkit = findPublicMethod(cls, "getBukkitEntity");
        return getBukkit == null ? BukkitEntityGetter.NONE : new BukkitEntityGetter(getBukkit);
    }

    private static PermissibleAccessor resolvePermissible(Class<?> bCls) {
        Method isSet = findPublicMethod(bCls, "isPermissionSet", String.class);
        Method hasPerm = findPublicMethod(bCls, "hasPermission", String.class);
        return isSet != null && hasPerm != null ? new PermissibleAccessor(isSet, hasPerm) : PermissibleAccessor.NONE;
    }

    private static Boolean querySponge(Object playerEntity, DirtyPermission permission) {
        Class<?> cls = playerEntity.getClass();
        SpongeAccessor acc = SPONGE_CACHE.get(cls);
        if (acc == null) {
            acc = resolveSponge(cls);
            SPONGE_CACHE.put(cls, acc);
        }
        if (acc == SpongeAccessor.NONE) return null;
        try {
            if (acc.permissionValue8 != null) {
                Boolean direct = parseTristate(acc.permissionValue8.invoke(playerEntity, permission.node));
                if (direct != null) return direct;
                return parseTristate(acc.permissionValue8.invoke(playerEntity, DirtyPermission.WILDCARD_NODE));
            }
            if (acc.getPermissionValue7 != null && acc.getActiveContexts7 != null) {
                Object contexts = acc.getActiveContexts7.invoke(playerEntity);
                Boolean direct = parseTristate(acc.getPermissionValue7.invoke(playerEntity, contexts, permission.node));
                if (direct != null) return direct;
                return parseTristate(acc.getPermissionValue7.invoke(playerEntity, contexts, DirtyPermission.WILDCARD_NODE));
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static SpongeAccessor resolveSponge(Class<?> cls) {
        try {
            Class<?> subject = Class.forName("org.spongepowered.api.service.permission.Subject");
            if (!subject.isAssignableFrom(cls)) return SpongeAccessor.NONE;
            try {
                Method pv8 = subject.getMethod("permissionValue", String.class);
                return new SpongeAccessor(pv8, null, null);
            } catch (NoSuchMethodException ignored) {
                Method ctx7 = subject.getMethod("getActiveContexts");
                Method gpv7 = subject.getMethod("getPermissionValue", java.util.Set.class, String.class);
                return new SpongeAccessor(null, ctx7, gpv7);
            }
        } catch (Throwable ignored) {
            return SpongeAccessor.NONE;
        }
    }
}
