package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.PermissionBridge;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import it.unimi.dsi.fastutil.objects.Reference2DoubleOpenHashMap;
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
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.tags.BlockTags;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.equipment.Equippable;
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

// Fabric 26.x 服务端适配器，所有回调严格在服务端主线程执行且不引用任何客户端类
public final class DirtyShoeServer implements DirtyShoeServerCore.ServerBridge {
    // 护甲键名、装备槽位、环境采样阈值与标签常量
    public static final class Const {
        public static final String ARMOR_ID_KEY = "dirtyshoe_id"; // 写入物品自定义数据的护甲唯一 ID 键名
        public static final EquipmentSlot[] ARMOR_SLOTS = {EquipmentSlot.FEET, EquipmentSlot.LEGS}; // 需要追踪脏污的脚部与腿部槽位
        public static final float WALK_SPEED_SCALE = 4.0f; // 水平步距换算摆腿目标速度的倍率
        public static final float WALK_SPEED_LERP = 0.4f; // 摆腿速度平滑插值权重
        public static final double JUMP_DY_THRESHOLD = 0.05; // 离地边沿判定起跳的最小上升速度阈值
        public static final double RAIN_LEVEL = 0.75; // 普通降雨潮湿强度
        public static final double THUNDER_LEVEL = 1.0; // 雷暴降雨潮湿强度
        public static final double SNOW_SCAN_XZ = 0.15; // 积雪粗扫水平外扩距离
        public static final double SCAN_DOWN = 0.05; // 粗扫向下外扩距离
        public static final double CAULDRON_SCAN_XZ = 0.05; // 炼药锅粗扫水平外扩距离
        public static final int MAX_SCAN_SPAN = 16; // 单轴允许粗扫的最大方块跨度
        public static final TagKey<Block> TRANSPARENT = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("dirtyshoe", "transparent")); // 透明光滑表面标签
        public static final TagKey<Block> C_GLASS_BLOCKS = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("c", "glass_blocks")); // 通用玻璃方块标签
        public static final TagKey<Block> C_GLASS_PANES = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("c", "glass_panes")); // 通用玻璃板标签
        public static final TagKey<Block> SMOOTH = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("dirtyshoe", "smooth")); // 平滑地面标签
        public static final TagKey<Block> VERY_DIRTY = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("dirtyshoe", "very_dirty")); // 极易沾灰地面标签
        public static final TagKey<Block> ROUGH = TagKey.create(Registries.BLOCK, Identifier.fromNamespaceAndPath("dirtyshoe", "rough")); // 粗糙地面标签
        public static final TagKey<Biome> SWAMPS = TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("c", "is_swamp")); // 通用沼泽群系标签
        public static final TagKey<Biome> DIRTY_WATER = TagKey.create(Registries.BIOME, Identifier.fromNamespaceAndPath("dirtyshoe", "dirty_water")); // 自定义浑水群系标签

        private Const() {}
    }

    // 单个玩家在服务端的位移与摆腿相位追踪状态
    private static final class MotionState {
        int lastSampleTick = Integer.MIN_VALUE;
        float walkPos;
        float walkSpeed;
        double prevX;
        double prevY;
        double prevZ;
        boolean initialized;
        boolean wasOnGround = true;
        boolean lastJumping;
        String dimension;
    }

    private static final Logger LOG = LoggerFactory.getLogger("DirtyShoe/Server");
    private static final Map<MinecraftServer, DirtyShoeServer> INSTANCES = new IdentityHashMap<>();
    private static final Map<CustomData, String> ARMOR_ID_CACHE = Collections.synchronizedMap(new WeakHashMap<>());
    private static final EnumMap<DirtyPermission, Identifier> PERMISSION_IDS = createPermissionIds();
    private static final Identifier WILDCARD_PERMISSION = tryId("dirtyshoe", "all");
    private static final Method CHECK_PERMISSION_V1 = resolveCheckPermissionV1();

    private final MinecraftServer server;
    private final DirtyShoeConfig config;
    public final DirtyShoeServerCore core;
    private final Map<UUID, String> dimensions = new HashMap<>();
    private final Map<UUID, MotionState> motions = new HashMap<>();
    private final Set<UUID> pendingJoins = new LinkedHashSet<>();
    private final Reference2DoubleOpenHashMap<Block> factorCache = new Reference2DoubleOpenHashMap<>();
    private final BlockPos.MutableBlockPos queryPos = new BlockPos.MutableBlockPos();
    private int serverTick;

    // 为指定服务器实例加载全局配置、初始化核心状态机与世界持久化存储
    private DirtyShoeServer(MinecraftServer server) {
        this.server = server;
        this.config = DirtyShoeConfig.load(FabricLoader.getInstance().getConfigDir(), this::logWarn);
        this.factorCache.defaultReturnValue(Double.NaN);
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

    // 在服务器停止时全量保存世界脏污数据并释放全部缓存引用
    public static void stop(MinecraftServer server) {
        DirtyShoeServer adapter = INSTANCES.remove(server);

        if (adapter != null) {
            adapter.core.saveAll();
            adapter.dimensions.clear();
            adapter.motions.clear();
            adapter.pendingJoins.clear();
            adapter.factorCache.clear();
        }
    }

    // 记录待握手玩家：Fabric JOIN 事件可能早于 PlayerList 索引完成，推迟到 tick 末尾再建立会话
    public void join(ServerPlayer player) {
        pendingJoins.add(player.getUUID());
    }

    // 玩家离场时移除待握手、运动学与维度缓存并委托核心落盘
    public void leave(ServerPlayer player) {
        UUID uuid = player.getUUID();

        pendingJoins.remove(uuid);
        dimensions.remove(uuid);
        motions.remove(uuid);
        core.onPlayerLeave(uuid);
    }

    // 将客户端上行裸字节包交由权威核心按方向白名单校验分发
    public void onPayload(ServerPlayer player, byte[] data) {
        core.onPayload(player.getUUID(), data);
    }

    // 处理玩家死亡重生，清理重复护甲 ID 与位移追踪状态并通知核心恢复会话
    public void respawn(ServerPlayer player) {
        UUID uuid = player.getUUID();

        if (!isRealPlayer(uuid)) return;
        motions.remove(uuid);
        deduplicateIds();
        core.onPlayerRespawn(uuid);
    }

    // 每服务端 tick 执行重复 ID 剥离、冲刷延迟握手队列、检测维度变化并推进权威核心
    public void tick() {
        String dimension;
        String old;

        serverTick++;
        deduplicateIds();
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
            if (old != null && !old.equals(dimension)) {
                motions.remove(uuid);
                core.onDimensionChanged(uuid);
            }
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

    // 判断物品堆是否匹配指定穿戴槽位且具备装备模型资源
    private static boolean eligibleForSlot(ItemStack stack, EquipmentSlot slot) {
        Equippable eq;

        if (stack == null || stack.isEmpty()) return false;
        eq = stack.get(DataComponents.EQUIPPABLE);
        return eq != null && eq.assetId().isPresent() && eq.slot() == slot;
    }

    // 读取并弱缓存物品自定义数据组件中的护甲唯一 ID
    public static String armorId(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);

        if (data == null) return "";
        return ARMOR_ID_CACHE.computeIfAbsent(data, d -> d.copyTag().getStringOr(Const.ARMOR_ID_KEY, ""));
    }

    // 两阶段扫描已存在标签的护甲并仅剥离重复冲突 ID，绝不写入干净未穿戴物品
    private void deduplicateIds() {
        Set<String> seenIds = new HashSet<>();
        Set<ItemStack> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        Set<ServerPlayer> dirtyPlayers = Collections.newSetFromMap(new IdentityHashMap<>());
        List<ServerPlayer> players = server.getPlayerList().getPlayers();

        // 第一阶段优先扫描全员穿戴槽并校验装备槽位匹配，优先保留原件 ID
        for (ServerPlayer player : players) {
            if (!isRealPlayer(player.getUUID())) continue;
            for (EquipmentSlot slot : Const.ARMOR_SLOTS) {
                if (deduplicateStack(player.getItemBySlot(slot), slot, seenIds, visited)) {
                    dirtyPlayers.add(player);
                }
            }
        }
        // 第二阶段扫描全员背包与光标，仅剥离与既有原件冲突的重复 ID
        for (ServerPlayer player : players) {
            if (!isRealPlayer(player.getUUID())) continue;
            for (int i = 0; i < player.getInventory().getContainerSize(); i++) {
                if (deduplicateStack(player.getInventory().getItem(i), null, seenIds, visited)) {
                    dirtyPlayers.add(player);
                }
            }
            if (deduplicateStack(player.containerMenu.getCarried(), null, seenIds, visited)) {
                dirtyPlayers.add(player);
            }
        }
        for (ServerPlayer player : dirtyPlayers) {
            player.getInventory().setChanged();
            player.containerMenu.broadcastChanges();
        }
    }

    // 校验单个物品堆的既有护甲 ID；发生冲突时剥离标签并按需移除空自定义组件
    private static boolean deduplicateStack(ItemStack stack, EquipmentSlot requiredSlot, Set<String> seenIds, Set<ItemStack> visited) {
        String id;
        boolean valid;

        if (stack == null || stack.isEmpty()) return false;
        valid = requiredSlot != null ? eligibleForSlot(stack, requiredSlot) : eligible(stack);
        if (!valid || !visited.add(stack)) return false;
        id = armorId(stack);
        if (id.isEmpty() || seenIds.add(id)) return false;
        return stripArmorId(stack);
    }

    // 移除物品上的 dirtyshoe_id 标签，若自定义数据为空则彻底移除 CUSTOM_DATA 组件
    private static boolean stripArmorId(ItemStack stack) {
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

    // 将核心槽位编号映射为原版脚部或腿部装备槽位
    private static EquipmentSlot toEquipmentSlot(int slot) {
        return switch (slot) {
            case DirtyShoeServerCore.Slot.BOOTS -> EquipmentSlot.FEET;
            case DirtyShoeServerCore.Slot.LEGGINGS -> EquipmentSlot.LEGS;
            default -> null;
        };
    }

    // 判定玩家脚底所在格是否为应优先采样的薄层方块（地毯、苔藓地毯、薄雪、落叶、幽匿脉络）
    public static BlockState resolveGroundState(Level level, Player player) {
        BlockState feet = level.getBlockState(player.blockPosition());

        if (!feet.isAir() && feet.getFluidState().isEmpty() && isThinGround(feet)) return feet;
        return level.getBlockState(player.getOnPos());
    }

    // 判断方块状态是否属于薄层地面覆盖物
    private static boolean isThinGround(BlockState state) {
        return state.is(BlockTags.WOOL_CARPETS)
            || state.is(Blocks.MOSS_CARPET)
            || state.is(Blocks.PALE_MOSS_CARPET)
            || state.is(Blocks.SNOW)
            || state.is(Blocks.LEAF_LITTER)
            || state.is(Blocks.SCULK_VEIN);
    }

    // 拦截非有限坐标、整型边界和过大包围盒，避免粗扫循环溢出或阻塞主线程
    private static boolean bounded(double low, double high) {
        return low > Integer.MIN_VALUE + 1.0 && high < Integer.MAX_VALUE - 1.0 && high >= low && high - low <= Const.MAX_SCAN_SPAN;
    }

    // 检查包围盒附近是否存在积雪或细雪方块
    private boolean hasSnowNearby(ServerLevel level, AABB box) {
        int minX;
        int maxX;
        int minY;
        int maxY;
        int minZ;
        int maxZ;
        BlockState state;

        if (!bounded(box.minX, box.maxX) || !bounded(box.minY, box.maxY) || !bounded(box.minZ, box.maxZ)) return false;
        // 将玩家包围盒微幅外扩并换算为方块坐标范围
        minX = Mth.floor(box.minX - Const.SNOW_SCAN_XZ);
        maxX = Mth.floor(box.maxX + Const.SNOW_SCAN_XZ);
        minY = Mth.floor(box.minY - Const.SCAN_DOWN);
        maxY = Mth.floor(box.maxY);
        minZ = Mth.floor(box.minZ - Const.SNOW_SCAN_XZ);
        maxZ = Mth.floor(box.maxZ + Const.SNOW_SCAN_XZ);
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

    // 检查包围盒附近是否存在含水炼药锅
    private boolean hasWaterCauldronNearby(ServerLevel level, AABB box) {
        int minX;
        int maxX;
        int minY;
        int maxY;
        int minZ;
        int maxZ;
        BlockState state;

        if (!bounded(box.minX, box.maxX) || !bounded(box.minY, box.maxY) || !bounded(box.minZ, box.maxZ)) return false;
        minX = Mth.floor(box.minX - Const.CAULDRON_SCAN_XZ);
        maxX = Mth.floor(box.maxX + Const.CAULDRON_SCAN_XZ);
        minY = Mth.floor(box.minY - Const.SCAN_DOWN);
        maxY = Mth.floor(box.maxY);
        minZ = Mth.floor(box.minZ - Const.CAULDRON_SCAN_XZ);
        maxZ = Mth.floor(box.maxZ + Const.CAULDRON_SCAN_XZ);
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

    // 在服务端读取单个方块格子的积雪、流体及装水炼药锅信息写入运动学槽位
    private void fillMediumCell(ServerLevel level, int bx, int by, int bz, LegKinematics.Cell out) {
        int cauldronLevel;
        BlockState state = level.getBlockState(queryPos.set(bx, by, bz));
        FluidState fluid = state.getFluidState();
        Holder<Biome> biome;

        if (state.is(Blocks.POWDER_SNOW)) {
            out.powderSnow = true;
            out.snowTop = by + 1.0;
        } else if (state.is(Blocks.SNOW)) {
            out.snow = true;
            // 按原版雪层层数折算世界坐标下的积雪顶面高度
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
                // 服务端直接读取群系水色，不依赖客户端着色工具
                out.waterColor = biome.value().getWaterColor();
            } else {
                out.fluid = LegKinematics.Medium.WATER;
            }
        }
    }

    // 根据群系标签与配置判定是否属于浑水生物群系
    private boolean isDirtyBiome(Holder<Biome> biome) {
        return biome.is(Const.SWAMPS) || biome.is(Const.DIRTY_WATER)
            || (!config.dirtyWaterBiomes.isEmpty()
                && biome.unwrapKey().map(k -> config.dirtyWaterBiomes.contains(k.identifier().toString())).orElse(false));
    }

    // 查询并缓存指定方块状态在服务端的地表沾灰倍率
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

    // 按配置覆盖、标签分类与内置名称规则计算地表沾灰倍率
    private double computeGroundFactor(BlockState state, Block block) {
        String id = BuiltInRegistries.BLOCK.getKey(block).toString();
        Double explicit = config.blocks.get(id);

        if (explicit != null && Double.isFinite(explicit)) return SurfaceRules.clampFactor(explicit);
        if (state.is(Const.TRANSPARENT) || state.is(Const.C_GLASS_BLOCKS) || state.is(Const.C_GLASS_PANES)) {
            return SurfaceRules.Const.FACTOR_GLASS_ICE;
        }
        if (state.is(Const.SMOOTH)) return SurfaceRules.Const.FACTOR_SMOOTH;
        if (state.is(Const.VERY_DIRTY)) return SurfaceRules.Const.FACTOR_MUD;
        if (state.is(Const.ROUGH)) return SurfaceRules.Const.FACTOR_ROUGH;
        return SurfaceRules.factorByBlockName(id);
    }

    // 按 UUID 查找当前在线的服务端玩家实体
    private ServerPlayer player(UUID uuid) {
        return server.getPlayerList().getPlayer(uuid);
    }

    // 返回服务端当前生效的全局配置对象
    @Override
    public DirtyShoeConfig getConfig() {
        return config;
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

    // 向指定玩家发送经 § 样式代码转换后的系统聊天消息
    @Override
    public void sendChatMessage(UUID uuid, String legacyText) {
        ServerPlayer p = player(uuid);

        if (isRealPlayer(uuid)) p.sendSystemMessage(DirtyShoeServerCommands.legacy(legacyText));
    }

    // 获取玩家客户端上报的语言代码，缺失时回退 en_us
    @Override
    public String getPlayerLocale(UUID uuid) {
        ServerPlayer p = player(uuid);

        return p == null || p.clientInformation() == null ? "en_us" : p.clientInformation().language();
    }

    // 以指定提示断开未装模组玩家的连接
    @Override
    public void disconnectPlayer(UUID uuid, String reason) {
        ServerPlayer p = player(uuid);

        if (isRealPlayer(uuid)) p.connection.disconnect(Component.literal(reason));
    }

    // 发送编码后的裸字节协议包给玩家；若通道不可用抛出异常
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

    // 获取玩家当前穿戴的靴子与护腿 ID 数组（槽位与物品不匹配时忽略）
    @Override
    public String[] getEquippedArmorIds(UUID uuid) {
        String id;
        String[] result = new String[2];
        ServerPlayer p = player(uuid);
        ItemStack stack;

        if (p == null) return result;
        for (int i = 0; i < Const.ARMOR_SLOTS.length; i++) {
            stack = p.getItemBySlot(Const.ARMOR_SLOTS[i]);
            id = eligibleForSlot(stack, Const.ARMOR_SLOTS[i]) ? armorId(stack) : "";
            result[i] = id.isEmpty() ? null : id;
        }
        return result;
    }

    // 为穿戴槽位首次变脏的合格护甲懒分配 UUID 标签并同步背包变化
    @Override
    public String assignArmorId(UUID uuid, int slot) {
        String existing;
        String fresh;
        EquipmentSlot equipSlot = toEquipmentSlot(slot);
        ServerPlayer p = player(uuid);
        ItemStack stack;
        CustomData updated;

        if (equipSlot == null || !isRealPlayer(uuid)) return null;
        stack = p.getItemBySlot(equipSlot);
        if (!eligibleForSlot(stack, equipSlot)) return null;
        existing = armorId(stack);
        if (!existing.isEmpty()) return existing;
        fresh = UUID.randomUUID().toString();
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putString(Const.ARMOR_ID_KEY, fresh));
        updated = stack.get(DataComponents.CUSTOM_DATA);
        if (updated != null) ARMOR_ID_CACHE.put(updated, fresh);
        p.getInventory().setChanged();
        p.containerMenu.broadcastChanges();
        return fresh;
    }

    // 在穿戴护甲彻底洗净后剥离其 dirtyshoe_id 标签并在空 tag 时移除 CUSTOM_DATA 组件
    @Override
    public void clearArmorId(UUID uuid, int slot) {
        EquipmentSlot equipSlot = toEquipmentSlot(slot);
        ServerPlayer p = player(uuid);
        ItemStack stack;

        if (equipSlot == null || !isRealPlayer(uuid)) return;
        stack = p.getItemBySlot(equipSlot);
        if (stack != null && !stack.isEmpty() && stripArmorId(stack)) {
            p.getInventory().setChanged();
            p.containerMenu.broadcastChanges();
        }
    }

    // 在服务端采样单个玩家本 tick 的物理环境与运动学快照（不含任何客户端类调用）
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
        double rain;
        boolean onGround;
        boolean jumping;
        boolean spectator;
        boolean canMove;
        boolean checkFluid;
        boolean checkSnow;
        boolean hasBoots;
        boolean hasLeggings;
        String dim;
        ServerPlayer p = player(uuid);
        ServerLevel level;
        MotionState motion;
        AABB box;
        LegKinematics.BlockLookup lookup;

        if (!isRealPlayer(uuid)) return null;
        level = p.level();
        dim = level.dimension().identifier().toString();
        x = p.getX();
        y = p.getY();
        z = p.getZ();
        onGround = p.onGround();
        motion = motions.computeIfAbsent(uuid, k -> new MotionState());
        // 同一 tick 内的重复采样复用上次步进结果，防止双重推进摆腿相位或吞掉起跳边沿
        if (motion.lastSampleTick != serverTick) {
            if (!motion.initialized || !dim.equals(motion.dimension)) {
                dx = dy = dz = 0.0;
                motion.initialized = true;
                motion.dimension = dim;
                motion.wasOnGround = onGround;
                motion.walkPos = 0.0f;
                motion.walkSpeed = 0.0f;
            } else {
                dx = x - motion.prevX;
                dy = y - motion.prevY;
                dz = z - motion.prevZ;
                if (dx * dx + dy * dy + dz * dz > PlayerSimulation.Const.TELEPORT_DIST_SQ) {
                    dx = dy = dz = 0.0;
                    motion.walkSpeed = 0.0f;
                }
            }
            horizontal = Math.hypot(dx, dz);
            // 按水平步距模拟原版步行摆腿速度与相位累加
            targetSpeed = Math.min((float) (horizontal * Const.WALK_SPEED_SCALE), 1.0f);
            motion.walkSpeed += (targetSpeed - motion.walkSpeed) * Const.WALK_SPEED_LERP;
            motion.walkPos += motion.walkSpeed;
            // 通过离地边沿与上升速度检测服务端起跳动作
            jumping = (motion.wasOnGround && !onGround && dy > Const.JUMP_DY_THRESHOLD) || p.isJumping();
            motion.prevX = x;
            motion.prevY = y;
            motion.prevZ = z;
            motion.wasOnGround = onGround;
            motion.lastJumping = jumping;
            motion.lastSampleTick = serverTick;
        } else {
            jumping = motion.lastJumping;
        }
        box = p.getBoundingBox();
        spectator = p.isSpectator();
        canMove = !p.isPassenger() && !p.getAbilities().flying && !p.isFallFlying() && !spectator && !p.isSleeping();
        queryPos.set(Mth.floor(x), Mth.floor(box.maxY), Mth.floor(z));
        rain = level.isRainingAt(queryPos) ? (level.isThundering() ? Const.THUNDER_LEVEL : Const.RAIN_LEVEL) : 0.0;
        checkFluid = p.isInWater() || p.isInLava() || hasWaterCauldronNearby(level, box);
        checkSnow = !spectator && (p.isInPowderSnow || hasSnowNearby(level, box));
        hasBoots = eligibleForSlot(p.getItemBySlot(EquipmentSlot.FEET), EquipmentSlot.FEET);
        hasLeggings = eligibleForSlot(p.getItemBySlot(EquipmentSlot.LEGS), EquipmentSlot.LEGS);
        lookup = (checkFluid || checkSnow) ? (bx, by, bz, out) -> fillMediumCell(level, bx, by, bz, out) : null;
        return new DirtyShoeServerCore.PlayerTickInput(
            x, y, z,
            p.yBodyRot, p.getXRot(), motion.walkPos, motion.walkSpeed,
            onGround, jumping, p.isSprinting(), p.isSwimming(),
            p.isCrouching(), spectator, canMove, p.isDeadOrDying(),
            p.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG),
            p.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG),
            p.getSwimAmount(1.0f), p.getScale(),
            groundFactor(resolveGroundState(level, p)),
            rain, PlayerSimulation.dimensionFactor(dim),
            checkFluid, checkSnow, hasBoots, hasLeggings, lookup
        );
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
