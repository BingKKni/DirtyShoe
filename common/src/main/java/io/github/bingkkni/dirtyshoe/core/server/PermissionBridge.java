package io.github.bingkkni.dirtyshoe.core.server;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import java.lang.reflect.Method;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

// 零编译依赖的外部权限反射桥接器：依次尝试 LuckPerms、Fabric Permissions v0、Bukkit 混合端与 Sponge
public final class PermissionBridge {
    // 缓存混合端玩家实体的 getBukkitEntity 反射句柄
    private record BukkitEntityGetter(Method getBukkitEntity) {
        static final BukkitEntityGetter NONE = new BukkitEntityGetter(null); // 表示目标类不具备 Bukkit 实体方法
    }

    // 缓存 Bukkit Permissible 的权限查询反射句柄对
    private record PermissibleAccessor(Method isPermissionSet, Method hasPermission) {
        static final PermissibleAccessor NONE = new PermissibleAccessor(null, null); // 表示目标对象未实现 Permissible
    }

    // 缓存 Sponge Subject 的权限查询反射句柄（兼容新旧两代 API）
    private record SpongeAccessor(Method permissionValue8, Method getActiveContexts7, Method getPermissionValue7) {
        static final SpongeAccessor NONE = new SpongeAccessor(null, null, null); // 表示目标类不是 Sponge Subject
    }

    private static volatile boolean lpChecked;
    private static volatile boolean fabricV0Checked;
    private static volatile Method lpProviderGet;
    private static volatile Method lpGetUserManager;
    private static volatile Method lpGetUser;
    private static volatile Method lpGetCachedData;
    private static volatile Method lpGetPermissionData;
    private static volatile Method lpCheckPermission;
    private static volatile Method fabricV0GetPermValue;
    private static final ConcurrentHashMap<Class<?>, BukkitEntityGetter> BUKKIT_GETTERS = new ConcurrentHashMap<>(); // 按实体类型缓存 Bukkit 获取方法
    private static final ConcurrentHashMap<Class<?>, PermissibleAccessor> PERMISSIBLE_CACHE = new ConcurrentHashMap<>(); // 按权限对象类型缓存权限查询方法
    private static final ConcurrentHashMap<Class<?>, SpongeAccessor> SPONGE_CACHE = new ConcurrentHashMap<>(); // 按主体类型缓存 Sponge 权限接口

    private PermissionBridge() {}

    // 依次查询所有可选外部权限生态，返回 TRUE/FALSE 表示明确裁决，返回 null 表示未命中
    public static Boolean queryExternal(UUID uuid, Object playerEntity, DirtyPermission permission) {
        Boolean result;

        if (permission == null) return Boolean.FALSE;
        result = queryLuckPerms(uuid, permission);
        if (result != null) return result;
        if (playerEntity != null) {
            result = queryFabricPermissionsV0(playerEntity, permission);
            if (result != null) return result;
            result = queryBukkit(playerEntity, permission);
            if (result != null) return result;
            return querySponge(playerEntity, permission);
        }
        return null;
    }

    // 解析各类权限插件的三态返回值，未定义状态统一返回 null
    private static Boolean parseTristate(Object tristate) {
        String name;

        if (tristate == null) return null;
        name = tristate.toString();
        if ("TRUE".equalsIgnoreCase(name)) return Boolean.TRUE;
        if ("FALSE".equalsIgnoreCase(name)) return Boolean.FALSE;
        if (tristate instanceof Enum<?> e) {
            if ("TRUE".equals(e.name())) return Boolean.TRUE;
            if ("FALSE".equals(e.name())) return Boolean.FALSE;
        }
        return null;
    }

    // 反射查询 LuckPerms 缓存权限数据（先查精确节点，再查全局通配节点）
    private static Boolean queryLuckPerms(UUID uuid, DirtyPermission permission) {
        Boolean direct;
        Object user;
        Object permData;
        Method check;

        if (uuid == null) return null;
        if (!lpChecked) {
            synchronized (PermissionBridge.class) {
                if (!lpChecked) {
                    try {
                        lpProviderGet = Class.forName("net.luckperms.api.LuckPermsProvider").getMethod("get");
                        lpGetUserManager = Class.forName("net.luckperms.api.LuckPerms").getMethod("getUserManager");
                        lpGetUser = Class.forName("net.luckperms.api.model.user.UserManager").getMethod("getUser", UUID.class);
                        lpGetCachedData = Class.forName("net.luckperms.api.model.user.User").getMethod("getCachedData");
                        lpGetPermissionData = Class.forName("net.luckperms.api.cacheddata.CachedDataManager").getMethod("getPermissionData");
                        lpCheckPermission = Class.forName("net.luckperms.api.cacheddata.CachedPermissionData").getMethod("checkPermission", String.class);
                    } catch (Throwable ignored) {
                        lpCheckPermission = null;
                    }
                    lpChecked = true;
                }
            }
        }
        check = lpCheckPermission;
        if (check == null) return null;
        try {
            user = lpGetUser.invoke(lpGetUserManager.invoke(lpProviderGet.invoke(null)), uuid);
            if (user == null) return null;
            permData = lpGetPermissionData.invoke(lpGetCachedData.invoke(user));
            direct = parseTristate(check.invoke(permData, permission.node));
            return direct != null ? direct : parseTristate(check.invoke(permData, DirtyPermission.Const.WILDCARD_NODE));
        } catch (Throwable ignored) {
            return null;
        }
    }

    // 反射查询 Fabric Permissions API v0 的三态权限值
    private static Boolean queryFabricPermissionsV0(Object playerEntity, DirtyPermission permission) {
        Boolean direct;
        Method getVal;

        if (!fabricV0Checked) {
            synchronized (PermissionBridge.class) {
                if (!fabricV0Checked) {
                    try {
                        for (Method m : Class.forName("me.lucko.fabric.api.permissions.v0.Permissions").getMethods()) {
                            if ("getPermissionValue".equals(m.getName())
                                    && m.getParameterCount() == 2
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
        getVal = fabricV0GetPermValue;
        if (getVal == null) return null;
        try {
            direct = parseTristate(getVal.invoke(null, playerEntity, permission.node));
            return direct != null ? direct : parseTristate(getVal.invoke(null, playerEntity, DirtyPermission.Const.WILDCARD_NODE));
        } catch (Throwable ignored) {
            return null;
        }
    }

    // 查询 Bukkit/Spigot 混合端的 Permissible 权限
    private static Boolean queryBukkit(Object playerEntity, DirtyPermission permission) {
        Object bukkit;
        BukkitEntityGetter getter = BUKKIT_GETTERS.computeIfAbsent(playerEntity.getClass(), PermissionBridge::resolveBukkitGetter);
        PermissibleAccessor acc;

        if (getter == BukkitEntityGetter.NONE) return null;
        try {
            bukkit = getter.getBukkitEntity().invoke(playerEntity);
            if (bukkit == null) return null;
            acc = PERMISSIBLE_CACHE.computeIfAbsent(bukkit.getClass(), PermissionBridge::resolvePermissible);
            if (acc == PermissibleAccessor.NONE) return null;
            // 优先查 isPermissionSet 显式附件，避开 Bukkit 未注册节点默认按 OP 规则返回 false 的坑
            if (Boolean.TRUE.equals(acc.isPermissionSet().invoke(bukkit, permission.node))) {
                return (Boolean) acc.hasPermission().invoke(bukkit, permission.node);
            }
            if (Boolean.TRUE.equals(acc.isPermissionSet().invoke(bukkit, DirtyPermission.Const.WILDCARD_NODE))) {
                return (Boolean) acc.hasPermission().invoke(bukkit, DirtyPermission.Const.WILDCARD_NODE);
            }
            if (!permission.defaultAllowInMultiplayer
                    && (Boolean.TRUE.equals(acc.hasPermission().invoke(bukkit, permission.node))
                        || Boolean.TRUE.equals(acc.hasPermission().invoke(bukkit, DirtyPermission.Const.WILDCARD_NODE)))) {
                return Boolean.TRUE;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    // 优先沿公共接口和父类查找可调用方法，避免反射访问非公有实现类触发模块权限异常
    private static Method findPublicMethod(Class<?> cls, String name, Class<?>... params) {
        Class<?> sup;
        Method sub;
        Method method;

        for (Class<?> iface : cls.getInterfaces()) {
            try {
                return iface.getMethod(name, params);
            } catch (NoSuchMethodException ignored) {}
            sub = findPublicMethod(iface, name, params);
            if (sub != null) return sub;
        }
        sup = cls.getSuperclass();
        if (sup != null) {
            sub = findPublicMethod(sup, name, params);
            if (sub != null) return sub;
        }
        try {
            method = cls.getMethod(name, params);
            try {
                method.setAccessible(true);
            } catch (Throwable ignored) {}
            return method;
        } catch (NoSuchMethodException ignored) {
            return null;
        }
    }

    // 解析混合端玩家类上的 getBukkitEntity 方法
    private static BukkitEntityGetter resolveBukkitGetter(Class<?> cls) {
        Method getBukkit = findPublicMethod(cls, "getBukkitEntity");

        return getBukkit == null ? BukkitEntityGetter.NONE : new BukkitEntityGetter(getBukkit);
    }

    // 解析 Bukkit 实体类上的权限查询方法对
    private static PermissibleAccessor resolvePermissible(Class<?> cls) {
        Method isSet = findPublicMethod(cls, "isPermissionSet", String.class);
        Method hasPerm = findPublicMethod(cls, "hasPermission", String.class);

        return isSet != null && hasPerm != null ? new PermissibleAccessor(isSet, hasPerm) : PermissibleAccessor.NONE;
    }

    // 查询 SpongeForge 或 SpongeNeo 的 Subject 权限
    private static Boolean querySponge(Object playerEntity, DirtyPermission permission) {
        Boolean direct;
        Object contexts;
        SpongeAccessor acc = SPONGE_CACHE.computeIfAbsent(playerEntity.getClass(), PermissionBridge::resolveSponge);

        if (acc == SpongeAccessor.NONE) return null;
        try {
            if (acc.permissionValue8() != null) {
                direct = parseTristate(acc.permissionValue8().invoke(playerEntity, permission.node));
                return direct != null ? direct : parseTristate(acc.permissionValue8().invoke(playerEntity, DirtyPermission.Const.WILDCARD_NODE));
            }
            if (acc.getPermissionValue7() != null && acc.getActiveContexts7() != null) {
                contexts = acc.getActiveContexts7().invoke(playerEntity);
                direct = parseTristate(acc.getPermissionValue7().invoke(playerEntity, contexts, permission.node));
                return direct != null ? direct : parseTristate(acc.getPermissionValue7().invoke(playerEntity, contexts, DirtyPermission.Const.WILDCARD_NODE));
            }
        } catch (Throwable ignored) {}
        return null;
    }

    // 解析 Sponge Subject 接口的权限方法签名
    private static SpongeAccessor resolveSponge(Class<?> cls) {
        Class<?> subject;

        try {
            subject = Class.forName("org.spongepowered.api.service.permission.Subject");
            if (!subject.isAssignableFrom(cls)) return SpongeAccessor.NONE;
            try {
                return new SpongeAccessor(subject.getMethod("permissionValue", String.class), null, null);
            } catch (NoSuchMethodException ignored) {
                return new SpongeAccessor(
                    null,
                    subject.getMethod("getActiveContexts"),
                    subject.getMethod("getPermissionValue", Set.class, String.class)
                );
            }
        } catch (Throwable ignored) {
            return SpongeAccessor.NONE;
        }
    }
}
