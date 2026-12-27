package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.GameAccess;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.PermissionBridge;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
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
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// 1.21 共享权威服务端适配器，严禁引用任何客户端类以保证专用服务端安全加载
public final class DirtyShoeServer implements DirtyShoeServerCore.ServerBridge {
    // 护甲唯一标识键、装备槽位与服务端环境采样常量
    public static final class Const {
        public static final String ARMOR_ID_KEY = "dirtyshoe_id"; // 写入脏护甲自定义数据的唯一 ID 键名
        public static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 需要追踪脏污的脚部与腿部槽位
        public static final int MAX_SCAN_SPAN = 16; // 介质粗扫单轴最大方块跨度
        public static final int TAG_CACHE_CLEAR_TICKS = 600; // 定期清空方块倍率缓存以响应数据包重载的间隔
        public static final double NORMAL_RAIN = 0.75; // 普通降雨湿度输入值
        public static final double THUNDER_RAIN = 1.0; // 雷暴降雨湿度输入值
        public static final double JUMP_DY_THRESHOLD = 0.01; // 离地边沿判定起跳的最小纵向位移
        public static final double WALK_SPEED_SCALE = 4.0; // 水平位移换算摆腿目标速度的系数
        public static final float WALK_SPEED_SMOOTH = 0.4f; // 摆腿速度向目标值插值的平滑权重
        public static final double SNOW_BOX_PAD_XZ = 0.15; // 积雪粗扫水平外扩余量
        public static final double BOX_PAD_XZ = 0.05; // 炼药锅粗扫水平外扩余量
        public static final double BOX_PAD_Y = 0.05; // 介质粗扫脚底向下外扩余量

        private Const() {}
    }

    // 服务端方块倍率与浑水群系判定标签（独立于客户端类定义）
    private static final class Tags {
        private static final TagKey<Block> TRANSPARENT = TagKey.create(Registries.BLOCK, GameAccess.id("dirtyshoe", "transparent")); // 透明光滑表面标签
        private static final TagKey<Block> C_GLASS_BLOCKS = TagKey.create(Registries.BLOCK, GameAccess.id("c", "glass_blocks")); // 通用玻璃方块标签
        private static final TagKey<Block> C_GLASS_PANES = TagKey.create(Registries.BLOCK, GameAccess.id("c", "glass_panes")); // 通用玻璃板标签
        private static final TagKey<Block> SMOOTH = TagKey.create(Registries.BLOCK, GameAccess.id("dirtyshoe", "smooth")); // 平滑地面标签
        private static final TagKey<Block> VERY_DIRTY = TagKey.create(Registries.BLOCK, GameAccess.id("dirtyshoe", "very_dirty")); // 极易沾灰地面标签
        private static final TagKey<Block> ROUGH = TagKey.create(Registries.BLOCK, GameAccess.id("dirtyshoe", "rough")); // 粗糙地面标签
        private static final TagKey<Biome> SWAMPS = TagKey.create(Registries.BIOME, GameAccess.id("c", "is_swamp")); // 通用沼泽群系标签
        private static final TagKey<Biome> DIRTY = TagKey.create(Registries.BIOME, GameAccess.id("dirtyshoe", "dirty_water")); // 模组自定义浑水群系标签

        private Tags() {}
    }

    // 单个在线玩家在服务端侧推算的位移、起跳与摆腿相位缓存
    private static final class MotionState {
        int lastTick = Integer.MIN_VALUE;
        float walkPos;
        float walkSpeed;
        double prevX;
        double prevY;
        double prevZ;
        boolean hasPrev;
        boolean wasOnGround = true;
        boolean lastJumping;
    }

    private static final Logger LOG = LoggerFactory.getLogger("DirtyShoe/Server");
    private static final Map<MinecraftServer, DirtyShoeServer> INSTANCES = new IdentityHashMap<>();
    private static final Map<CustomData, String> ARMOR_ID_CACHE = Collections.synchronizedMap(new WeakHashMap<>());

    private final MinecraftServer server;
    private final ServerPlatform platform;
    private final DirtyShoeConfig config;
    public final DirtyShoeServerCore core;
    private final Map<UUID, String> dimensions = new HashMap<>();
    private final Map<UUID, MotionState> motionStates = new HashMap<>();
    private final Set<UUID> pendingJoins = new LinkedHashSet<>();
    private final Reference2DoubleOpenHashMap<Block> blockFactorCache = new Reference2DoubleOpenHashMap<>();
    private final BlockPos.MutableBlockPos queryPos = new BlockPos.MutableBlockPos();
    private int serverTicks;

    // 为指定 MinecraftServer 实例绑定平台桥接、全局配置与世界持久化存储
    private DirtyShoeServer(MinecraftServer server, ServerPlatform platform) {
        this.server = server;
        this.platform = platform;
        this.config = DirtyShoeConfig.load(platform.configDir(), this::logWarn);
        this.blockFactorCache.defaultReturnValue(Double.NaN);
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
            adapter.motionStates.clear();
            adapter.pendingJoins.clear();
            adapter.blockFactorCache.clear();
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
        deduplicateIds();
        dimensions.put(uuid, getDimensionKey(uuid));
        motionStates.remove(uuid);
        core.onPlayerJoin(uuid);
    }

    // 处理玩家离场，清理待握手队列、位移与维度缓存并委托核心落盘
    public void leave(ServerPlayer player) {
        UUID uuid = player.getUUID();

        pendingJoins.remove(uuid);
        dimensions.remove(uuid);
        motionStates.remove(uuid);
        core.onPlayerLeave(uuid);
    }

    // 处理客户端上行网络包，协议白名单与长度校验由核心 decodeClient 统一执行
    public void onPayload(ServerPlayer player, byte[] data) {
        core.onPayload(player.getUUID(), data);
    }

    // 处理玩家死亡重生（含纯净客户端），刷新去重状态并通知核心恢复会话
    public void respawn(ServerPlayer player) {
        UUID uuid = player.getUUID();

        if (!isRealPlayer(uuid)) return;
        deduplicateIds();
        motionStates.remove(uuid);
        core.onPlayerRespawn(uuid);
    }

    // 处理玩家跨维度切换事件，清理位移参考点并触发视野对账
    public void onDimensionChanged(ServerPlayer player) {
        UUID uuid = player.getUUID();

        if (!isRealPlayer(uuid)) return;
        dimensions.put(uuid, getDimensionKey(uuid));
        motionStates.remove(uuid);
        core.onDimensionChanged(uuid);
    }

    // 每服务端 tick 仅对已有 ID 执行冲突去重、冲刷延迟加入队列并驱动权威核心步进
    public void tick() {
        String dimension;
        String old;

        serverTicks++;
        if (serverTicks % Const.TAG_CACHE_CLEAR_TICKS == 0) blockFactorCache.clear();
        deduplicateIds();
        if (!pendingJoins.isEmpty()) {
            for (UUID uuid : pendingJoins) {
                if (!isRealPlayer(uuid)) continue;
                dimensions.put(uuid, getDimensionKey(uuid));
                motionStates.remove(uuid);
                core.onPlayerJoin(uuid);
            }
            pendingJoins.clear();
        }
        for (UUID uuid : getOnlinePlayers()) {
            dimension = getDimensionKey(uuid);
            old = dimensions.put(uuid, dimension);
            if (old != null && !old.equals(dimension)) {
                motionStates.remove(uuid);
                core.onDimensionChanged(uuid);
            }
        }
        core.tick();
    }

    // 判断物品堆是否为具备装备模型资源的靴子或护腿
    public static boolean eligible(ItemStack stack) {
        return GameAccess.eligible(stack);
    }

    // 从物品自定义数据组件读取缓存的服务端护甲唯一 ID
    public static String armorId(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);

        if (data == null) return "";
        return ARMOR_ID_CACHE.computeIfAbsent(data, d -> GameAccess.armorId(d.copyTag(), Const.ARMOR_ID_KEY));
    }

    // 按权威核心槽位索引映射原版装备槽位
    private static EquipmentSlot slotForIndex(int slotIndex) {
        if (slotIndex == DirtyShoeServerCore.Slot.BOOTS) return EquipmentSlot.FEET;
        if (slotIndex == DirtyShoeServerCore.Slot.LEGGINGS) return EquipmentSlot.LEGS;
        return null;
    }

    // 向指定物品写入新的唯一护甲 ID 并同步弱引用缓存
    private static void writeArmorId(ItemStack stack, String id) {
        CustomData updated;

        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putString(Const.ARMOR_ID_KEY, id));
        updated = stack.get(DataComponents.CUSTOM_DATA);
        if (updated != null) ARMOR_ID_CACHE.put(updated, id);
    }

    // 从指定物品剥离护甲 ID，若自定义数据因此变空则彻底移除该组件以还原纯净物品
    private static boolean removeArmorId(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag tag;
        CustomData updated;

        if (data == null) return false;
        tag = data.copyTag();
        if (!tag.contains(Const.ARMOR_ID_KEY)) return false;
        tag.remove(Const.ARMOR_ID_KEY);
        if (tag.isEmpty()) {
            stack.remove(DataComponents.CUSTOM_DATA);
        } else {
            updated = CustomData.of(tag);
            stack.set(DataComponents.CUSTOM_DATA, updated);
            ARMOR_ID_CACHE.put(updated, "");
        }
        return true;
    }

    // 两阶段仅针对已携带非空 ID 的护甲去重，绝不触碰任何无标签的干净护甲
    private void deduplicateIds() {
        String id;
        String fresh;
        ItemStack stack;
        List<ServerPlayer> players = server.getPlayerList().getPlayers();
        Set<String> seenIds = new HashSet<>();
        Set<ItemStack> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<ServerPlayer> changedPlayers = Collections.newSetFromMap(new IdentityHashMap<>());

        // 第一阶段先锁定全部在线真人玩家穿戴槽中的有效 ID，仅穿戴冲突时才重赋新 UUID
        for (ServerPlayer player : players) {
            if (!isRealPlayer(player.getUUID())) continue;
            for (EquipmentSlot slot : Const.ARMOR_SLOTS) {
                stack = player.getItemBySlot(slot);
                if (!GameAccess.eligibleForSlot(stack, slot) || !visited.add(stack)) continue;
                id = armorId(stack);
                if (id.isEmpty() || seenIds.add(id)) continue;
                fresh = UUID.randomUUID().toString();
                seenIds.add(fresh);
                writeArmorId(stack, fresh);
                changedPlayers.add(player);
            }
        }
        // 第二阶段扫描背包与光标，仅剥离与已记录集合冲突的复制品 ID
        for (ServerPlayer player : players) {
            if (!isRealPlayer(player.getUUID())) continue;
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                stack = player.getInventory().getItem(i);
                if (stripIfDuplicate(stack, seenIds, visited)) changedPlayers.add(player);
            }
            if (stripIfDuplicate(player.containerMenu.getCarried(), seenIds, visited)) changedPlayers.add(player);
        }
        for (ServerPlayer player : changedPlayers) {
            player.getInventory().setChanged();
            player.containerMenu.broadcastChanges();
        }
    }

    // 若物品已带重复护甲 ID 则剥离该标签，无标签物品直接跳过
    private static boolean stripIfDuplicate(ItemStack stack, Set<String> seenIds, Set<ItemStack> visited) {
        String id;

        if (stack.isEmpty() || stack.get(DataComponents.CUSTOM_DATA) == null) return false;
        if (!eligible(stack) || !visited.add(stack)) return false;
        id = armorId(stack);
        if (id.isEmpty() || seenIds.add(id)) return false;
        return removeArmorId(stack);
    }

    // 判断脚底所在格是否为薄层表面方块，修复 getOnPos() 穿透薄雪与地毯的问题
    private static boolean isThinSurface(BlockState state) {
        int colon;
        String id;
        String name;

        if (state.isAir() || !state.getFluidState().isEmpty()) return false;
        if (state.is(BlockTags.WOOL_CARPETS) || state.is(Blocks.MOSS_CARPET) || state.is(Blocks.SNOW)) return true;
        id = BuiltInRegistries.BLOCK.getKey(state.getBlock()).toString();
        colon = id.indexOf(':');
        name = colon >= 0 ? id.substring(colon + 1) : id;
        return name.equals("carpet") || name.endsWith("_carpet") || name.equals("leaf_litter") || name.equals("sculk_vein");
    }

    // 查询目标方块的地面沾灰倍率并按引用哈希缓存
    private double resolveGroundFactor(BlockState state) {
        double cached;
        double computed;
        Block block = state.getBlock();

        cached = blockFactorCache.getDouble(block);
        if (!Double.isNaN(cached)) return cached;
        computed = computeGroundFactor(state, block);
        blockFactorCache.put(block, computed);
        return computed;
    }

    // 按配置文件、方块标签与内置名称规则顺序计算方块沾灰倍率
    private double computeGroundFactor(BlockState state, Block block) {
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        Double explicit = config.blocks.get(id);

        if (explicit != null && Double.isFinite(explicit)) return SurfaceRules.clampFactor(explicit);
        if (state.is(Tags.TRANSPARENT) || state.is(Tags.C_GLASS_BLOCKS) || state.is(Tags.C_GLASS_PANES)) {
            return SurfaceRules.Const.FACTOR_GLASS_ICE;
        }
        if (state.is(Tags.SMOOTH)) return SurfaceRules.Const.FACTOR_SMOOTH;
        if (state.is(Tags.VERY_DIRTY)) return SurfaceRules.Const.FACTOR_MUD;
        if (state.is(Tags.ROUGH)) return SurfaceRules.Const.FACTOR_ROUGH;
        return SurfaceRules.factorByBlockName(id);
    }

    // 校验包围盒坐标范围合法性，防止粗扫循环溢出
    private static boolean bounded(double low, double high) {
        return low > Integer.MIN_VALUE + 1.0 && high < Integer.MAX_VALUE - 1.0
            && high >= low && high - low <= Const.MAX_SCAN_SPAN;
    }

    // 检查玩家周围是否存在积雪或细雪
    private boolean hasSnowNearby(Level level, AABB box) {
        int minX;
        int maxX;
        int minY;
        int maxY;
        int minZ;
        int maxZ;
        BlockState state;

        if (!bounded(box.minX, box.maxX) || !bounded(box.minY, box.maxY) || !bounded(box.minZ, box.maxZ)) return false;
        // 将包围盒按采样容差外扩后转换为方块坐标范围
        minX = Mth.floor(box.minX - Const.SNOW_BOX_PAD_XZ);
        maxX = Mth.floor(box.maxX + Const.SNOW_BOX_PAD_XZ);
        minY = Mth.floor(box.minY - Const.BOX_PAD_Y);
        maxY = Mth.floor(box.maxY);
        minZ = Mth.floor(box.minZ - Const.SNOW_BOX_PAD_XZ);
        maxZ = Mth.floor(box.maxZ + Const.SNOW_BOX_PAD_XZ);
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    state = level.getBlockState(queryPos.set(x, y, z));
                    if (state.is(Blocks.SNOW) || state.is(Blocks.POWDER_SNOW)) return true;
                }
            }
        }
        return false;
    }

    // 检查玩家周围是否存在装水炼药锅
    private boolean hasWaterCauldronNearby(Level level, AABB box) {
        int minX;
        int maxX;
        int minY;
        int maxY;
        int minZ;
        int maxZ;
        BlockState state;

        if (!bounded(box.minX, box.maxX) || !bounded(box.minY, box.maxY) || !bounded(box.minZ, box.maxZ)) return false;
        // 将包围盒微幅外扩后扫描是否存在有水位的炼药锅
        minX = Mth.floor(box.minX - Const.BOX_PAD_XZ);
        maxX = Mth.floor(box.maxX + Const.BOX_PAD_XZ);
        minY = Mth.floor(box.minY - Const.BOX_PAD_Y);
        maxY = Mth.floor(box.maxY);
        minZ = Mth.floor(box.minZ - Const.BOX_PAD_XZ);
        maxZ = Mth.floor(box.maxZ + Const.BOX_PAD_XZ);
        for (int y = minY; y <= maxY; y++) {
            for (int z = minZ; z <= maxZ; z++) {
                for (int x = minX; x <= maxX; x++) {
                    state = level.getBlockState(queryPos.set(x, y, z));
                    if (state.is(Blocks.WATER_CAULDRON) && state.getValue(LayeredCauldronBlock.LEVEL) > 0) return true;
                }
            }
        }
        return false;
    }

    // 判断指定群系是否按标签或配置视为浑水群系
    private boolean isDirtyBiome(Holder<Biome> biome) {
        return biome.is(Tags.SWAMPS) || biome.is(Tags.DIRTY)
            || (!config.dirtyWaterBiomes.isEmpty()
                && biome.unwrapKey().map(k -> config.dirtyWaterBiomes.contains(GameAccess.name(k))).orElse(false));
    }

    // 填充服务端侧单个方块的流体、炼药锅与积雪介质信息
    private void fillMediumCell(Level level, int bx, int by, int bz, LegKinematics.Cell out) {
        int cauldronLevel;
        BlockState state = level.getBlockState(queryPos.set(bx, by, bz));
        FluidState fluid = state.getFluidState();
        Holder<Biome> biome;

        if (state.is(Blocks.POWDER_SNOW)) {
            out.powderSnow = true;
            out.snowTop = by + 1.0;
        } else if (state.is(Blocks.SNOW)) {
            out.snow = true;
            // 按原版积雪层数折算世界坐标下的雪面顶高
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
        out.fluidBottom = by;
        out.fluidTop = by + fluid.getHeight(level, queryPos);
        if (fluid.is(FluidTags.LAVA)) {
            out.fluid = LegKinematics.Medium.LAVA;
        } else if (fluid.is(FluidTags.WATER)) {
            biome = level.getBiome(queryPos);
            if (isDirtyBiome(biome)) {
                out.fluid = LegKinematics.Medium.WATER | LegKinematics.Medium.DIRTY_WATER;
                out.waterColor = biome.value().getWaterColor();
            } else {
                out.fluid = LegKinematics.Medium.WATER;
            }
        }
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

        return p != null && (GameAccess.isOwner(server, p) || GameAccess.isGameMaster(p));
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

    // 以指定提示文案断开未装模组玩家的连接
    @Override
    public void disconnectPlayer(UUID uuid, String reason) {
        ServerPlayer p = player(uuid);

        if (isRealPlayer(uuid)) p.connection.disconnect(Component.literal(reason));
    }

    // 发送编码后的协议字节给玩家；若通道不可用抛出异常由核心处理
    @Override
    public void sendToPlayer(UUID uuid, byte[] payload) {
        ServerPlayer p = player(uuid);

        if (!isRealPlayer(uuid) || !platform.canSend(p)) {
            throw new IllegalStateException("DirtyShoe channel is not available for " + uuid);
        }
        platform.sendToPlayer(p, payload);
    }

    // 向指定玩家发送解析颜色代码后的聊天系统消息
    @Override
    public void sendChatMessage(UUID uuid, String legacyText) {
        ServerPlayer p = player(uuid);

        if (p != null) p.sendSystemMessage(DirtyShoeServerCommands.legacy(legacyText));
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

        return p == null ? null : GameAccess.name(p.level().dimension());
    }

    // 获取玩家当前三维世界坐标数组
    @Override
    public double[] getPlayerPos(UUID uuid) {
        ServerPlayer p = player(uuid);

        return p == null ? null : new double[]{p.getX(), p.getY(), p.getZ()};
    }

    // 获取玩家当前穿戴的靴子与护腿 ID 数组（未穿戴、槽位不匹配或无 ID 的槽位返回 null）
    @Override
    public String[] getEquippedArmorIds(UUID uuid) {
        String id;
        String[] result = new String[2];
        ServerPlayer p = player(uuid);
        ItemStack stack;

        if (p == null) return result;
        for (int i = 0; i < Const.ARMOR_SLOTS.length; i++) {
            stack = p.getItemBySlot(Const.ARMOR_SLOTS[i]);
            id = GameAccess.eligibleForSlot(stack, Const.ARMOR_SLOTS[i]) ? armorId(stack) : "";
            result[i] = id.isEmpty() ? null : id;
        }
        return result;
    }

    // 在穿戴中的合格护甲首次产生污渍时懒分配唯一 ID 并同步至客户端
    @Override
    public String assignArmorId(UUID uuid, int slotIndex) {
        String existing;
        String fresh;
        EquipmentSlot slot = slotForIndex(slotIndex);
        ServerPlayer p = player(uuid);
        ItemStack stack;

        if (slot == null || p == null || !isRealPlayer(uuid)) return null;
        stack = p.getItemBySlot(slot);
        if (!GameAccess.eligibleForSlot(stack, slot)) return null;
        existing = armorId(stack);
        if (!existing.isEmpty()) return existing;
        fresh = UUID.randomUUID().toString();
        writeArmorId(stack, fresh);
        p.getInventory().setChanged();
        p.containerMenu.broadcastChanges();
        return fresh;
    }

    // 在穿戴护甲彻底洗净后移除唯一 ID 并同步客户端槽位
    @Override
    public void clearArmorId(UUID uuid, int slotIndex) {
        EquipmentSlot slot = slotForIndex(slotIndex);
        ServerPlayer p = player(uuid);
        ItemStack stack;

        if (slot == null || p == null || !isRealPlayer(uuid)) return;
        stack = p.getItemBySlot(slot);
        if (!GameAccess.eligibleForSlot(stack, slot)) return;
        if (removeArmorId(stack)) {
            p.getInventory().setChanged();
            p.containerMenu.broadcastChanges();
        }
    }

    // 采样指定玩家本 tick 的完整物理环境输入快照（纯服务端计算，不依赖客户端类）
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
        Level level;
        AABB box;
        MotionState motion;
        BlockState feetState;
        LegKinematics.BlockLookup lookup;

        if (p == null) return null;
        level = p.level();
        x = p.getX();
        y = p.getY();
        z = p.getZ();
        onGround = p.onGround();
        hasBoots = GameAccess.eligibleForSlot(p.getItemBySlot(EquipmentSlot.FEET), EquipmentSlot.FEET);
        hasLeggings = GameAccess.eligibleForSlot(p.getItemBySlot(EquipmentSlot.LEGS), EquipmentSlot.LEGS);
        if (p.isDeadOrDying()) {
            return new DirtyShoeServerCore.PlayerTickInput(
                x, y, z, p.yBodyRot, p.getXRot(), 0.0f, 0.0f, onGround, false, false, false, false,
                p.isSpectator(), false, true,
                p.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG),
                p.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG),
                p.getSwimAmount(1.0f), p.getScale(), 1.0, 0.0, 1.0,
                false, false, hasBoots, hasLeggings, null
            );
        }
        motion = motionStates.computeIfAbsent(uuid, ignored -> new MotionState());
        // 同一 tick 被指令重复查询时不重复推进位移与摆腿相位
        if (motion.lastTick != serverTicks) {
            jumping = false;
            if (motion.hasPrev) {
                dx = x - motion.prevX;
                dy = y - motion.prevY;
                dz = z - motion.prevZ;
                if (dx * dx + dy * dy + dz * dz > PlayerSimulation.Const.TELEPORT_DIST_SQ) {
                    motion.walkSpeed = 0.0f;
                } else {
                    horizontal = Math.hypot(dx, dz);
                    // 按原版水平位移换算规则平滑推算服务端摆腿速度与相位
                    targetSpeed = Math.min(1.0f, (float) (horizontal * Const.WALK_SPEED_SCALE));
                    motion.walkSpeed += (targetSpeed - motion.walkSpeed) * Const.WALK_SPEED_SMOOTH;
                    motion.walkPos += motion.walkSpeed;
                    jumping = motion.wasOnGround && !onGround && dy > Const.JUMP_DY_THRESHOLD;
                }
            }
            motion.prevX = x;
            motion.prevY = y;
            motion.prevZ = z;
            motion.hasPrev = true;
            motion.wasOnGround = onGround;
            motion.lastJumping = jumping;
            motion.lastTick = serverTicks;
        }
        box = p.getBoundingBox();
        // 先检查脚底所在格是否为薄层方块，避免 getOnPos() 穿透地毯与薄雪
        feetState = level.getBlockState(p.blockPosition());
        groundFactor = resolveGroundFactor(isThinSurface(feetState) ? feetState : level.getBlockState(p.getOnPos()));
        queryPos.set(Mth.floor(x), Mth.floor(box.maxY), Mth.floor(z));
        rain = level.isRainingAt(queryPos) ? (level.isThundering() ? Const.THUNDER_RAIN : Const.NORMAL_RAIN) : 0.0;
        dimensionFactor = PlayerSimulation.dimensionFactor(GameAccess.name(level.dimension()));
        checkFluid = p.isInWater() || p.isInLava() || hasWaterCauldronNearby(level, box);
        checkSnow = !p.isSpectator() && (p.isInPowderSnow || hasSnowNearby(level, box));
        canMove = !p.isPassenger() && !p.getAbilities().flying && !p.isFallFlying() && !p.isSpectator() && !p.isSleeping();
        lookup = (checkFluid || checkSnow) ? (bx, by, bz, out) -> fillMediumCell(level, bx, by, bz, out) : null;
        return new DirtyShoeServerCore.PlayerTickInput(
            x, y, z, p.yBodyRot, p.getXRot(), motion.walkPos, motion.walkSpeed,
            onGround, motion.lastJumping, p.isSprinting(), p.isSwimming(), p.isCrouching(),
            p.isSpectator(), canMove, false,
            p.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG),
            p.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG),
            p.getSwimAmount(1.0f), p.getScale(), groundFactor, rain, dimensionFactor,
            checkFluid, checkSnow, hasBoots, hasLeggings, lookup
        );
    }

    // 获取玩家客户端语言代码
    @Override
    public String getPlayerLocale(UUID uuid) {
        ServerPlayer p = player(uuid);

        return p == null || p.clientInformation() == null ? "en_us" : p.clientInformation().language();
    }

    // 返回服务端当前生效的全局配置
    @Override
    public DirtyShoeConfig getConfig() {
        return config;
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
