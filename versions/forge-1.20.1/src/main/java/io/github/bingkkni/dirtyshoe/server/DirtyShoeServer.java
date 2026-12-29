package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.PermissionBridge;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.DimensionClimate;
import io.github.bingkkni.dirtyshoe.network.DirtyShoeNetwork;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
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
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LayeredCauldronBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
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

// Forge 1.20.1 权威服务端适配器，严格隔离客户端类并独立完成环境采样与护甲 ID 生命周期管理
public final class DirtyShoeServer extends ServerAdapter {
    // 护甲标签、采样阈值、雨量与方块/群系标签常量
    public static final class Const {
        public static final String ARMOR_ID_KEY = "dirtyshoe_id"; // 写入脏护甲根 NBT 的唯一 ID 键名
        public static final int MAX_SCAN_SPAN = 16; // 单轴允许粗扫介质的最大方块跨度
        public static final double JUMP_MIN_DELTA_Y = 0.02; // 判定起跳的最小离地纵向上升量
        public static final double RAIN_NORMAL = 0.75; // 普通降雨环境强度
        public static final double RAIN_THUNDER = 1.0; // 雷暴降雨环境强度
        public static final float WALK_SPEED_SCALE = 4.0f; // 水平步距折算目标摆腿速度系数
        public static final float WALK_SPEED_LERP = 0.4f; // 摆腿速度逐 tick 平滑插值系数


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

    private static final Map<MinecraftServer, DirtyShoeServer> INSTANCES = new IdentityHashMap<>(); // 运行中服务端适配器映射表
    private static final EnumMap<DirtyPermission, PermissionNode<Boolean>> PERMISSION_NODES = createPermissionNodes(); // 权限节点查表

    private final BlockPos.MutableBlockPos samplePos = new BlockPos.MutableBlockPos();
    private final Map<UUID, String> dimensions = new HashMap<>();
    private final Map<UUID, MotionState> motions = new HashMap<>();

    // 绑定服务端实例，加载配置文件并初始化权威核心与世界存储
    private DirtyShoeServer(MinecraftServer server) {
        super(server, FMLPaths.CONFIGDIR.get());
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
        bus.addListener((OnDatapackSyncEvent event) -> {
            // 单个玩家入服同步不代表服务端重载
            if (event.getPlayer() == null) reloadRules(event.getPlayerList().getServer());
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
            adapter.factorCache.clear();
        }
    }

    // 玩家登入时执行重复 ID 清理、记录维度并创建权威会话
    public void join(ServerPlayer player) {
        UUID uuid = player.getUUID();

        armorIds.forget(uuid);
        if (!isRealPlayer(uuid)) return;
        dimensions.put(uuid, getDimensionKey(uuid));
        motions.remove(uuid);
        core.onPlayerJoin(uuid);
    }

    // 玩家登出时清理辅助状态并通知核心提交离场快照
    public void leave(ServerPlayer player) {
        UUID uuid = player.getUUID();

        armorIds.forget(uuid);
        dimensions.remove(uuid);
        motions.remove(uuid);
        core.onPlayerLeave(uuid);
    }

    // 仅将当前连接的上行负载交由核心解码并验证握手
    public void onPayload(ServerPlayer player, byte[] data) {
        UUID uuid = player.getUUID();

        if (player(uuid) == player) core.onPayload(uuid, data);
    }

    // 玩家死亡重生后重置运动学状态并通知核心恢复会话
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

        for (UUID uuid : getOnlinePlayers()) {
            dimension = getDimensionKey(uuid);
            old = dimensions.put(uuid, dimension);
            if (old != null && !old.equals(dimension)) {
                motions.remove(uuid);
                core.onDimensionChanged(uuid);
            }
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
    static boolean eligibleForSlot(ItemStack stack, EquipmentSlot slot) {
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

    // 将核心分配的护甲标识写入物品根标签
    static void writeArmorId(ItemStack stack, String id) {
        stack.getOrCreateTag().putString(Const.ARMOR_ID_KEY, id);
    }

    // 从物品移除护甲唯一 ID，若 NBT 变空则彻底置空还原为纯净物品
    static boolean removeArmorId(ItemStack stack) {
        CompoundTag tag = stack.getTag();

        if (tag == null || !tag.contains(Const.ARMOR_ID_KEY)) return false;
        tag.remove(Const.ARMOR_ID_KEY);
        if (tag.isEmpty()) stack.setTag(null);
        return true;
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

    // 选择当前原版模型对应的潜行腿部支点
    @Override
    public boolean legacyCrouchPivot() {
        return true;
    }

    // 选择器按本模组权限解析，其他执行行为仍使用原始来源
    @Override
    CommandSourceStack selectorSource(CommandSourceStack source) {
        return source.withPermission(2);
    }

    // 允许具有原版管理权限的非玩家来源执行目标设置
    @Override
    boolean canManageSource(CommandSourceStack source) {
        return source.hasPermission(2);
    }

    // 判断传入实体是否为单人房主或具备管理员权限
    @Override
    boolean isAdmin(ServerPlayer p) {
        return server.isSingleplayerOwner(p.getGameProfile()) || p.hasPermissions(2);
    }

    // 按外部权限桥接、Forge 权限 API 与默认策略裁决权限
    @Override
    boolean checkPermission(ServerPlayer p, DirtyPermission perm) {
        Boolean ext;
        PermissionNode<Boolean> node;

        ext = PermissionBridge.queryExternal(p.getUUID(), p, perm);
        if (ext != null) return ext;
        node = PERMISSION_NODES.get(perm);
        // 混合端或特殊生命周期可能无活跃权限处理器，调用前判空
        if (node != null && PermissionAPI.getActivePermissionHandler() != null) {
            return Boolean.TRUE.equals(PermissionAPI.getPermission(p, node));
        }
        return isAdmin(p) || perm.defaultAllowInMultiplayer;
    }

    // 异版握手仅由核心回送版本通告，代理缺失协商记录时仍须排除传输版本冲突
    @Override
    public boolean canSend(UUID uuid) {
        ServerPlayer p = player(uuid);

        if (!isRealPlayer(uuid)) return false;
        return core.hasValidClientHello(uuid) || core.isProtocolMismatch(uuid)
            ? DirtyShoeNetwork.compatible(p.connection.connection)
            : DirtyShoeNetwork.available(p.connection.connection);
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
        ServerLevel level;
        MotionState motion;
        AABB box;
        LegKinematics.BlockLookup lookup;

        if (p == null || !isRealPlayer(uuid)) return null;
        level = p.serverLevel();
        dimension = config.dimensionClimate(level.dimension().location().toString());
        x = p.getX();
        y = p.getY();
        z = p.getZ();
        onGround = p.onGround();
        inWater = p.isInWater();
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
                        && !inWater && !p.isInLava() && !p.onClimbable()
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
        groundFactor = factorCache.factor(resolveGroundState(level, p));
        box = p.getBoundingBox();
        samplePos.set(Mth.floor(x), Mth.floor(box.maxY), Mth.floor(z));
        rain = level.isRainingAt(samplePos) ? (level.isThundering() ? Const.RAIN_THUNDER : Const.RAIN_NORMAL) : 0.0;
        canMove = !p.isPassenger() && !p.getAbilities().flying && !p.isFallFlying()
            && !p.isSpectator() && !p.isSleeping();
        checkFluid = inWater || p.isInLava() || hasWaterCauldronNearby(level, box);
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
            groundFactor, rain, dimension.wet, dimension.dry, config.rain,
            checkFluid, checkSnow, hasBoots, hasLeggings, lookup, inWater, p.isVisuallySwimming()
        );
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
}
