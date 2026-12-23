package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.PermissionBridge;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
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
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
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

// 1.21.11 共享服务端适配器，全部回调与状态访问严格运行在服务端主线程且不引用客户端类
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

    private final MinecraftServer server;
    private final ServerPlatform platform;
    public final DirtyShoeServerCore core;
    private final Map<UUID, String> dimensions = new HashMap<>();
    private final Set<UUID> pendingJoins = new LinkedHashSet<>();

    // 为指定 MinecraftServer 实例绑定平台桥接与世界持久化存储
    private DirtyShoeServer(MinecraftServer server, ServerPlatform platform) {
        this.server = server;
        this.platform = platform;
        this.core = new DirtyShoeServerCore(
            this,
            new WorldDirtyStorage(server.getWorldPath(LevelResource.ROOT), this::logWarn)
        );
    }

    // 获取指定服务器实例对应的 DirtyShoe 服务端适配器
    public static DirtyShoeServer get(MinecraftServer server) {
        return INSTANCES.get(server);
    }

    // 在服务器启动时注册并初始化服务端适配器
    public static void start(MinecraftServer server, ServerPlatform platform) {
        INSTANCES.put(server, new DirtyShoeServer(server, platform));
    }

    // 在服务器停止时全量保存脏污数据并释放实例引用
    public static void stop(MinecraftServer server) {
        DirtyShoeServer adapter = INSTANCES.remove(server);

        if (adapter != null) {
            adapter.core.saveAll();
            adapter.dimensions.clear();
            adapter.pendingJoins.clear();
        }
    }

    // 处理玩家加入事件，按平台特性决定立即握手或推迟到 tick 执行
    public void join(ServerPlayer player) {
        UUID uuid = player.getUUID();

        // Fabric 的 JOIN 回调可能早于 PlayerList 建立索引，推迟到服务端 tick 末尾再发起握手更安全
        if (platform.deferJoinUntilTick()) {
            pendingJoins.add(uuid);
            return;
        }
        if (!isRealPlayer(uuid)) return;
        ensureIds();
        dimensions.put(uuid, getDimensionKey(uuid));
        core.onPlayerJoin(uuid);
    }

    // 处理玩家离场，清理待握手队列与维度缓存并委托核心落盘
    public void leave(ServerPlayer player) {
        UUID uuid = player.getUUID();

        pendingJoins.remove(uuid);
        dimensions.remove(uuid);
        core.onPlayerLeave(uuid);
    }

    // 处理客户端上行网络包，丢弃死亡期间迟到的状态同步包以防复活旧脏污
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

    // 处理玩家跨维度切换事件，刷新维度记录并触发视野对账
    public void onDimensionChanged(ServerPlayer player) {
        UUID uuid = player.getUUID();

        if (!isRealPlayer(uuid)) return;
        dimensions.put(uuid, getDimensionKey(uuid));
        core.onDimensionChanged(uuid);
    }

    // 每服务端 tick 分配护甲唯一 ID、冲刷延迟握手队列、检测维度变化并驱动核心状态机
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

    // 判断物品堆是否为具备装备模型资源的靴子或护腿
    public static boolean eligible(ItemStack stack) {
        Equippable eq;

        if (stack == null || stack.isEmpty()) return false;
        eq = stack.get(DataComponents.EQUIPPABLE);
        return eq != null && eq.assetId().isPresent() && (eq.slot() == EquipmentSlot.FEET || eq.slot() == EquipmentSlot.LEGS);
    }

    // 从物品自定义数据组件读取缓存的服务端护甲唯一 ID
    public static String armorId(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);

        if (data == null) return "";
        return ARMOR_ID_CACHE.computeIfAbsent(data, d -> d.copyTag().getStringOr(Const.ARMOR_ID_KEY, ""));
    }

    // 遍历在线真人玩家的穿戴栏、背包与光标物品，确保每件护甲拥有全局唯一的 dirtyshoe_id
    private void ensureIds() {
        boolean changed;
        Set<String> ids = new HashSet<>();
        Set<ItemStack> visited = Collections.newSetFromMap(new IdentityHashMap<>());

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (!isRealPlayer(player.getUUID())) continue;
            changed = false;
            // 优先扫描已穿戴槽位，防止同一物品引用在背包列表中被误判为重复副本而重置 ID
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

    // 为单件符合条件的护甲补充缺失或重复的唯一 ID，并回填弱缓存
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

    // 按 UUID 从服务器玩家列表查找在线玩家实体
    private ServerPlayer player(UUID uuid) {
        return server.getPlayerList().getPlayer(uuid);
    }

    // 判断目标是否为活跃的真实玩家连接（排除各模组假人实体）
    @Override
    public boolean isRealPlayer(UUID uuid) {
        ServerPlayer p = player(uuid);

        return p != null
            && !platform.isFakePlayer(p)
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

    // 按管理员、外部权限桥接、平台原生权限与默认策略的优先级裁决指令权限
    @Override
    public boolean hasPermission(UUID uuid, DirtyPermission perm) {
        Boolean external;
        Boolean platformDecision;
        ServerPlayer p;

        if (perm == null) return false;
        if (hasOpPermission(uuid)) return true;
        p = player(uuid);
        if (p == null) return false;
        external = PermissionBridge.queryExternal(uuid, p, perm);
        if (external != null) return external;
        platformDecision = platform.checkPlatformPermission(p, perm);
        return platformDecision != null ? platformDecision : perm.defaultAllowInMultiplayer;
    }

    // 检查能否向指定真人玩家发送 DirtyShoe 网络通道包
    @Override
    public boolean canSend(UUID uuid) {
        ServerPlayer p = player(uuid);

        return isRealPlayer(uuid) && platform.canSend(p);
    }

    // 以指定提示文案断开未装模组或协议不匹配玩家的连接
    @Override
    public void disconnectPlayer(UUID uuid, String reason) {
        ServerPlayer p = player(uuid);

        if (isRealPlayer(uuid)) p.connection.disconnect(Component.literal(reason));
    }

    // 发送编码后的协议字节给玩家；若通道不可用抛出异常，确保核心不会错误标记护甲已水合
    @Override
    public void sendToPlayer(UUID uuid, byte[] payload) {
        ServerPlayer p = player(uuid);

        if (!isRealPlayer(uuid) || !platform.canSend(p)) {
            throw new IllegalStateException("DirtyShoe channel is not available for " + uuid);
        }
        platform.sendToPlayer(p, payload);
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

    // 获取玩家当前穿戴的靴子与护腿 ID 数组（未穿戴或无 ID 的槽位返回 null）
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

    // 输出服务端普通信息日志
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
