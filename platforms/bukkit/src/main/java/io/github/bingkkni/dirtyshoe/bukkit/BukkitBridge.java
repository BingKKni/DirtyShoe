package io.github.bingkkni.dirtyshoe.bukkit;

import io.github.bingkkni.dirtyshoe.api.event.StateChange;
import io.github.bingkkni.dirtyshoe.api.event.WashContext;
import io.github.bingkkni.dirtyshoe.api.event.WashDecision;
import io.github.bingkkni.dirtyshoe.api.state.PlayerSnapshot;
import io.github.bingkkni.dirtyshoe.bukkit.event.DirtyShoePlayerReadyEvent;
import io.github.bingkkni.dirtyshoe.bukkit.event.DirtyShoePlayerUnloadEvent;
import io.github.bingkkni.dirtyshoe.bukkit.event.DirtyShoeStateChangeEvent;
import io.github.bingkkni.dirtyshoe.bukkit.event.DirtyShoeWashEvent;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore.PlayerTickInput;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import java.io.IOException;
import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.logging.Level;
import org.bukkit.Bukkit;
import org.bukkit.GameMode;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.entity.Pose;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.inventory.PlayerInventory;
import org.bukkit.plugin.Plugin;

// 仅在主线程访问世界、物品和玩家
final class BukkitBridge implements DirtyShoeServerCore.ServerBridge {
    // 行走和游泳插值参数
    private static final class Const {
        static final float SPEED = 4f; // 位移换算速度
        static final float SMOOTH = 0.4f; // 摆腿速度平滑量
        static final float SWIM = 0.09f; // 俯卧插值增量
        static final double MAX_STEP = 4; // 忽略突跳位移
        static final double MIN_JUMP = 0.08; // 起跳位移门槛

        private Const() {}
    }

    // 仅保存上次采样的标量
    private static final class Motion {
        int tick = -1;
        double x;
        double y;
        double z;
        float phase;
        float speed;
        float swim;
        boolean ground;
        boolean sampled;
        boolean jumping;

        // 跳过传送位移，按水平距离平滑更新相位
        void update(Location loc, boolean onGround, boolean prone, boolean mobile, int current) {
            double distance;
            float target;

            // 同一游戏刻内的指令采样不额外推进动画
            if (current == tick) return;
            tick = current;
            // 水平位移只影响摆腿速度
            distance = sampled ? Math.hypot(loc.getX() - x, loc.getZ() - z) : 0;
            // 将有效步距映射为归一化速度
            target = mobile && distance < Const.MAX_STEP ? Math.min(1, (float) distance * Const.SPEED) : 0;
            // 平滑接近目标速度并推进相位
            speed += (target - speed) * Const.SMOOTH;
            phase += speed;
            // 按姿态逐步调整游泳插值
            swim = Math.max(0, Math.min(1, swim + (prone ? Const.SWIM : -Const.SWIM)));
            // 仅在站立转离地且高度上升时记录起跳
            jumping = mobile && ground && !onGround && loc.getY() - y > Const.MIN_JUMP;
            x = loc.getX();
            y = loc.getY();
            z = loc.getZ();
            ground = onGround;
            sampled = true;
        }
    }

    private final Plugin plugin;
    private final PlatformApi api = new PlatformApi();
    private final boolean legacy = PlatformApi.legacy(Bukkit.getBukkitVersion());
    private final Map<UUID, Motion> motions = new HashMap<>();
    final Map<UUID, Player> listening = new HashMap<>();
    DirtyShoeServerCore core;
    boolean tracking;
    int tick;
    private Settings settings;
    private Environment environment;

    // 绑定启动配置
    BukkitBridge(Plugin plugin, Settings settings) {
        this.plugin = plugin;
        this.settings = settings;
        environment = new Environment(settings.physics(), () -> core);
    }

    // 退出或切换世界时重置位移
    void reset(UUID id) {
        motions.remove(id);
    }

    // 拒绝旧连接迟到的通道事件
    void channel(Player player, String channel, boolean registered) {
        UUID id = player.getUniqueId();

        if (!DirtyShoeProtocol.Const.CHANNEL_ID.equals(channel) || Bukkit.getPlayer(id) != player) return;
        if (registered) listening.put(id, player);
        else listening.remove(id);
        core.channelChanged(id, registered);
    }

    // 加入时按当前连接重建监听状态
    void resetChannel(Player player) {
        UUID id = player.getUniqueId();

        listening.remove(id);
        if (player.getListeningPluginChannels().contains(DirtyShoeProtocol.Const.CHANNEL_ID)) listening.put(id, player);
    }

    // 只向当前在线实体发送数据
    public boolean canSend(UUID id) {
        Player player = Bukkit.getPlayer(id);

        return real(player) && listening.get(id) == player;
    }

    // 仅向当前会话下发
    public void sendToPlayer(UUID id, byte[] payload) {
        if (!canSend(id)) throw new IllegalStateException("Unavailable channel");
        Bukkit.getPlayer(id).sendPluginMessage(plugin, DirtyShoeProtocol.Const.CHANNEL_ID, payload);
    }

    // 发送带颜色的核心译文
    public void sendChatMessage(UUID id, String message) {
        Player player = Bukkit.getPlayer(id);

        if (player != null) player.sendMessage(message);
    }

    // 断开握手超时或存档不可用的玩家
    public void disconnectPlayer(UUID id, String reason) {
        Player player = Bukkit.getPlayer(id);

        if (player != null) player.kickPlayer(reason);
    }

    // 插件始终执行多人权限检查
    public boolean isMultiplayer() {
        return true;
    }

    // 使用原生管理员身份
    public boolean hasOpPermission(UUID id) {
        return isRealPlayer(id) && Bukkit.getPlayer(id).isOp();
    }

    // 对接权限插件
    public boolean hasPermission(UUID id, DirtyPermission permission) {
        Player player = Bukkit.getPlayer(id);

        if (!real(player)) return false;
        if (player.isPermissionSet(permission.node)) return player.hasPermission(permission.node);
        if (player.isPermissionSet(DirtyPermission.Const.WILDCARD_NODE)) return player.hasPermission(DirtyPermission.Const.WILDCARD_NODE);
        return player.hasPermission(permission.node);
    }

    // 返回反馈中使用的在线玩家游戏名
    public String getPlayerName(UUID id) {
        Player player = Bukkit.getPlayer(id);

        return player == null ? id.toString() : player.getName();
    }

    // 权限可见性改变时刷新客户端命令树
    public void syncCommands(UUID id) {
        Player player = Bukkit.getPlayer(id);

        if (real(player)) player.updateCommands();
    }

    // 过滤离线玩家和常见假人
    static boolean real(Player player) {
        return player != null && player.isOnline() && !player.hasMetadata("NPC");
    }

    // 使用当前在线实体核实身份
    public boolean isRealPlayer(UUID id) {
        return real(Bukkit.getPlayer(id));
    }

    // 为核心提供当前在线集合
    public Collection<UUID> getOnlinePlayers() {
        return Bukkit.getOnlinePlayers().stream().filter(BukkitBridge::real).map(Player::getUniqueId).toList();
    }

    // 以世界唯一标识隔离同环境的不同世界
    public String getDimensionKey(UUID id) {
        Player player = Bukkit.getPlayer(id);

        return player == null ? null : player.getWorld().getUID().toString();
    }

    // 返回供公开 API 使用的语义维度标识
    @Override
    public String getSemanticDimensionKey(UUID id) {
        Player player = Bukkit.getPlayer(id);

        return player == null ? null : semanticDimension(player.getWorld());
    }

    // 将 Bukkit 世界映射为稳定语义维度键
    static String semanticDimension(World world) {
        String key = PlatformApi.key(world);

        if (key != null && !key.isBlank() && key.indexOf(':') >= 0) return key;
        return switch (world.getEnvironment()) {
            case NETHER -> "minecraft:the_nether";
            case THE_END -> "minecraft:the_end";
            default -> "minecraft:overworld";
        };
    }

    // 校验当前调用是否处于 Bukkit 主线程
    @Override
    public boolean isPrimaryThread() {
        return Bukkit.isPrimaryThread();
    }

    // 静态方块覆写变动后立即清空环境倍率缓存
    @Override
    public void invalidateGroundCache() {
        environment.clearCache();
    }

    // 检查是否存在原生清洗事件监听器
    @Override
    public boolean hasPlatformWashListeners() {
        return DirtyShoeWashEvent.getHandlerList().getRegisteredListeners().length > 0;
    }

    // 在存在监听器时派发原生清洗事件并转换决策
    @Override
    public WashDecision firePlatformWash(WashContext context) {
        Player player = Bukkit.getPlayer(context.playerId());
        DirtyShoeWashEvent event;

        if (player == null || !hasPlatformWashListeners()) return WashDecision.Const.DEFAULT;
        event = new DirtyShoeWashEvent(player, context);
        Bukkit.getPluginManager().callEvent(event);
        return event.isCancelled() ? WashDecision.Const.CANCEL : WashDecision.scale(event.getMultiplier());
    }

    // 检查是否存在原生状态变化事件监听器
    @Override
    public boolean hasPlatformStateListeners() {
        return DirtyShoeStateChangeEvent.getHandlerList().getRegisteredListeners().length > 0;
    }

    // 在存在监听器时派发原生状态变化事件
    @Override
    public void firePlatformStateChange(StateChange change) {
        Player player = Bukkit.getPlayer(change.current().playerId());

        if (player == null || !hasPlatformStateListeners()) return;
        Bukkit.getPluginManager().callEvent(new DirtyShoeStateChangeEvent(player, change));
    }

    // 检查是否存在原生玩家就绪事件监听器
    @Override
    public boolean hasPlatformReadyListeners() {
        return DirtyShoePlayerReadyEvent.getHandlerList().getRegisteredListeners().length > 0;
    }

    // 在存在监听器时派发原生玩家就绪事件
    @Override
    public void firePlatformPlayerReady(UUID playerId, PlayerSnapshot snapshot) {
        Player player = Bukkit.getPlayer(playerId);

        if (player == null || !hasPlatformReadyListeners()) return;
        Bukkit.getPluginManager().callEvent(new DirtyShoePlayerReadyEvent(player, snapshot));
    }

    // 检查是否存在原生玩家卸载事件监听器
    @Override
    public boolean hasPlatformUnloadListeners() {
        return DirtyShoePlayerUnloadEvent.getHandlerList().getRegisteredListeners().length > 0;
    }

    // 在存在监听器时派发原生玩家卸载事件
    @Override
    public void firePlatformPlayerUnload(UUID playerId) {
        if (!hasPlatformUnloadListeners()) return;
        Bukkit.getPluginManager().callEvent(new DirtyShoePlayerUnloadEvent(playerId, Bukkit.getPlayer(playerId)));
    }

    // 为基础服距离对账提供位置
    public double[] getPlayerPos(UUID id) {
        Player player = Bukkit.getPlayer(id);
        Location loc;

        if (player == null) return null;
        loc = player.getLocation();
        return new double[]{loc.getX(), loc.getY(), loc.getZ()};
    }

    // 按核心槽位顺序读取装备
    public String[] getEquippedArmorIds(UUID id) {
        PlayerInventory inventory = Bukkit.getPlayer(id).getInventory();

        return new String[]{ArmorItems.id(inventory.getBoots(), EquipmentSlot.FEET),
            ArmorItems.id(inventory.getLeggings(), EquipmentSlot.LEGS)};
    }

    // 首次沾染时分配标识
    public String assignArmorId(UUID id, int slot) {
        return ArmorItems.edit(core, Bukkit.getPlayer(id), slot, true);
    }

    // 洗净后移除标识
    public boolean clearArmorId(UUID id, int slot) {
        return ArmorItems.edit(core, Bukkit.getPlayer(id), slot, false) != null;
    }

    // 将公开实体姿态与环境转换为核心输入
    public PlayerTickInput samplePlayer(UUID id) {
        int pants;
        boolean ground;
        boolean spectator;
        boolean mobile;
        boolean prone;
        Player player = Bukkit.getPlayer(id);
        PlayerInventory inventory;
        Location loc;
        World world;
        Motion motion;
        DirtyShoeConfig.DimensionClimate climate;

        if (!real(player)) return null;
        loc = player.getLocation();
        world = player.getWorld();
        inventory = player.getInventory();
        ground = player.isOnGround();
        spectator = player.getGameMode() == GameMode.SPECTATOR;
        mobile = !spectator && !player.isInsideVehicle() && !player.isFlying() && !player.isGliding() && !player.isSleeping();
        prone = player.getPose() == Pose.SWIMMING;
        motion = motions.computeIfAbsent(id, ignored -> new Motion());
        motion.update(loc, ground, prone, mobile, tick);
        pants = api.pants(player);
        climate = environment.climate(world);
        // 解包左右裤腿开关，介质查询由核心按投影格缓存
        return new PlayerTickInput(loc.getX(), loc.getY(), loc.getZ(), PlatformApi.yaw(player, loc.getYaw()), loc.getPitch(),
            motion.phase, motion.speed, ground, motion.jumping, player.isSprinting(), player.isSwimming(), player.isSneaking(),
            spectator, mobile, player.isDead(), (pants & 1) != 0, (pants & 2) != 0, motion.swim, PlatformApi.scale(player),
            environment.ground(loc), Environment.rain(world, new Location(world, loc.getX(), player.getBoundingBox().getMaxY(), loc.getZ()), PlatformApi.raining(player)), climate.wet, climate.dry, getConfig().rain, getConfig().actions,
            !spectator, !spectator, ArmorItems.slot(inventory.getBoots()) == EquipmentSlot.FEET,
            ArmorItems.slot(inventory.getLeggings()) == EquipmentSlot.LEGS,
            (x, y, z, cell) -> environment.fill(world, x, y, z, cell), player.isInWater(), prone, player.getFireTicks() > 0);
    }

    // 读取客户端语言
    public String getPlayerLocale(UUID id) {
        Player player = Bukkit.getPlayer(id);

        return player == null ? getServerLocale() : player.getLocale();
    }

    // 固定语言模式读取服务器配置
    public String getServerLocale() {
        return getConfig().serverLocale;
    }

    // 输出运行状态
    public void logInfo(String message) {
        plugin.getLogger().info(message);
    }

    // 保留异常上下文
    public void logWarn(String message, Throwable error) {
        plugin.getLogger().log(Level.WARNING, message, error);
    }

    // 同时支持跟踪和取消跟踪时启用
    public boolean usesTrackingEvents() {
        return tracking;
    }

    // 选择当前版本的模型支点
    public boolean legacyCrouchPivot() {
        return legacy;
    }

    // 无客户端选项接口时保留协议遮罩
    public boolean usesSkinMaskParts() {
        return api.useMask();
    }

    // 确认所有文件通过校验后同步切换
    public boolean reloadConfig() {
        Settings next;

        try {
            next = Settings.read(plugin.getDataFolder().toPath());
            if (!next.database().equals(settings.database()) || !next.redis().equals(settings.redis())) {
                logInfo("Storage and Redis changes require a restart.");
            }
            settings = next;
            environment = new Environment(next.physics(), () -> core);
            return true;
        } catch (IOException | RuntimeException ex) {
            logWarn("Cannot reload configuration", ex);
            return false;
        }
    }

    // 使用当前语言快照
    public ServerI18n getI18n() {
        return settings.messages();
    }

    // 提供当前已校验配置
    public DirtyShoeConfig getConfig() {
        return settings.physics();
    }
}
