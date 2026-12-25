package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.PermissionBridge;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import io.github.bingkkni.dirtyshoe.network.DirtyShoeNetwork;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.server.permission.PermissionAPI;
import net.minecraftforge.server.permission.events.PermissionGatherEvent;
import net.minecraftforge.server.permission.nodes.PermissionNode;
import net.minecraftforge.server.permission.nodes.PermissionTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Forge 1.20.1 服务端适配器，严格运行于服务端主线程且不引用客户端类
public final class DirtyShoeServer implements DirtyShoeServerCore.ServerBridge {
    // 护甲 NBT 标识键与追踪装备槽位常量
    public static final class Const {
        public static final String ARMOR_ID_KEY = "dirtyshoe_id"; // 写入物品根 NBT 的护甲唯一 ID 键名
        public static final EquipmentSlot[] EQUIPPED_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 需要追踪脏污的脚部与腿部槽位

        private Const() {}
    }

    private static final Logger LOG = LoggerFactory.getLogger("DirtyShoe/Server"); // 服务端日志
    private static final Map<MinecraftServer, DirtyShoeServer> INSTANCES = new IdentityHashMap<>(); // 各运行中服务端的适配器
    private static final EnumMap<DirtyPermission, PermissionNode<Boolean>> PERMISSION_NODES = createPermissionNodes(); // 权限节点查表

    private final MinecraftServer server;
    public final DirtyShoeServerCore core;
    private final Map<UUID, String> dimensions = new HashMap<>();
    private final Set<String> seenIds = new HashSet<>();
    private final Set<ItemStack> visitedStacks = Collections.newSetFromMap(new IdentityHashMap<>());

    // 绑定服务器实例并初始化核心状态机与世界持久化存储
    private DirtyShoeServer(MinecraftServer server) {
        this.server = server;
        this.core = new DirtyShoeServerCore(
            this,
            new WorldDirtyStorage(server.getWorldPath(LevelResource.ROOT), this::logWarn)
        );
    }

    // 为全部 DirtyPermission 枚举项构造 Forge 权限节点与默认回退裁决器
    private static EnumMap<DirtyPermission, PermissionNode<Boolean>> createPermissionNodes() {
        EnumMap<DirtyPermission, PermissionNode<Boolean>> map = new EnumMap<>(DirtyPermission.class);

        for (DirtyPermission perm : DirtyPermission.values()) {
            map.put(perm, new PermissionNode<>(
                "dirtyshoe",
                perm.id,
                PermissionTypes.BOOLEAN,
                (player, uuid, ctx) -> perm.defaultAllowInMultiplayer
                    || (player != null && (player.server.isSingleplayerOwner(player.getGameProfile()) || player.hasPermissions(2)))
            ));
        }
        return map;
    }

    // 向 Forge 全局事件总线注册权限收集、启停存档、连接、死亡重生与服务端 tick 监听
    public static void register(IEventBus bus) {
        bus.addListener((PermissionGatherEvent.Nodes event) -> {
            for (PermissionNode<Boolean> node : PERMISSION_NODES.values()) event.addNodes(node);
        });
        bus.addListener((RegisterCommandsEvent event) ->
            DirtyShoeServerCommands.register(event.getDispatcher(), event.getCommandSelection()));
        bus.addListener((ServerStartingEvent event) -> start(event.getServer()));
        bus.addListener((ServerStoppingEvent event) -> stop(event.getServer()));
        bus.addListener((LevelEvent.Save event) -> {
            DirtyShoeServer adapter;

            if (event.getLevel() instanceof ServerLevel level && level.dimension() == Level.OVERWORLD) {
                adapter = get(level.getServer());
                if (adapter != null) adapter.core.saveDirty();
            }
        });
        bus.addListener((PlayerEvent.PlayerLoggedInEvent event) -> {
            DirtyShoeServer adapter;

            if (event.getEntity() instanceof ServerPlayer player) {
                adapter = get(player.level().getServer());
                if (adapter != null) adapter.join(player);
            }
        });
        bus.addListener((PlayerEvent.PlayerLoggedOutEvent event) -> {
            DirtyShoeServer adapter;

            if (event.getEntity() instanceof ServerPlayer player && !(player instanceof FakePlayer)) {
                adapter = get(player.level().getServer());
                if (adapter != null) adapter.leave(player);
            }
        });
        bus.addListener((PlayerEvent.PlayerRespawnEvent event) -> {
            DirtyShoeServer adapter;

            // 仅处理死亡重生，跳过通关末地传送门返回
            if (!event.isEndConquered() && event.getEntity() instanceof ServerPlayer player) {
                adapter = get(player.level().getServer());
                if (adapter != null) adapter.respawn(player);
            }
        });
        bus.addListener((PlayerEvent.PlayerChangedDimensionEvent event) -> {
            DirtyShoeServer adapter;

            if (event.getEntity() instanceof ServerPlayer player) {
                adapter = get(player.level().getServer());
                if (adapter != null && adapter.isRealPlayer(player.getUUID())) {
                    adapter.core.onDimensionChanged(player.getUUID());
                }
            }
        });
        bus.addListener(EventPriority.LOWEST, (LivingDeathEvent event) -> {
            DirtyShoeServer adapter;

            if (event.isCanceled()) return;
            if (event.getEntity() instanceof ServerPlayer player) {
                adapter = get(player.level().getServer());
                if (adapter != null && adapter.isRealPlayer(player.getUUID())) {
                    adapter.core.onPlayerDeath(player.getUUID());
                }
            }
        });
        bus.addListener((TickEvent.ServerTickEvent event) -> {
            DirtyShoeServer adapter;

            if (event.phase == TickEvent.Phase.END) {
                adapter = get(event.getServer());
                if (adapter != null) adapter.tick();
            }
        });
    }

    // 获取指定服务器对应的服务端适配器实例
    public static DirtyShoeServer get(MinecraftServer server) {
        return INSTANCES.get(server);
    }

    // 服务器启动时创建并注册服务端适配器
    public static void start(MinecraftServer server) {
        INSTANCES.put(server, new DirtyShoeServer(server));
    }

    // 服务器停止时全量保存数据并释放实例引用
    public static void stop(MinecraftServer server) {
        DirtyShoeServer adapter = INSTANCES.remove(server);

        if (adapter != null) {
            adapter.core.saveAll();
            adapter.dimensions.clear();
        }
    }

    // 玩家登入时确保穿戴护甲具备 ID、记录维度并启动协议握手
    public void join(ServerPlayer player) {
        UUID uuid = player.getUUID();

        if (!isRealPlayer(uuid)) return;
        ensureIds();
        dimensions.put(uuid, getDimensionKey(uuid));
        core.onPlayerJoin(uuid);
    }

    // 玩家登出时清除维度缓存并通知核心落盘离场
    public void leave(ServerPlayer player) {
        UUID uuid = player.getUUID();

        dimensions.remove(uuid);
        core.onPlayerLeave(uuid);
    }

    // 处理客户端上行包，丢弃死亡期间迟到的状态同步包以防复活旧脏污
    public void onPayload(ServerPlayer player, byte[] data) {
        if (player.isDeadOrDying() && data.length > 0 && (data[0] & 255) == DirtyShoeProtocol.Opcode.SYNC_SELF) return;
        core.onPayload(player.getUUID(), data);
    }

    // 玩家死亡重生后刷新护甲 ID 并通知核心下发干净状态快照
    public void respawn(ServerPlayer player) {
        UUID uuid = player.getUUID();

        if (!isRealPlayer(uuid) || !core.isAuthenticated(uuid)) return;
        ensureIds();
        core.onPlayerRespawn(uuid);
    }

    // 每服务端 tick 维护穿戴护甲唯一 ID、检测维度变化并推进核心状态机
    public void tick() {
        String dimension;
        String old;

        ensureIds();
        for (UUID uuid : getOnlinePlayers()) {
            dimension = getDimensionKey(uuid);
            old = dimensions.put(uuid, dimension);
            if (old != null && !old.equals(dimension)) core.onDimensionChanged(uuid);
        }
        core.tick();
    }

    // 判断物品堆是否为靴子或护腿类型的护甲物品
    public static boolean eligible(ItemStack stack) {
        return stack != null
            && !stack.isEmpty()
            && stack.getItem() instanceof ArmorItem armor
            && (armor.getEquipmentSlot() == EquipmentSlot.FEET || armor.getEquipmentSlot() == EquipmentSlot.LEGS);
    }

    // 判断物品堆是否严格匹配目标脚部或腿部槽位
    private static boolean eligibleForSlot(ItemStack stack, EquipmentSlot slot) {
        return stack != null
            && !stack.isEmpty()
            && stack.getItem() instanceof ArmorItem armor
            && armor.getEquipmentSlot() == slot;
    }

    // 从物品根 NBT 读取服务端写入的护甲唯一 ID
    public static String armorId(ItemStack stack) {
        CompoundTag tag = stack.getTag();

        return tag == null ? "" : tag.getString(Const.ARMOR_ID_KEY);
    }

    // 两阶段维护护甲 ID：第一阶段仅给穿戴中的靴子/护腿赋 ID，第二阶段仅给背包中已有 ID 的重复副本去重，避免污染未穿戴干净护甲的 NBT
    private void ensureIds() {
        boolean changed;
        boolean[] playerChanged = null;
        ServerPlayer player;
        ItemStack stack;
        List<ServerPlayer> players = server.getPlayerList().getPlayers();

        if (players.isEmpty()) return;
        seenIds.clear();
        visitedStacks.clear();
        // 第一阶段：穿戴槽位优先占位并补发缺失 ID
        for (int pIdx = 0; pIdx < players.size(); pIdx++) {
            player = players.get(pIdx);
            if (!isRealPlayer(player.getUUID())) continue;
            for (EquipmentSlot slot : Const.EQUIPPED_SLOTS) {
                stack = player.getItemBySlot(slot);
                if (eligibleForSlot(stack, slot) && ensureEquippedId(stack, seenIds, visitedStacks)) {
                    if (playerChanged == null) playerChanged = new boolean[players.size()];
                    playerChanged[pIdx] = true;
                }
            }
        }
        // 第二阶段：背包与光标中的物品仅在已存在重复 ID 时重新分配，绝不给从未穿过的干净护甲写 NBT
        for (int pIdx = 0; pIdx < players.size(); pIdx++) {
            player = players.get(pIdx);
            if (!isRealPlayer(player.getUUID())) continue;
            changed = playerChanged != null && playerChanged[pIdx];
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                changed |= deduplicateExistingId(player.getInventory().getItem(i), seenIds, visitedStacks);
            }
            changed |= deduplicateExistingId(player.containerMenu.getCarried(), seenIds, visitedStacks);
            if (changed) {
                player.getInventory().setChanged();
                player.containerMenu.broadcastChanges();
            }
        }
        seenIds.clear();
        visitedStacks.clear();
    }

    // 为穿戴中的护甲补充缺失或冲突的唯一 ID
    private static boolean ensureEquippedId(ItemStack stack, Set<String> ids, Set<ItemStack> visited) {
        String id;
        String fresh;

        if (!visited.add(stack)) return false;
        id = armorId(stack);
        if (!id.isEmpty() && ids.add(id)) return false;
        fresh = UUID.randomUUID().toString();
        ids.add(fresh);
        stack.getOrCreateTag().putString(Const.ARMOR_ID_KEY, fresh);
        return true;
    }

    // 仅当背包护甲已带有冲突 ID（例如创造模式复制）时为其重分配新 ID
    private static boolean deduplicateExistingId(ItemStack stack, Set<String> ids, Set<ItemStack> visited) {
        String id;
        String fresh;

        if (!eligible(stack)) return false;
        id = armorId(stack);
        if (id.isEmpty() || !visited.add(stack) || ids.add(id)) return false;
        fresh = UUID.randomUUID().toString();
        ids.add(fresh);
        stack.getOrCreateTag().putString(Const.ARMOR_ID_KEY, fresh);
        return true;
    }

    // 按 UUID 查找当前在线的服务端玩家实体
    private ServerPlayer player(UUID uuid) {
        return server.getPlayerList().getPlayer(uuid);
    }

    // 判断目标是否为活跃真人玩家连接（过滤 Forge FakePlayer 与无效连接）
    @Override
    public boolean isRealPlayer(UUID uuid) {
        ServerPlayer p = player(uuid);

        return p != null
            && !(p instanceof FakePlayer)
            && p.connection != null
            && p.connection.connection != null
            && p.connection.connection.isConnected()
            && p.connection.connection.getRemoteAddress() != null
            && !p.getClass().getSimpleName().toLowerCase(Locale.ROOT).contains("fake");
    }

    // 判断当前服务器是否处于多人联机环境
    @Override
    public boolean isMultiplayer() {
        return server.isDedicatedServer() || server.isPublished();
    }

    // 判断玩家是否为单人房主或具备管理员权限等级
    @Override
    public boolean hasOpPermission(UUID uuid) {
        ServerPlayer p = player(uuid);

        return p != null && (server.isSingleplayerOwner(p.getGameProfile()) || p.hasPermissions(2));
    }

    // 按管理员、外部权限桥接、Forge PermissionAPI 与默认策略依次裁决权限
    @Override
    public boolean hasPermission(UUID uuid, DirtyPermission perm) {
        Boolean ext;
        ServerPlayer p;
        PermissionNode<Boolean> node;

        if (perm == null) return false;
        if (hasOpPermission(uuid)) return true;
        p = player(uuid);
        if (p == null) return false;
        ext = PermissionBridge.queryExternal(uuid, p, perm);
        if (ext != null) return ext;
        node = PERMISSION_NODES.get(perm);
        // 1.20.1 Forge 在特定生命周期或混合端可能暂无活跃权限处理器，调用前必须判空
        if (node != null && PermissionAPI.getActivePermissionHandler() != null) {
            return Boolean.TRUE.equals(PermissionAPI.getPermission(p, node));
        }
        return perm.defaultAllowInMultiplayer;
    }

    // 检查能否通过 Forge SimpleChannel 向指定玩家发包
    @Override
    public boolean canSend(UUID uuid) {
        return isRealPlayer(uuid) && DirtyShoeNetwork.available(player(uuid).connection.connection);
    }

    // 以指定提示文案断开玩家连接
    @Override
    public void disconnectPlayer(UUID uuid, String reason) {
        if (isRealPlayer(uuid)) player(uuid).connection.disconnect(Component.literal(reason));
    }

    // 发送编码后的协议字节给玩家；通道不可用时抛出异常避免核心误标护甲已水合
    @Override
    public void sendToPlayer(UUID uuid, byte[] payload) {
        ServerPlayer p = player(uuid);

        if (!isRealPlayer(uuid) || !DirtyShoeNetwork.available(p.connection.connection)) {
            throw new IllegalStateException("DirtyShoe channel is not available for " + uuid);
        }
        DirtyShoeNetwork.sendToPlayer(p, payload);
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

        return p == null ? null : p.level().dimension().location().toString();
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
        for (int i = 0; i < Const.EQUIPPED_SLOTS.length; i++) {
            stack = p.getItemBySlot(Const.EQUIPPED_SLOTS[i]);
            id = eligibleForSlot(stack, Const.EQUIPPED_SLOTS[i]) ? armorId(stack) : "";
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
