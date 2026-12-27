package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.PermissionBridge;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import io.github.bingkkni.dirtyshoe.network.DirtyShoeNetwork;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
import java.nio.file.Path;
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
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.living.LivingDeathEvent;
import net.minecraftforge.event.entity.player.PlayerEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.event.server.ServerStartingEvent;
import net.minecraftforge.event.server.ServerStoppingEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.IEventBus;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.server.permission.PermissionAPI;
import net.minecraftforge.server.permission.events.PermissionGatherEvent;
import net.minecraftforge.server.permission.nodes.PermissionNode;
import net.minecraftforge.server.permission.nodes.PermissionTypes;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Forge 1.20.1 权威服务端适配器，严格隔离客户端类并独立完成环境采样与护甲 ID 生命周期管理
public final class DirtyShoeServer implements DirtyShoeServerCore.ServerBridge {
    // 护甲标签、采样阈值、雨量与方块/群系标签常量
    public static final class Const {
        public static final String ARMOR_ID_KEY = "dirtyshoe_id"; // 写入脏护甲根 NBT 的唯一 ID 键名
        public static final EquipmentSlot[] EQUIPPED_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 参与脏污追踪的穿戴槽位
        public static final int MAX_SCAN_SPAN = 16; // 单轴允许粗扫介质的最大方块跨度
        public static final double JUMP_MIN_DELTA_Y = 0.02; // 判定起跳的最小离地纵向上升量
        public static final double RAIN_NORMAL = 0.75; // 普通降雨环境强度
        public static final double RAIN_THUNDER = 1.0; // 雷暴降雨环境强度
        public static final float WALK_SPEED_SCALE = 4.0f; // 水平步距折算目标摆腿速度系数
        public static final float WALK_SPEED_LERP = 0.4f; // 摆腿速度逐 tick 平滑插值系数

        public static final TagKey<Block> TAG_TRANSPARENT = TagKey.create(Registries.BLOCK, new ResourceLocation("dirtyshoe", "transparent")); // 透明光滑表面标签
        public static final TagKey<Block> TAG_FORGE_GLASS = TagKey.create(Registries.BLOCK, new ResourceLocation("forge", "glass")); // Forge 玻璃方块标签
        public static final TagKey<Block> TAG_FORGE_GLASS_PANES = TagKey.create(Registries.BLOCK, new ResourceLocation("forge", "glass_panes")); // Forge 玻璃板标签
        public static final TagKey<Block> TAG_C_GLASS_BLOCKS = TagKey.create(Registries.BLOCK, new ResourceLocation("c", "glass_blocks")); // 通用玻璃方块标签
        public static final TagKey<Block> TAG_C_GLASS_PANES = TagKey.create(Registries.BLOCK, new ResourceLocation("c", "glass_panes")); // 通用玻璃板标签
        public static final TagKey<Block> TAG_SMOOTH = TagKey.create(Registries.BLOCK, new ResourceLocation("dirtyshoe", "smooth")); // 平滑表面标签
        public static final TagKey<Block> TAG_VERY_DIRTY = TagKey.create(Registries.BLOCK, new ResourceLocation("dirtyshoe", "very_dirty")); // 极易沾灰地面标签
        public static final TagKey<Block> TAG_ROUGH = TagKey.create(Registries.BLOCK, new ResourceLocation("dirtyshoe", "rough")); // 粗糙地面标签

        public static final TagKey<Biome> TAG_FORGE_SWAMPS = TagKey.create(Registries.BIOME, new ResourceLocation("forge", "is_swamp")); // Forge 沼泽群系标签
        public static final TagKey<Biome> TAG_C_SWAMPS = TagKey.create(Registries.BIOME, new ResourceLocation("c", "is_swamp")); // 通用沼泽群系标签
        public static final TagKey<Biome> TAG_DIRTY_WATER = TagKey.create(Registries.BIOME, new ResourceLocation("dirtyshoe", "dirty_water")); // 自定义浑水群系标签

        private Const() {}
    }

    // 记录单个在线玩家上一 tick 位移与推算摆腿相位，用于服务端起跳与双腿运动学投影
    private static final class MotionState {
        boolean initialized;
        boolean wasOnGround = true;
        boolean lastJumping;
        double prevX;
        double prevY;
        double prevZ;
        float walkPos;
        float walkSpeed;
    }

    private static final Logger LOG = LoggerFactory.getLogger("DirtyShoe/Server"); // 服务端日志记录器
    private static final Map<MinecraftServer, DirtyShoeServer> INSTANCES = new IdentityHashMap<>(); // 运行中服务端适配器映射表
    private static final EnumMap<DirtyPermission, PermissionNode<Boolean>> PERMISSION_NODES = createPermissionNodes(); // 权限节点查表

    private final MinecraftServer server;
    private final Path configDir;
    private final DirtyShoeConfig config;
    public final DirtyShoeServerCore core;
    private final Reference2DoubleOpenHashMap<Block> factorCache = new Reference2DoubleOpenHashMap<>();
    private final BlockPos.MutableBlockPos samplePos = new BlockPos.MutableBlockPos();
    private final Map<UUID, String> dimensions = new HashMap<>();
    private final Map<UUID, MotionState> motions = new HashMap<>();
    private final Set<UUID> knownChannels = new HashSet<>();
    private final Set<String> seenIds = new HashSet<>();
    private final Set<ItemStack> visitedStacks = Collections.newSetFromMap(new IdentityHashMap<>());
    private boolean inTick;

    // 绑定服务端实例，加载配置文件并初始化权威核心与世界存储
    private DirtyShoeServer(MinecraftServer server) {
        this.server = server;
        this.configDir = FMLPaths.CONFIGDIR.get();
        this.config = DirtyShoeConfig.load(this.configDir, this::logWarn);
        this.factorCache.defaultReturnValue(Double.NaN);
        this.core = new DirtyShoeServerCore(
            this,
            new WorldDirtyStorage(server.getWorldPath(LevelResource.ROOT), this::logWarn)
        );
    }

    // 为全部权限枚举构造 Forge 权限节点与默认裁决器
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

    // 向 Forge 全局事件总线注册权限、指令、存档、视野跟踪、连接、死亡重生与服务端 tick 监听
    public static void register(IEventBus bus) {
        bus.addListener((PermissionGatherEvent.Nodes event) -> {
            for (PermissionNode<Boolean> node : PERMISSION_NODES.values()) event.addNodes(node);
        });
        bus.addListener((RegisterCommandsEvent event) ->
            DirtyShoeServerCommands.register(event.getDispatcher(), event.getCommandSelection()));
        bus.addListener((ServerStartingEvent event) -> start(event.getServer()));
        bus.addListener((ServerStoppingEvent event) -> stop(event.getServer()));
        bus.addListener((TagsUpdatedEvent event) -> {
            if (event.getUpdateCause() == TagsUpdatedEvent.UpdateCause.SERVER_DATA_LOAD) {
                for (DirtyShoeServer adapter : INSTANCES.values()) adapter.reloadRules();
            }
        });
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

            // 仅处理死亡重生，跳过末地传送门返回
            if (!event.isEndConquered() && event.getEntity() instanceof ServerPlayer player) {
                adapter = get(player.level().getServer());
                if (adapter != null) adapter.respawn(player);
            }
        });
        bus.addListener((PlayerEvent.PlayerChangedDimensionEvent event) -> {
            DirtyShoeServer adapter;
            UUID uuid;

            if (event.getEntity() instanceof ServerPlayer player) {
                adapter = get(player.level().getServer());
                uuid = player.getUUID();
                if (adapter != null && adapter.isRealPlayer(uuid)) {
                    adapter.dimensions.put(uuid, adapter.getDimensionKey(uuid));
                    adapter.motions.remove(uuid);
                    adapter.core.onDimensionChanged(uuid);
                }
            }
        });
        bus.addListener((PlayerEvent.StartTracking event) -> {
            DirtyShoeServer adapter;

            if (event.getEntity() instanceof ServerPlayer viewer && event.getTarget() instanceof ServerPlayer target) {
                adapter = get(viewer.level().getServer());
                if (adapter != null) adapter.core.onStartTracking(viewer.getUUID(), target.getUUID());
            }
        });
        bus.addListener((PlayerEvent.StopTracking event) -> {
            DirtyShoeServer adapter;

            if (event.getEntity() instanceof ServerPlayer viewer && event.getTarget() instanceof ServerPlayer target) {
                adapter = get(viewer.level().getServer());
                if (adapter != null) adapter.core.onStopTracking(viewer.getUUID(), target.getUUID());
            }
        });
        bus.addListener(EventPriority.LOWEST, (LivingDeathEvent event) -> {
            DirtyShoeServer adapter;
            UUID uuid;

            if (event.isCanceled()) return;
            if (event.getEntity() instanceof ServerPlayer player) {
                adapter = get(player.level().getServer());
                uuid = player.getUUID();
                if (adapter != null && adapter.isRealPlayer(uuid)) {
                    adapter.motions.remove(uuid);
                    adapter.core.onPlayerDeath(uuid);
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

    // 获取指定服务器对应的适配器实例
    public static DirtyShoeServer get(MinecraftServer server) {
        return INSTANCES.get(server);
    }

    // 服务器启动时创建并注册适配器
    public static void start(MinecraftServer server) {
        INSTANCES.put(server, new DirtyShoeServer(server));
    }

    // 服务器停止时同步保存全部数据并清空状态缓存
    public static void stop(MinecraftServer server) {
        DirtyShoeServer adapter = INSTANCES.remove(server);

        if (adapter != null) {
            adapter.core.saveAll();
            adapter.dimensions.clear();
            adapter.motions.clear();
            adapter.knownChannels.clear();
            adapter.factorCache.clear();
        }
    }

    // 重载服务端配置文件并清空方块倍率缓存
    private void reloadRules() {
        config.reload(configDir, this::logWarn);
        factorCache.clear();
    }

    // 玩家登入时执行重复 ID 清理、记录维度并创建权威会话
    public void join(ServerPlayer player) {
        UUID uuid = player.getUUID();

        if (!isRealPlayer(uuid)) return;
        deduplicateArmorIds();
        dimensions.put(uuid, getDimensionKey(uuid));
        motions.remove(uuid);
        core.onPlayerJoin(uuid);
    }

    // 玩家登出时清理辅助状态并通知核心同步落盘离场
    public void leave(ServerPlayer player) {
        UUID uuid = player.getUUID();

        dimensions.remove(uuid);
        motions.remove(uuid);
        knownChannels.remove(uuid);
        core.onPlayerLeave(uuid);
    }

    // 接收客户端上行负载，兼容经由代理连接且握手后才确认可用通道的客户端
    public void onPayload(ServerPlayer player, byte[] data) {
        boolean wasKnown;
        UUID uuid = player.getUUID();

        if (!isRealPlayer(uuid)) return;
        wasKnown = knownChannels.contains(uuid);
        if (!wasKnown && data != null && data.length >= DirtyShoeNetwork.Const.MIN_FRAME_BYTES
                && Byte.toUnsignedInt(data[0]) == DirtyShoeProtocol.Opcode.CLIENT_HELLO) {
            knownChannels.add(uuid);
        }
        core.onPayload(uuid, data);
        if (!wasKnown && !core.isAuthenticated(uuid)) {
            knownChannels.remove(uuid);
        }
    }

    // 玩家死亡重生后重置运动学状态并通知核心恢复会话
    public void respawn(ServerPlayer player) {
        UUID uuid = player.getUUID();

        if (!isRealPlayer(uuid)) return;
        deduplicateArmorIds();
        motions.remove(uuid);
        core.onPlayerRespawn(uuid);
    }

    // 每服务端 tick 执行已有护甲 ID 去重、维度变更检测与核心权威步进
    public void tick() {
        String dimension;
        String old;

        inTick = true;
        try {
            deduplicateArmorIds();
            for (UUID uuid : getOnlinePlayers()) {
                dimension = getDimensionKey(uuid);
                old = dimensions.put(uuid, dimension);
                if (old != null && !old.equals(dimension)) {
                    motions.remove(uuid);
                    core.onDimensionChanged(uuid);
                }
            }
            core.tick();
        } finally {
            inTick = false;
        }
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

    // 从物品根 NBT 读取护甲唯一 ID
    public static String armorId(ItemStack stack) {
        CompoundTag tag = stack.getTag();

        return tag == null ? "" : tag.getString(Const.ARMOR_ID_KEY);
    }

    // 从物品移除护甲唯一 ID，若 NBT 变空则彻底置空还原为纯净物品
    private static boolean removeArmorId(ItemStack stack) {
        CompoundTag tag = stack.getTag();

        if (tag == null || !tag.contains(Const.ARMOR_ID_KEY)) return false;
        tag.remove(Const.ARMOR_ID_KEY);
        if (tag.isEmpty()) stack.setTag(null);
        return true;
    }

    // 仅扫描已存在的非空 dirtyshoe_id 执行冲突去重，绝不给干净护甲预写 NBT
    private void deduplicateArmorIds() {
        boolean changed;
        boolean[] playerChanged = null;
        String id;
        String fresh;
        ServerPlayer player;
        ItemStack stack;
        List<ServerPlayer> players = server.getPlayerList().getPlayers();

        if (players.isEmpty()) return;
        seenIds.clear();
        visitedStacks.clear();
        // 穿戴槽位原件优先保留已有 ID，发生撞号时重发新 ID 给后续穿戴件
        for (int pIdx = 0; pIdx < players.size(); pIdx++) {
            player = players.get(pIdx);
            if (!isRealPlayer(player.getUUID())) continue;
            for (EquipmentSlot slot : Const.EQUIPPED_SLOTS) {
                stack = player.getItemBySlot(slot);
                if (!eligibleForSlot(stack, slot)) continue;
                id = armorId(stack);
                if (id.isEmpty() || !visitedStacks.add(stack) || seenIds.add(id)) continue;
                fresh = UUID.randomUUID().toString();
                seenIds.add(fresh);
                stack.getOrCreateTag().putString(Const.ARMOR_ID_KEY, fresh);
                if (playerChanged == null) playerChanged = new boolean[players.size()];
                playerChanged[pIdx] = true;
            }
        }
        // 背包与鼠标光标中的重复复制品直接剥离 ID 标签
        for (int pIdx = 0; pIdx < players.size(); pIdx++) {
            player = players.get(pIdx);
            if (!isRealPlayer(player.getUUID())) continue;
            changed = playerChanged != null && playerChanged[pIdx];
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                changed |= stripDuplicateId(player.getInventory().getItem(i));
            }
            changed |= stripDuplicateId(player.containerMenu.getCarried());
            if (changed) {
                player.getInventory().setChanged();
                player.containerMenu.broadcastChanges();
            }
        }
        seenIds.clear();
        visitedStacks.clear();
    }

    // 剥离背包或鼠标光标中与其他物品冲突的重复护甲 ID
    private boolean stripDuplicateId(ItemStack stack) {
        String id;

        if (!eligible(stack)) return false;
        id = armorId(stack);
        if (id.isEmpty() || !visitedStacks.add(stack) || seenIds.add(id)) return false;
        return removeArmorId(stack);
    }

    // 按 UUID 获取在线服务端玩家实例
    private ServerPlayer player(UUID uuid) {
        return server.getPlayerList().getPlayer(uuid);
    }

    // 判断目标是否为活跃真人玩家连接（过滤假人与无效连接）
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

    // 判断当前是否为多人联机环境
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

    // 按管理员、外部权限桥接、Forge 权限 API 与默认策略裁决权限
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
        // 混合端或特殊生命周期可能无活跃权限处理器，调用前判空
        if (node != null && PermissionAPI.getActivePermissionHandler() != null) {
            return Boolean.TRUE.equals(PermissionAPI.getPermission(p, node));
        }
        return perm.defaultAllowInMultiplayer;
    }

    // 检查是否可通过 Forge 通道或已收过握手包的代理连接向目标发送数据
    @Override
    public boolean canSend(UUID uuid) {
        ServerPlayer p = player(uuid);

        if (!isRealPlayer(uuid)) return false;
        return DirtyShoeNetwork.available(p.connection.connection) || knownChannels.contains(uuid);
    }

    // 以指定原因断开目标玩家连接
    @Override
    public void disconnectPlayer(UUID uuid, String reason) {
        if (isRealPlayer(uuid)) player(uuid).connection.disconnect(Component.literal(reason));
    }

    // 向目标玩家发送编码后的协议裸字节负载
    @Override
    public void sendToPlayer(UUID uuid, byte[] payload) {
        ServerPlayer p = player(uuid);

        if (!canSend(uuid)) {
            throw new IllegalStateException("DirtyShoe channel is not available for " + uuid);
        }
        DirtyShoeNetwork.sendToPlayer(p, payload);
    }

    // 向指定玩家发送解析后的彩色系统聊天消息
    @Override
    public void sendChatMessage(UUID uuid, String legacyText) {
        ServerPlayer p = player(uuid);

        if (p != null) p.sendSystemMessage(DirtyShoeServerCommands.legacy(legacyText));
    }

    // 获取玩家客户端语言代码，缺失时回退默认英文
    @Override
    public String getPlayerLocale(UUID uuid) {
        String lang;
        ServerPlayer p = player(uuid);

        if (p == null) return ServerI18n.Const.FALLBACK_LOCALE;
        lang = p.getLanguage();
        return lang == null || lang.isBlank() ? ServerI18n.Const.FALLBACK_LOCALE : lang;
    }

    // 返回服务端当前生效的配置实例
    @Override
    public DirtyShoeConfig getConfig() {
        return config;
    }

    // 收集当前全部在线真人玩家 UUID
    @Override
    public Collection<UUID> getOnlinePlayers() {
        List<UUID> result = new ArrayList<>();

        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (isRealPlayer(p.getUUID())) result.add(p.getUUID());
        }
        return result;
    }

    // 获取玩家当前所在维度注册名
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

    // 读取玩家穿戴靴子与护腿的现有脏污 ID（干净无标签返回 null）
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

    // 当穿戴护甲首次沾灰时懒分配并写入唯一 ID 标签，同步更新背包
    @Override
    public String assignArmorId(UUID uuid, int slot) {
        String existing;
        String fresh;
        EquipmentSlot eqSlot;
        ServerPlayer p = player(uuid);
        ItemStack stack;

        if (p == null || (slot != DirtyShoeServerCore.Slot.BOOTS && slot != DirtyShoeServerCore.Slot.LEGGINGS)) {
            return null;
        }
        eqSlot = slot == DirtyShoeServerCore.Slot.BOOTS ? EquipmentSlot.FEET : EquipmentSlot.LEGS;
        stack = p.getItemBySlot(eqSlot);
        if (!eligibleForSlot(stack, eqSlot)) return null;
        existing = armorId(stack);
        if (!existing.isEmpty()) return existing;
        fresh = UUID.randomUUID().toString();
        stack.getOrCreateTag().putString(Const.ARMOR_ID_KEY, fresh);
        p.getInventory().setChanged();
        p.containerMenu.broadcastChanges();
        return fresh;
    }

    // 当穿戴护甲洗净时清除唯一 ID 标签并同步更新背包
    @Override
    public void clearArmorId(UUID uuid, int slot) {
        EquipmentSlot eqSlot;
        ServerPlayer p = player(uuid);
        ItemStack stack;

        if (p == null || (slot != DirtyShoeServerCore.Slot.BOOTS && slot != DirtyShoeServerCore.Slot.LEGGINGS)) {
            return;
        }
        eqSlot = slot == DirtyShoeServerCore.Slot.BOOTS ? EquipmentSlot.FEET : EquipmentSlot.LEGS;
        stack = p.getItemBySlot(eqSlot);
        if (stack != null && !stack.isEmpty() && removeArmorId(stack)) {
            p.getInventory().setChanged();
            p.containerMenu.broadcastChanges();
        }
    }

    // 采样指定玩家本 tick 的完整环境、地表倍率、运动状态与介质查询回调
    @Override
    public DirtyShoeServerCore.PlayerTickInput samplePlayer(UUID uuid) {
        float targetSpeed;
        double x;
        double y;
        double z;
        double dx;
        double dy;
        double dz;
        double horizontal;
        double groundFactor;
        double rain;
        double dimensionFactor;
        boolean onGround;
        boolean jumping;
        boolean canMove;
        boolean checkFluid;
        boolean checkSnow;
        boolean hasBoots;
        boolean hasLeggings;
        ServerPlayer p = player(uuid);
        ServerLevel level;
        MotionState motion;
        BlockState groundState;
        AABB box;
        LegKinematics.BlockLookup lookup;

        if (p == null || !isRealPlayer(uuid)) return null;
        level = p.serverLevel();
        x = p.getX();
        y = p.getY();
        z = p.getZ();
        onGround = p.onGround();
        motion = motions.computeIfAbsent(uuid, ignored -> new MotionState());
        if (inTick) {
            if (motion.initialized) {
                dx = x - motion.prevX;
                dy = y - motion.prevY;
                dz = z - motion.prevZ;
                if (dx * dx + dy * dy + dz * dz > PlayerSimulation.Const.TELEPORT_DIST_SQ) {
                    horizontal = 0.0;
                    motion.walkSpeed = 0.0f;
                    jumping = false;
                } else {
                    horizontal = Math.hypot(dx, dz);
                    // 仅在地面离地且存在明显上升位移的非攀爬/飞行/骑乘帧判定起跳
                    jumping = motion.wasOnGround && !onGround && y > motion.prevY + Const.JUMP_MIN_DELTA_Y
                        && !p.isInWater() && !p.isInLava() && !p.onClimbable()
                        && !p.getAbilities().flying && !p.isPassenger();
                }
                // 按水平位移平滑推算步行摆腿速度与相位
                targetSpeed = Math.min(1.0f, (float) (horizontal * Const.WALK_SPEED_SCALE));
                motion.walkSpeed += (targetSpeed - motion.walkSpeed) * Const.WALK_SPEED_LERP;
                motion.walkPos += motion.walkSpeed;
            } else {
                jumping = false;
                motion.initialized = true;
            }
            motion.prevX = x;
            motion.prevY = y;
            motion.prevZ = z;
            motion.wasOnGround = onGround;
            motion.lastJumping = jumping;
        } else {
            jumping = motion.lastJumping;
        }
        // 优先采样脚底所在格中的地毯或薄雪等非液体方块，否则回退 getOnPos
        groundState = level.getBlockState(p.blockPosition());
        if (groundState.isAir() || !groundState.getFluidState().isEmpty()) {
            groundState = level.getBlockState(p.getOnPos());
        }
        groundFactor = groundFactor(groundState);
        box = p.getBoundingBox();
        samplePos.set(Mth.floor(x), Mth.floor(box.maxY), Mth.floor(z));
        rain = level.isRainingAt(samplePos) ? (level.isThundering() ? Const.RAIN_THUNDER : Const.RAIN_NORMAL) : 0.0;
        dimensionFactor = PlayerSimulation.dimensionFactor(level.dimension().location().toString());
        canMove = !p.isPassenger() && !p.getAbilities().flying && !p.isFallFlying()
            && !p.isSpectator() && !p.isSleeping();
        checkFluid = p.isInWater() || p.isInLava() || hasWaterCauldronNearby(level, box);
        checkSnow = !p.isSpectator() && (p.isInPowderSnow || hasSnowNearby(level, box));
        hasBoots = eligibleForSlot(p.getItemBySlot(EquipmentSlot.FEET), EquipmentSlot.FEET);
        hasLeggings = eligibleForSlot(p.getItemBySlot(EquipmentSlot.LEGS), EquipmentSlot.LEGS);
        lookup = (checkFluid || checkSnow) ? (bx, by, bz, out) -> fillMediumCell(level, bx, by, bz, out) : null;
        return new DirtyShoeServerCore.PlayerTickInput(
            x, y, z,
            p.yBodyRot, p.getXRot(), motion.walkPos, motion.walkSpeed,
            onGround, jumping, p.isSprinting(), p.isSwimming(), p.isCrouching(),
            p.isSpectator(), canMove, p.isDeadOrDying(),
            p.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG),
            p.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG),
            p.getSwimAmount(1.0f), 1.0f,
            groundFactor, rain, dimensionFactor,
            checkFluid, checkSnow, hasBoots, hasLeggings, lookup
        );
    }

    // 查询服务端缓存的地表沾灰倍率
    private double groundFactor(BlockState state) {
        double cached;
        double computed;
        Block block = state.getBlock();

        cached = factorCache.getDouble(block);
        if (!Double.isNaN(cached)) return cached;
        computed = computeGroundFactor(state, block);
        factorCache.put(block, computed);
        return computed;
    }

    // 按显式配置、方块标签与内置方块名称规则计算地表倍率
    private double computeGroundFactor(BlockState state, Block block) {
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        Double explicit = config.blocks.get(id);

        if (explicit != null && Double.isFinite(explicit)) return SurfaceRules.clampFactor(explicit);
        if (state.is(Const.TAG_TRANSPARENT) || state.is(Const.TAG_FORGE_GLASS) || state.is(Const.TAG_FORGE_GLASS_PANES)
                || state.is(Const.TAG_C_GLASS_BLOCKS) || state.is(Const.TAG_C_GLASS_PANES)) {
            return SurfaceRules.Const.FACTOR_GLASS_ICE;
        }
        if (state.is(Const.TAG_SMOOTH)) return SurfaceRules.Const.FACTOR_SMOOTH;
        if (state.is(Const.TAG_VERY_DIRTY)) return SurfaceRules.Const.FACTOR_MUD;
        if (state.is(Const.TAG_ROUGH)) return SurfaceRules.Const.FACTOR_ROUGH;
        return SurfaceRules.factorByBlockName(id);
    }

    // 拦截极端坐标与超大包围盒，防止粗扫循环溢出
    private static boolean bounded(double low, double high) {
        return low > Integer.MIN_VALUE + 1.0 && high < Integer.MAX_VALUE - 1.0
            && high >= low && high - low <= Const.MAX_SCAN_SPAN;
    }

    // 粗扫玩家包围盒附近是否存在积雪或细雪
    private boolean hasSnowNearby(ServerLevel level, AABB box) {
        int minX;
        int maxX;
        int minY;
        int maxY;
        int minZ;
        int maxZ;
        BlockState state;

        if (!bounded(box.minX, box.maxX) || !bounded(box.minY, box.maxY) || !bounded(box.minZ, box.maxZ)) return false;
        minX = Mth.floor(box.minX - 0.15);
        maxX = Mth.floor(box.maxX + 0.15);
        minY = Mth.floor(box.minY - 0.05);
        maxY = Mth.floor(box.maxY);
        minZ = Mth.floor(box.minZ - 0.15);
        maxZ = Mth.floor(box.maxZ + 0.15);
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    state = level.getBlockState(samplePos.set(x, y, z));
                    if (state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW)) return true;
                }
            }
        }
        return false;
    }

    // 粗扫玩家包围盒附近是否存在装水炼药锅
    private boolean hasWaterCauldronNearby(ServerLevel level, AABB box) {
        int minX;
        int maxX;
        int minY;
        int maxY;
        int minZ;
        int maxZ;
        BlockState state;

        if (!bounded(box.minX, box.maxX) || !bounded(box.minY, box.maxY) || !bounded(box.minZ, box.maxZ)) return false;
        minX = Mth.floor(box.minX - 0.05);
        maxX = Mth.floor(box.maxX + 0.05);
        minY = Mth.floor(box.minY - 0.05);
        maxY = Mth.floor(box.maxY);
        minZ = Mth.floor(box.minZ - 0.05);
        maxZ = Mth.floor(box.maxZ + 0.05);
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    state = level.getBlockState(samplePos.set(x, y, z));
                    if (state.is(Blocks.WATER_CAULDRON) && state.getValue(LayeredCauldronBlock.LEVEL) > 0) return true;
                }
            }
        }
        return false;
    }

    // 在服务端无客户端依赖环境下读取单格积雪、流体、装水炼药锅与浑水群系信息
    private void fillMediumCell(ServerLevel level, int bx, int by, int bz, LegKinematics.Cell out) {
        int cauldronLevel;
        BlockState state = level.getBlockState(samplePos.set(bx, by, bz));
        FluidState fluid = state.getFluidState();
        Holder<Biome> biome;

        if (state.is(Blocks.POWDER_SNOW)) {
            out.powderSnow = true;
            out.snowTop = by + 1.0;
        } else if (state.is(Blocks.SNOW)) {
            out.snow = true;
            // 按原版雪层档位折算积雪顶面高度
            out.snowTop = by + state.getValue(SnowLayerBlock.LAYERS) / 8.0;
        }
        if (state.is(Blocks.WATER_CAULDRON)) {
            cauldronLevel = state.getValue(LayeredCauldronBlock.LEVEL);
            if (cauldronLevel > 0) {
                out.fluid = LegKinematics.Medium.WATER;
                out.fluidBottom = by + LegKinematics.Const.CAULDRON_BOTTOM;
                out.fluidTop = LegKinematics.cauldronTop(by, cauldronLevel);
                out.fluidInset = LegKinematics.Const.CAULDRON_INSET;
            }
            return;
        }
        if (fluid.isEmpty()) return;
        // 缓存流体在世界坐标中的液面顶部高度
        out.fluidBottom = by;
        out.fluidTop = by + fluid.getHeight(level, samplePos);
        if (fluid.is(FluidTags.LAVA)) {
            out.fluid = LegKinematics.Medium.LAVA;
        } else if (fluid.is(FluidTags.WATER)) {
            biome = level.getBiome(samplePos);
            if (isDirtyBiome(biome)) {
                out.fluid = LegKinematics.Medium.WATER | LegKinematics.Medium.DIRTY_WATER;
                out.waterColor = biome.value().getWaterColor();
            } else {
                out.fluid = LegKinematics.Medium.WATER;
            }
        }
    }

    // 依据群系标签与服务端配置判断水体是否为浑水
    private boolean isDirtyBiome(Holder<Biome> biome) {
        return biome.is(Const.TAG_FORGE_SWAMPS) || biome.is(Const.TAG_C_SWAMPS) || biome.is(Const.TAG_DIRTY_WATER)
            || (!config.dirtyWaterBiomes.isEmpty()
                && biome.unwrapKey().map(k -> config.dirtyWaterBiomes.contains(k.location().toString())).orElse(false));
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
