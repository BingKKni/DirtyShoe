package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.GameAccess;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.PermissionBridge;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.DimensionClimate;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.FluidTags;
import net.minecraft.tags.TagKey;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.PlayerModelPart;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;

// 1.21 共享权威服务端适配器，严禁引用任何客户端类以保证专用服务端安全加载
public final class DirtyShoeServer extends ServerAdapter {
    // 护甲唯一标识键、装备槽位与服务端环境采样常量
    public static final class Const {
        public static final String ARMOR_ID_KEY = "dirtyshoe_id"; // 写入脏护甲自定义数据的唯一 ID 键名
        public static final int MAX_SCAN_SPAN = 16; // 介质粗扫单轴最大方块跨度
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

    private static final Map<MinecraftServer, DirtyShoeServer> INSTANCES = new IdentityHashMap<>(); // 运行中服务端适配器映射表
    private static final Map<CustomData, String> ARMOR_ID_CACHE = Collections.synchronizedMap(new WeakHashMap<>()); // 不持有物品的组件标识缓存

    private final ServerPlatform platform;
    private final Map<UUID, String> dimensions = new HashMap<>();
    private final Map<UUID, MotionState> motionStates = new HashMap<>();
    private final Set<UUID> pendingJoins = new LinkedHashSet<>();
    private final BlockPos.MutableBlockPos queryPos = new BlockPos.MutableBlockPos();

    // 为指定 MinecraftServer 实例绑定平台桥接、全局配置与世界持久化存储
    private DirtyShoeServer(MinecraftServer server, ServerPlatform platform) {
        super(server, platform.configDir());
        this.platform = platform;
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
            adapter.factorCache.clear();
        }
    }

    // 处理玩家加入事件，按平台特性决定立即握手或推迟到 tick 执行
    public void join(ServerPlayer player) {
        UUID uuid = player.getUUID();

        armorIds.forget(uuid);
        // Fabric 的 JOIN 回调可能早于 PlayerList 建立索引，推迟到服务端 tick 末尾再发起握手更安全
        if (platform.deferJoinUntilTick()) {
            pendingJoins.add(uuid);
            return;
        }
        if (!isRealPlayer(uuid)) return;
        dimensions.put(uuid, getDimensionKey(uuid));
        motionStates.remove(uuid);
        core.onPlayerJoin(uuid);
    }

    // 处理玩家离场，清理待握手队列、位移与维度缓存并委托核心落盘
    public void leave(ServerPlayer player) {
        UUID uuid = player.getUUID();

        armorIds.forget(uuid);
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

        armorIds.forget(uuid);
        if (!isRealPlayer(uuid)) return;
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

    // 在核心步进前处理玩家加入与维度变动
    @Override
    void tickPlayers() {
        String dimension;
        String old;

        for (UUID uuid : pendingJoins) {
            if (!isRealPlayer(uuid)) continue;
            dimensions.put(uuid, getDimensionKey(uuid));
            motionStates.remove(uuid);
            core.onPlayerJoin(uuid);
        }
        pendingJoins.clear();
        for (UUID uuid : getOnlinePlayers()) {
            dimension = getDimensionKey(uuid);
            old = dimensions.put(uuid, dimension);
            if (old != null && !old.equals(dimension)) {
                motionStates.remove(uuid);
                core.onDimensionChanged(uuid);
            }
        }
    }

    // 判断物品堆是否为具备装备模型资源的靴子或护腿
    public static boolean eligible(ItemStack stack) {
        return GameAccess.eligible(stack);
    }

    // 由具体版本的装备接口检查穿戴槽匹配关系
    static boolean eligibleForSlot(ItemStack stack, EquipmentSlot slot) {
        return GameAccess.eligibleForSlot(stack, slot);
    }

    // 从物品自定义数据组件读取缓存的服务端护甲唯一 ID
    public static String armorId(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);

        if (data == null) return "";
        return ARMOR_ID_CACHE.computeIfAbsent(data, d -> GameAccess.armorId(d.copyTag(), Const.ARMOR_ID_KEY));
    }

    // 向指定物品写入新的唯一护甲 ID 并同步弱引用缓存
    static void writeArmorId(ItemStack stack, String id) {
        CustomData updated;

        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> tag.putString(Const.ARMOR_ID_KEY, id));
        updated = stack.get(DataComponents.CUSTOM_DATA);
        if (updated != null) ARMOR_ID_CACHE.put(updated, id);
    }

    // 从指定物品剥离护甲 ID，若自定义数据因此变空则彻底移除该组件以还原纯净物品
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

    // 选择当前原版模型对应的潜行腿部支点
    @Override
    public boolean legacyCrouchPivot() {
        return GameAccess.legacyCrouchPivot();
    }

    // 选择器按本模组权限解析，其他执行行为仍使用原始来源
    @Override
    CommandSourceStack selectorSource(CommandSourceStack source) {
        return GameAccess.selectorSource(source);
    }

    // 允许具有原版管理权限的非玩家来源执行目标设置
    @Override
    boolean canManageSource(CommandSourceStack source) {
        return GameAccess.isGameMaster(source);
    }

    // 判断传入实体是否为单人房主或具备管理员权限
    @Override
    boolean isAdmin(ServerPlayer p) {
        return GameAccess.isOwner(server, p) || GameAccess.isGameMaster(p);
    }

    // 按外部权限桥接、平台原生权限与默认策略的优先级裁决指令权限
    @Override
    boolean checkPermission(ServerPlayer p, DirtyPermission perm) {
        Boolean external;
        Boolean platformDecision;

        external = PermissionBridge.queryExternal(p.getUUID(), p, perm);
        if (external != null) return external;
        platformDecision = platform.checkPlatformPermission(p, perm);
        return platformDecision != null ? platformDecision : isAdmin(p) || perm.defaultAllowInMultiplayer;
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
        boolean onGround;
        boolean jumping;
        boolean canMove;
        boolean inWater;
        boolean checkFluid;
        boolean checkSnow;
        boolean hasBoots;
        boolean hasLeggings;
        ServerPlayer p = player(uuid);
        DimensionClimate dimension;
        Level level;
        AABB box;
        MotionState motion;
        LegKinematics.BlockLookup lookup;

        if (p == null) return null;
        level = p.level();
        dimension = config.dimensionClimate(GameAccess.name(level.dimension()));
        x = p.getX();
        y = p.getY();
        z = p.getZ();
        onGround = p.onGround();
        inWater = p.isInWater();
        hasBoots = GameAccess.eligibleForSlot(p.getItemBySlot(EquipmentSlot.FEET), EquipmentSlot.FEET);
        hasLeggings = GameAccess.eligibleForSlot(p.getItemBySlot(EquipmentSlot.LEGS), EquipmentSlot.LEGS);
        if (p.isDeadOrDying()) {
            return new DirtyShoeServerCore.PlayerTickInput(
                x, y, z, p.yBodyRot, p.getXRot(), 0.0f, 0.0f, onGround, false, false, false, false,
                p.isSpectator(), false, true,
                p.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG),
                p.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG),
                p.getSwimAmount(1.0f), p.getScale(), 1.0, 0.0, dimension.wet, dimension.dry, config.rain,
                false, false, hasBoots, hasLeggings, null, inWater, p.isVisuallySwimming()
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
        groundFactor = factorCache.factor(resolveGroundState(level, p));
        queryPos.set(Mth.floor(x), Mth.floor(box.maxY), Mth.floor(z));
        rain = level.isRainingAt(queryPos) ? (level.isThundering() ? Const.THUNDER_RAIN : Const.NORMAL_RAIN) : 0.0;
        checkFluid = inWater || p.isInLava() || hasWaterCauldronNearby(level, box);
        checkSnow = !p.isSpectator() && (p.isInPowderSnow || hasSnowNearby(level, box));
        canMove = !p.isPassenger() && !p.getAbilities().flying && !p.isFallFlying() && !p.isSpectator() && !p.isSleeping();
        lookup = (checkFluid || checkSnow) ? (bx, by, bz, out) -> fillMediumCell(level, bx, by, bz, out) : null;
        return new DirtyShoeServerCore.PlayerTickInput(
            x, y, z, p.yBodyRot, p.getXRot(), motion.walkPos, motion.walkSpeed,
            onGround, motion.lastJumping, p.isSprinting(), p.isSwimming(), p.isCrouching(),
            p.isSpectator(), canMove, false,
            p.isModelPartShown(PlayerModelPart.LEFT_PANTS_LEG),
            p.isModelPartShown(PlayerModelPart.RIGHT_PANTS_LEG),
            p.getSwimAmount(1.0f), p.getScale(), groundFactor, rain, dimension.wet, dimension.dry, config.rain,
            checkFluid, checkSnow, hasBoots, hasLeggings, lookup, inWater, p.isVisuallySwimming()
        );
    }

    // 获取玩家客户端语言代码
    @Override
    public String getPlayerLocale(UUID uuid) {
        ServerPlayer p = player(uuid);

        return p == null || p.clientInformation() == null ? "en_us" : p.clientInformation().language();
    }
}
