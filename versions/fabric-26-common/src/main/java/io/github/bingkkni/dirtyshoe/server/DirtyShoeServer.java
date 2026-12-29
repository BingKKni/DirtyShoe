package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.PermissionBridge;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.DimensionClimate;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import java.lang.reflect.Method;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.util.TriState;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.equipment.Equippable;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;

// Fabric 26.x 服务端适配器，所有回调严格在服务端主线程执行且不引用任何客户端类
public final class DirtyShoeServer extends ServerAdapter {
    // 护甲键名、装备槽位、环境采样阈值与标签常量
    public static final class Const {
        public static final String ARMOR_ID_KEY = "dirtyshoe_id"; // 写入物品自定义数据的护甲唯一 ID 键名
        public static final float WALK_SPEED_SCALE = 4.0f; // 水平步距换算摆腿目标速度的倍率
        public static final float WALK_SPEED_LERP = 0.4f; // 摆腿速度平滑插值权重
        public static final double JUMP_DY_THRESHOLD = 0.05; // 离地边沿判定起跳的最小上升速度阈值
        public static final double RAIN_LEVEL = 0.75; // 普通降雨潮湿强度
        public static final double THUNDER_LEVEL = 1.0; // 雷暴降雨潮湿强度
        public static final double SNOW_SCAN_XZ = 0.15; // 积雪粗扫水平外扩距离
        public static final double SCAN_DOWN = 0.05; // 粗扫向下外扩距离
        public static final double CAULDRON_SCAN_XZ = 0.05; // 炼药锅粗扫水平外扩距离
        public static final int MAX_SCAN_SPAN = 16; // 单轴允许粗扫的最大方块跨度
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

    private static final Map<MinecraftServer, DirtyShoeServer> INSTANCES = new IdentityHashMap<>(); // 运行中服务端适配器映射表
    private static final Map<CustomData, String> ARMOR_ID_CACHE = Collections.synchronizedMap(new WeakHashMap<>()); // 不持有物品的组件标识缓存
    private static final EnumMap<DirtyPermission, Identifier> PERMISSION_IDS = createPermissionIds(); // 权限节点查表
    private static final Identifier WILDCARD_PERMISSION = tryId("dirtyshoe", "all"); // 权限通配节点
    private static final Method CHECK_PERMISSION_V1 = resolveCheckPermissionV1(); // 可选权限接口调用句柄

    private final Map<UUID, String> dimensions = new HashMap<>();
    private final Map<UUID, MotionState> motions = new HashMap<>();
    private final Set<UUID> pendingJoins = new LinkedHashSet<>();
    private final BlockPos.MutableBlockPos queryPos = new BlockPos.MutableBlockPos();

    // 为指定服务器实例加载全局配置、初始化核心状态机与世界持久化存储
    private DirtyShoeServer(MinecraftServer server) {
        super(server, FabricLoader.getInstance().getConfigDir());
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
        UUID uuid = player.getUUID();

        armorIds.forget(uuid);
        pendingJoins.add(uuid);
    }

    // 玩家离场时移除待握手、运动学与维度缓存并委托核心落盘
    public void leave(ServerPlayer player) {
        UUID uuid = player.getUUID();

        armorIds.forget(uuid);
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

        armorIds.forget(uuid);
        if (!isRealPlayer(uuid)) return;
        motions.remove(uuid);
        core.onPlayerRespawn(uuid);
    }

    // 在核心步进前处理玩家加入与维度变动
    @Override
    void tickPlayers() {
        String dimension;
        String old;

        for (UUID uuid : pendingJoins) {
            if (!isRealPlayer(uuid)) continue;
            dimensions.put(uuid, getDimensionKey(uuid));
            motions.remove(uuid);
            core.onPlayerJoin(uuid);
        }
        pendingJoins.clear();
        for (UUID uuid : getOnlinePlayers()) {
            dimension = getDimensionKey(uuid);
            old = dimensions.put(uuid, dimension);
            if (old != null && !old.equals(dimension)) {
                motions.remove(uuid);
                core.onDimensionChanged(uuid);
            }
        }
    }

    // 判断物品堆是否为带有装备模型资源的靴子或护腿
    public static boolean eligible(ItemStack stack) {
        Equippable eq;

        if (stack == null || stack.isEmpty()) return false;
        eq = stack.get(DataComponents.EQUIPPABLE);
        return eq != null && eq.assetId().isPresent() && (eq.slot() == EquipmentSlot.FEET || eq.slot() == EquipmentSlot.LEGS);
    }

    // 判断物品堆是否匹配指定穿戴槽位且具备装备模型资源
    static boolean eligibleForSlot(ItemStack stack, EquipmentSlot slot) {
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

    // 穿戴复制件恢复为无标识护甲，实际沾污时再单独分配
    @Override
    void separateEquipped(ItemStack stack) {
        removeArmorId(stack);
    }

    // 向指定物品写入新的唯一护甲 ID 并同步弱引用缓存
    static void writeArmorId(ItemStack stack, String id) {
        CustomData updated;

        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putString(Const.ARMOR_ID_KEY, id));
        updated = stack.get(DataComponents.CUSTOM_DATA);
        if (updated != null) ARMOR_ID_CACHE.put(updated, id);
    }

    // 移除物品上的 dirtyshoe_id 标签，若自定义数据为空则彻底移除 CUSTOM_DATA 组件
    static boolean removeArmorId(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        CustomData updated;
        CompoundTag tag;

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

    // 选择器按本模组权限解析，其他执行行为仍使用原始来源
    @Override
    CommandSourceStack selectorSource(CommandSourceStack source) {
        return source.withPermission(source.permissions().union(permission -> permission.equals(Permissions.COMMANDS_ENTITY_SELECTORS)));
    }

    // 允许具有原版管理权限的非玩家来源执行目标设置
    @Override
    boolean canManageSource(CommandSourceStack source) {
        return source.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    // 判断传入实体是否为单人房主或具备管理员权限
    @Override
    boolean isAdmin(ServerPlayer p) {
        return server.isSingleplayerOwner(p.nameAndId()) || p.permissions().hasPermission(Permissions.COMMANDS_GAMEMASTER);
    }

    // 按通用外部权限桥接、Fabric Permission API v1 与默认策略的顺序裁决指令权限
    @Override
    boolean checkPermission(ServerPlayer p, DirtyPermission perm) {
        Boolean ext;
        Identifier id;

        ext = PermissionBridge.queryExternal(p.getUUID(), p, perm);
        if (ext != null) return ext;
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
        return isAdmin(p) || perm.defaultAllowInMultiplayer;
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
        boolean inWater;
        boolean checkFluid;
        boolean checkSnow;
        boolean hasBoots;
        boolean hasLeggings;
        String dim;
        ServerPlayer p = player(uuid);
        DimensionClimate dimension;
        ServerLevel level;
        MotionState motion;
        AABB box;
        LegKinematics.BlockLookup lookup;

        if (!isRealPlayer(uuid)) return null;
        level = p.level();
        dim = level.dimension().identifier().toString();
        dimension = config.dimensionClimate(dim);
        x = p.getX();
        y = p.getY();
        z = p.getZ();
        onGround = p.onGround();
        inWater = p.isInWater();
        motion = motions.computeIfAbsent(uuid, k -> new MotionState());
        // 同一 tick 内的重复采样复用上次步进结果，防止双重推进摆腿相位或吞掉起跳边沿
        if (motion.lastSampleTick != serverTicks) {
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
            motion.lastSampleTick = serverTicks;
        } else {
            jumping = motion.lastJumping;
        }
        box = p.getBoundingBox();
        spectator = p.isSpectator();
        canMove = !p.isPassenger() && !p.getAbilities().flying && !p.isFallFlying() && !spectator && !p.isSleeping();
        queryPos.set(Mth.floor(x), Mth.floor(box.maxY), Mth.floor(z));
        rain = level.isRainingAt(queryPos) ? (level.isThundering() ? Const.THUNDER_LEVEL : Const.RAIN_LEVEL) : 0.0;
        checkFluid = inWater || p.isInLava() || hasWaterCauldronNearby(level, box);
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
            factorCache.factor(resolveGroundState(level, p)),
            rain, dimension.wet, dimension.dry, config.rain,
            checkFluid, checkSnow, hasBoots, hasLeggings, lookup, inWater, p.isVisuallySwimming()
        );
    }
}
