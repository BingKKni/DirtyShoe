package io.github.bingkkni.dirtyshoe.bukkit;

import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import java.lang.reflect.Method;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.attribute.Attribute;
import org.bukkit.attribute.AttributeInstance;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.event.Event;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.plugin.Plugin;

// 仅探测公开 API，缺少扩展时保留基础服务器行为
final class PlatformApi {
    // 版本号和可选接口缓存
    private static final class Const {
        static final Pattern VERSION = Pattern.compile("^1\\.(\\d+)(?:\\.(\\d+))?"); // 分离游戏版本和构建后缀
        static final String TRACK = "io.papermc.paper.event.player.Player"; // 实体追踪事件前缀
        static final Method RAIN = method(Player.class, "isInRain"); // 当前位置的实际降雨
        static final Method VIEWERS = method(Player.class, "getTrackedBy"); // 已有实体追踪者
        static final Method BODY = method(LivingEntity.class, "getBodyYaw"); // 身体朝向
        static final Method WORLD = method(World.class, "getKey"); // 自定义世界键
        static final Method HAS = method(ItemMeta.class, "hasEquippable"); // 可穿戴组件存在性
        static final Method EQUIP = method(ItemMeta.class, "getEquippable"); // 穿戴组件
        static final Method SLOT = EQUIP == null ? null : method(EQUIP.getReturnType(), "getSlot"); // 允许的槽位
        static final Attribute SCALE = scaleAttribute(); // 缩放属性

        private Const() {}
    }

    private Object parts;
    private Method option;
    private Method left;
    private Method right;

    // 同时具备左右裤腿读取能力才使用服务端选项
    PlatformApi() {
        Class<?> type;
        Class<?> skin;

        try {
            type = Class.forName("com.destroystokyo.paper.ClientOption");
            skin = Class.forName("com.destroystokyo.paper.SkinParts");
            parts = type.getField("SKIN_PARTS").get(null);
            left = skin.getMethod("hasLeftPantsEnabled");
            right = skin.getMethod("hasRightPantsEnabled");
            option = Player.class.getMethod("getClientOption", type);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            option = null;
        }
    }

    // 兼容属性从枚举迁移为注册表接口
    private static Attribute scaleAttribute() {
        for (String key : new String[]{"SCALE", "GENERIC_SCALE"}) {
            try {
                return (Attribute) Attribute.class.getField(key).get(null);
            } catch (ReflectiveOperationException | LinkageError ignored) {
                // 继续尝试旧名称
            }
        }
        return null;
    }

    // 启动时缓存无参方法
    private static Method method(Class<?> type, String name) {
        try {
            return type.getMethod(name);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    // 可选方法不可用时交由调用端回退
    private static Object invoke(Method method, Object target, Object... args) {
        if (method == null || target == null) return null;
        try {
            return method.invoke(target, args);
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return null;
        }
    }

    // 判断模型支点所用的版本
    static boolean legacy(String version) {
        Matcher match = Const.VERSION.matcher(version);

        if (!match.find()) return false;
        return "20".equals(match.group(1)) || "21".equals(match.group(1))
            && (match.group(2) == null || Integer.parseInt(match.group(2)) <= 1);
    }

    // 缺少实际降雨判定时按头顶群系采样
    static Boolean raining(Player player) {
        return (Boolean) invoke(Const.RAIN, player);
    }

    // 热重载时导入服务端实际追踪关系，旧接口缺失时使用距离对账
    static boolean restoreTracking(DirtyShoeServerCore core) {
        Object viewers;

        for (Player target : Bukkit.getOnlinePlayers()) {
            viewers = invoke(Const.VIEWERS, target);
            if (!(viewers instanceof Iterable<?> tracked)) return false;
            for (Object value : tracked) {
                if (value instanceof Player viewer && viewer.canSee(target) && viewer.getWorld() == target.getWorld()) {
                    core.onStartTracking(viewer.getUniqueId(), target.getUniqueId());
                }
            }
        }
        return true;
    }

    // 优先读取身体旋转角
    static float yaw(Player player, float fallback) {
        return invoke(Const.BODY, player) instanceof Number value ? value.floatValue() : fallback;
    }

    // 旧版本没有缩放属性
    static float scale(Player player) {
        AttributeInstance value = Const.SCALE == null ? null : player.getAttribute(Const.SCALE);

        return value == null ? 1f : (float) value.getValue();
    }

    // 世界键缺失时使用世界名
    static String key(World world) {
        Object key = invoke(Const.WORLD, world);

        return key == null ? world.getName() : key.toString();
    }

    // 只读取显式存在的穿戴组件
    static EquipmentSlot slot(ItemMeta meta) {
        if (!Boolean.TRUE.equals(invoke(Const.HAS, meta))) return null;
        return (EquipmentSlot) invoke(Const.SLOT, invoke(Const.EQUIP, meta));
    }

    // 基础服保留协议上报的外层状态
    boolean useMask() {
        return option == null;
    }

    // 将两个开关编码为位标志
    int pants(Player player) {
        Object skin = invoke(option, player, parts);
        Object l = invoke(left, skin);
        Object r = invoke(right, skin);

        if (l == null || r == null) {
            option = null;
            return 3;
        }
        // 低位对应左腿，高位对应右腿
        return (Boolean.TRUE.equals(l) ? 1 : 0) | (Boolean.TRUE.equals(r) ? 2 : 0);
    }

    // 成对探测事件并注册，缺少任一事件时使用核心距离对账
    static boolean tracking(Plugin plugin, Listener listener, DirtyShoeServerCore core) {
        Class<? extends Event> start;
        Class<? extends Event> stop;

        try {
            start = Class.forName(Const.TRACK + "TrackEntityEvent").asSubclass(PlayerEvent.class);
            stop = Class.forName(Const.TRACK + "UntrackEntityEvent").asSubclass(PlayerEvent.class);
            if (method(start, "getEntity") == null || method(stop, "getEntity") == null) return false;
            register(plugin, listener, core, start, true);
            register(plugin, listener, core, stop, false);
            return true;
        } catch (ReflectiveOperationException | LinkageError ignored) {
            return false;
        }
    }

    // 忽略非玩家实体和被取消的追踪
    private static void register(Plugin plugin, Listener listener, DirtyShoeServerCore core, Class<? extends Event> type, boolean start) {
        Method entity = method(type, "getEntity");

        Bukkit.getPluginManager().registerEvent(type, listener, EventPriority.MONITOR, (ignored, event) -> {
            Player viewer;

            if (!type.isInstance(event) || !(invoke(entity, event) instanceof Player target)) return;
            viewer = ((PlayerEvent) event).getPlayer();
            if (start) core.onStartTracking(viewer.getUniqueId(), target.getUniqueId());
            else core.onStopTracking(viewer.getUniqueId(), target.getUniqueId());
        }, plugin, true);
    }
}
