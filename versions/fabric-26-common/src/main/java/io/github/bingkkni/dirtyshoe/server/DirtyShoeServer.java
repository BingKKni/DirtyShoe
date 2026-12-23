package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.PermissionBridge;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.util.TriState;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Fabric 26.x 服务端适配器，所有回调严格在服务端主线程执行且不引用任何客户端类
public final class DirtyShoeServer implements DirtyShoeServerCore.ServerBridge {
    // 护甲唯一标识键与参与沾灰的装备槽位常量
    public static final class Const {
        public static final String ARMOR_ID_KEY = "dirtyshoe_id"; // 写入物品自定义数据的护甲唯一 ID 键名
        public static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 需要追踪脏污的脚部与腿部槽位

        private Const() {}
    }

    private static final Logger LOG = LoggerFactory.getLogger("DirtyShoe/Server");
    private static final Map<MinecraftServer, DirtyShoeServer> INSTANCES = new IdentityHashMap<>();
    private static final Map<CustomData, String> ARMOR_ID_CACHE = Collections.synchronizedMap(new WeakHashMap<>());
    private static final EnumMap<DirtyPermission, Identifier> PERMISSION_IDS = createPermissionIds();
    private static final Identifier WILDCARD_PERMISSION = tryId("dirtyshoe", "all");
    private static final Method CHECK_PERMISSION_V1 = resolveCheckPermissionV1();

    private final MinecraftServer server;
    public final DirtyShoeServerCore core;
    private final Map<UUID, String> dimensions = new HashMap<>();
    private final Set<UUID> pendingJoins = new LinkedHashSet<>();

    // 为指定服务器实例初始化核心状态机与世界持久化存储
    private DirtyShoeServer(MinecraftServer server) {
        this.server = server;
        this.core = new DirtyShoeServerCore(
            this,
            new WorldDirtyStorage(server.getWorldPath(LevelResource.ROOT), this::logWarn)
        );
    }

    // 预构建各 DirtyPermission 对应的 Fabric 26.x 权限 Identifier 映射表
    private static EnumMap<DirtyPermission, Identifier> createPermissionIds() {
        EnumMap<DirtyPermission, Identifier> map = new EnumMap<>(DirtyPermission.class);

        for (DirtyPermission perm : DirtyPermission.values()) {
            map.put(perm, Identifier.fromNamespaceAndPath("dirtyshoe", perm.id));
        }
        return map;
    }

    // 反射探测可选的 Fabric Permission API v1 权限查询方法，未安装对应组件时返回 null
    private static Method resolveCheckPermissionV1() {
        try {
            return Class.forName("net.fabricmc.fabric.api.permission.v1.PermissionContextOwner")
                .getMethod("checkPermission", Identifier.class);
        } catch (Throwable ignored) {
            return null;
        }
    }

    // 安全构造资源 Identifier，解析异常时返回 null
    private static Identifier tryId(String namespace, String path) {
        try {
            return Identifier.fromNamespaceAndPath(namespace, path);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    // 获取指定服务器对应的服务端适配器实例
    public static DirtyShoeServer get(MinecraftServer server) {
        return INSTANCES.get(server);
    }

    // 在服务器启动时注册服务端适配器
    public static void start(MinecraftServer server) {
        INSTANCES.put(server, new DirtyShoeServer(server));
    }

    // 在服务器停止时全量保存世界脏污数据并释放引用
    public static void stop(MinecraftServer server) {
        DirtyShoeServer adapter = INSTANCES.remove(server);

        if (adapter != null) {
            adapter.core.saveAll();
            adapter.dimensions.clear();
            adapter.pendingJoins.clear();
        }
    }

    // 记录待握手玩家：Fabric JOIN 事件可能早于 PlayerList 索引完成，推迟到 tick 末尾再发握手包
    public void join(ServerPlayer player) {
        pendingJoins.add(player.getUUID());
    }

    // 玩家离场时移除待握手与维度缓存并委托核心落盘
    public void leave(ServerPlayer player) {
        UUID uuid = player.getUUID();

        pendingJoins.remove(uuid);
        dimensions.remove(uuid);
        core.onPlayerLeave(uuid);
    }

    // 处理客户端上行包，拦截死亡期间迟到的状态同步包以防复活旧脏污
    public void onPayload(ServerPlayer player, byte[] data) {
        if (player.isDeadOrDying() && data.length > 0 && (data[0] & 255) == DirtyShoeProtocol.Opcode.SYNC_SELF) return;
        core.onPayload(player.getUUID(), data);
    }

    // 处理玩家死亡重生，刷新护甲 ID 并通知核心下发干净状态快照
    public void respawn(ServerPlayer player) {
        UUID uuid = player.getUUID();

        if (!isRealPlayer(uuid) || !core.isAuthenticated(uuid)) return;
        ensureIds();
        core.onPlayerRespawn(uuid);
    }

    // 每服务端 tick 分配护甲唯一 ID、冲刷延迟握手队列、检测维度变化并推进核心状态机
    public void tick() {
        String dimension;
        String old;

        ensureIds();
        if (!pendingJoins.isEmpty()) {
            for (UUID uuid : pendingJoins) {
                if (!isRealPlayer(uuid)) continue;
                dimensions.put(uuid, getDimensionKey(uuid));
                core.onPlayerJoin(uuid);
            }
            pendingJoins.clear();
        }
        for (UUID uuid : getOnlinePlayers()) {
            dimension = getDimensionKey(uuid);
            old = dimensions.put(uuid, dimension);
            if (old != null && !old.equals(dimension)) core.onDimensionChanged(uuid);
        }
        core.tick();
    }

    // 判断物品堆是否为带有装备模型资源的靴子或护腿
    public static boolean eligible(ItemStack stack) {
        Equippable eq;

        if (stack == null || stack.isEmpty()) return false;
        eq = stack.get(DataComponents.EQUIPPABLE);
        return eq != null && eq.assetId().isPresent() && (eq.slot() == EquipmentSlot.FEET || eq.slot() == EquipmentSlot.LEGS);
    }

    // 读取并弱缓存物品自定义数据组件中的护甲唯一 ID
    public static String armorId(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);

        if (data == null) return "";
        return ARMOR_ID_CACHE.computeIfAbsent(data, d -> d.copyTag().getStringOr(Const.ARMOR_ID_KEY, ""));
    }

    // 遍历在线真人玩家的穿戴栏、背包与光标，确保所有护甲具备全局唯一的 dirtyshoe_id
    private void ensureIds() {
        boolean changed;
        Set<String> ids = new HashSet<>();
        Set<ItemStack> visited = Collections.newSetFromMap(new IdentityHashMap<>());

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!isRealPlayer(player.getUUID())) continue;
            changed = false;
            // 优先扫描已穿戴槽位，防止同一物品实例在背包视图中被误判为重复副本
            for (EquipmentSlot slot : Const.ARMOR_SLOTS) {
                changed |= ensureId(player.getItemBySlot(slot), ids, visited);
            }
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                changed |= ensureId(player.getInventory().getItem(i), ids, visited);
            }
            changed |= ensureId(player.containerMenu.getCarried(), ids, visited);
            if (changed) {
                player.getInventory().setChanged();
                player.containerMenu.broadcastChanges();
            }
        }
    }

    // 为缺失或重复 ID 的护甲生成全新 UUID 并更新弱缓存
    private static boolean ensureId(ItemStack stack, Set<String> ids, Set<ItemStack> visited) {
        String id;
        String fresh;
        CustomData updated;

        if (!eligible(stack) || !visited.add(stack)) return false;
        id = armorId(stack);
        if (!id.isEmpty() && ids.add(id)) return false;
        fresh = UUID.randomUUID().toString();
        ids.add(fresh);
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putString(Const.ARMOR_ID_KEY, fresh));
        updated = stack.get(DataComponents.CUSTOM_DATA);
        if (updated != null) ARMOR_ID_CACHE.put(updated, fresh);
        return true;
    }

    // 按 UUID 查找当前在线的服务端玩家实体
    private ServerPlayer player(UUID uuid) {
        return server.getPlayerList().getPlayer(uuid);
    }

    // 判断目标是否为活跃的真实玩家连接（排除假人实体）
    @Override
    public boolean isRealPlayer(UUID uuid) {
        ServerPlayer p = player(uuid);

        return p != null
            && p.connection != null
            && p.connection.isAcceptingMessages()
            && p.connection.getRemoteAddress() != null
            && !p.getClass().getSimpleName().toLowerCase(Locale.ROOT).contains("fake");
    }

    // 判断当前服务器是否处于多人联机环境
    @Override
    public boolean isMultiplayer() {
        return server.isDedicatedServer() || server.isPublished();
    }

    // 判断玩家是否为单人房主或具备管理员命令权限
    @Override
    public boolean hasOpPermission(UUID uuid) {
        ServerPlayer p = player(uuid);

        return p != null && (server.isSingleplayerOwner(p.nameAndId()) || p.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER));
    }

    // 按管理员、Fabric Permission API v1、通用外部权限桥接与默认策略的顺序裁决指令权限
    @Override
    public boolean hasPermission(UUID uuid, DirtyPermission perm) {
        Boolean ext;
        Identifier id;
        ServerPlayer p;

        if (perm == null) return false;
        if (hasOpPermission(uuid)) return true;
        p = player(uuid);
        if (p == null) return false;
        if (CHECK_PERMISSION_V1 != null) {
            try {
                id = PERMISSION_IDS.get(perm);
                if (id != null && CHECK_PERMISSION_V1.invoke(p, id) instanceof TriState ts && ts != TriState.DEFAULT) {
                    return ts.get();
                }
                if (WILDCARD_PERMISSION != null
                        && CHECK_PERMISSION_V1.invoke(p, WILDCARD_PERMISSION) instanceof TriState wc
                        && wc != TriState.DEFAULT) {
                    return wc.get();
                }
            } catch (Throwable ignored) {}
        }
        ext = PermissionBridge.queryExternal(uuid, p, perm);
        return ext != null ? ext : perm.defaultAllowInMultiplayer;
    }

    // 检查能否向指定真人玩家发送 DirtyShoe 网络包
    @Override
    public boolean canSend(UUID uuid) {
        ServerPlayer p = player(uuid);

        return isRealPlayer(uuid) && ServerPlayNetworking.canSend(p, DirtyShoePayload.TYPE);
    }

    // 以指定提示断开未装模组或协议不匹配玩家的连接
    @Override
    public void disconnectPlayer(UUID uuid, String reason) {
        ServerPlayer p = player(uuid);

        if (isRealPlayer(uuid)) p.connection.disconnect(Component.literal(reason));
    }

    // 发送编码后的协议字节给玩家；若通道不可用抛出异常，确保核心不会误标护甲已水合
    @Override
    public void sendToPlayer(UUID uuid, byte[] payload) {
        ServerPlayer p = player(uuid);

        if (!isRealPlayer(uuid) || !ServerPlayNetworking.canSend(p, DirtyShoePayload.TYPE)) {
            throw new IllegalStateException("DirtyShoe channel is not available for " + uuid);
        }
        ServerPlayNetworking.send(p, new DirtyShoePayload(payload));
    }

    // 收集当前全部在线真人玩家的 UUID 列表
    @Override
    public Collection<UUID> getOnlinePlayers() {
        List<UUID> result = new ArrayList<>();

        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (isRealPlayer(p.getUUID())) result.add(p.getUUID());
        }
        return result;
    }

    // 获取玩家当前所在维度的注册名字符串
    @Override
    public String getDimensionKey(UUID uuid) {
        ServerPlayer p = player(uuid);

        return p == null ? null : p.level().dimension().identifier().toString();
    }

    // 获取玩家当前三维世界坐标数组
    @Override
    public double[] getPlayerPos(UUID uuid) {
        ServerPlayer p = player(uuid);

        return p == null ? null : new double[]{p.getX(), p.getY(), p.getZ()};
    }

    // 获取玩家当前穿戴的靴子与护腿 ID 数组
    @Override
    public String[] getEquippedArmorIds(UUID uuid) {
        String id;
        String[] result = new String[2];
        ServerPlayer p = player(uuid);
        ItemStack stack;

        if (p == null) return result;
        for (int i = 0; i < Const.ARMOR_SLOTS.length; i++) {
            stack = p.getItemBySlot(Const.ARMOR_SLOTS[i]);
            id = eligible(stack) ? armorId(stack) : "";
            result[i] = id.isEmpty() ? null : id;
        }
        return result;
    }

    // 输出服务端普通日志
    @Override
    public void logInfo(String message) {
        LOG.info(message);
    }

    // 输出服务端警告与异常日志
    @Override
    public void logWarn(String message, Throwable error) {
        LOG.warn(message, error);
    }
}
