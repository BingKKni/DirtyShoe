package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.core.server.DirtyShoeServerCore;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.core.storage.WorldDirtyStorage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// 各版本共用的服务端权限、地表规则与护甲身份管理
public abstract class ServerAdapter implements DirtyShoeServerCore.ServerBridge {
    private static final Logger LOG = LoggerFactory.getLogger("DirtyShoe/Server"); // 服务端日志记录器

    private final Path configDir;
    private ServerI18n i18n = ServerI18n.DEFAULT;
    final MinecraftServer server;
    final DirtyShoeConfig config;
    final GroundFactors factorCache;
    final ArmorIdTracker armorIds = new ArmorIdTracker();
    public final DirtyShoeServerCore core;
    int serverTicks;
    boolean inTick;

    // 配置、护甲索引与存储始终按服务器实例隔离
    ServerAdapter(MinecraftServer server, Path configDir) {
        this.server = server;
        this.configDir = configDir;
        this.config = DirtyShoeConfig.load(configDir, this::logWarn);
        try {
            i18n = ServerI18n.load(configDir);
        } catch (IOException | RuntimeException ex) {
            logWarn("Unable to load DirtyShoe messages", ex);
        }
        this.core = new DirtyShoeServerCore(this, new WorldDirtyStorage(server.getWorldPath(LevelResource.ROOT), this::logWarn));
        this.factorCache = new GroundFactors(config, this.core::customGroundFactor);
    }

    // 仅在服务端主线程查找仍存活的实例并同步刷新配置和方块标签缓存
    public static CompletableFuture<Boolean> reloadRules(MinecraftServer server) {
        return CompletableFuture.supplyAsync(() -> {
            ServerAdapter adapter = DirtyShoeServer.get(server);

            return adapter != null && adapter.reloadConfig();
        }, server);
    }

    // 提供当前服务器的消息覆写
    @Override
    public final ServerI18n getI18n() {
        return i18n;
    }

    // 数据包标签变化时即使配置失败也要作废倍率缓存
    @Override
    public final boolean reloadConfig() {
        factorCache.clear();
        return reloadFiles(configDir, config, messages -> i18n = messages, this::logWarn);
    }

    // 校验当前调用是否位于 Minecraft 服务端主线程
    @Override
    public final boolean isPrimaryThread() {
        return server.isSameThread();
    }

    // 公开 API 注册或注销静态方块倍率后立即失效缓存
    @Override
    public final void invalidateGroundCache() {
        factorCache.clear();
    }

    // 两份文件分别提交，损坏的一方保留旧值并报告整体重载失败
    static boolean reloadFiles(Path directory, DirtyShoeConfig config, Consumer<ServerI18n> publish,
                               BiConsumer<String, Throwable> warning) {
        boolean loaded = config.reload(directory, warning);

        try {
            publish.accept(ServerI18n.load(directory));
        } catch (IOException | RuntimeException ex) {
            warning.accept("Unable to reload DirtyShoe messages", ex);
            return false;
        }
        return loaded;
    }

    // 只有无流体的薄层覆盖物才覆盖实际支撑面，忽略脚边的草丛和花朵
    public static BlockState resolveGroundState(Level level, Player player) {
        BlockState feet = level.getBlockState(player.blockPosition());

        if (!feet.isAir() && feet.getFluidState().isEmpty() && isThinSurface(feet)) return feet;
        return level.getBlockState(player.getOnPos());
    }

    // 通过注册名兼容各版本新增的地毯和落叶
    private static boolean isThinSurface(BlockState state) {
        String path;

        if (state.is(BlockTags.WOOL_CARPETS) || state.is(Blocks.MOSS_CARPET) || state.is(Blocks.SNOW)) return true;
        path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();
        return path.equals("carpet") || path.endsWith("_carpet") || path.equals("leaf_litter") || path.equals("sculk_vein");
    }

    // 服务端权威计算使用同一份可重载配置
    @Override
    public final DirtyShoeConfig getConfig() {
        return config;
    }

    // 按 UUID 查找已入表的在线玩家
    final ServerPlayer player(UUID uuid) {
        return server.getPlayerList().getPlayer(uuid);
    }

    // 收集当前全部在线真人玩家
    @Override
    public final Collection<UUID> getOnlinePlayers() {
        List<UUID> result = new ArrayList<>();

        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            if (isRealPlayer(player.getUUID())) result.add(player.getUUID());
        }
        return result;
    }

    // 已对外开放的集成服务器也按多人权限裁决
    @Override
    public final boolean isMultiplayer() {
        return server.isDedicatedServer() || server.isPublished();
    }

    // 通过当前版本的房主与管理员接口判定特权
    abstract boolean isAdmin(ServerPlayer player);

    // 按加载器既定优先级查询外部授权、平台权限和节点默认值
    abstract boolean checkPermission(ServerPlayer player, DirtyPermission permission);

    // 首次下发指令树时玩家可能尚未入表，直接使用指令源实体且不跨服授权
    public final boolean canUseCommand(ServerPlayer player, DirtyPermission permission) {
        return player != null && permission != null && player.level().getServer() == server
            && (!isMultiplayer() || checkPermission(player, permission));
    }

    // 隔离不同游戏版本的非玩家管理员命令权限接口
    abstract boolean canManageSource(CommandSourceStack source);

    // 为选择器求值创建临时来源，不改变玩家实体自身权限
    abstract CommandSourceStack selectorSource(CommandSourceStack source);

    // 返回当前在线玩家的游戏名
    @Override
    public final String getPlayerName(UUID uuid) {
        ServerPlayer target = player(uuid);

        return target == null ? uuid.toString() : target.getName().getString();
    }

    // 通过原版命令管理器刷新客户端指令树
    @Override
    public final void syncCommands(UUID uuid) {
        ServerPlayer target = player(uuid);

        if (target != null) server.getCommands().sendCommands(target);
    }

    // 核心执行时重新查找在线实体并检查管理员权限
    @Override
    public final boolean hasOpPermission(UUID uuid) {
        ServerPlayer player = player(uuid);

        return player != null && isAdmin(player);
    }

    // 核心执行与命令树使用相同的权限规则
    @Override
    public final boolean hasPermission(UUID uuid, DirtyPermission permission) {
        return canUseCommand(player(uuid), permission);
    }

    // 在握手与物理步进前统一检查护甲，避免按玩家重复执行全服去重
    public final void tick() {
        serverTicks++;
        inTick = true;
        try {
            armorIds.update(this);
            tickPlayers();
            core.tick();
        } finally {
            inTick = false;
        }
    }

    // 处理平台延迟加入与跨维度事件
    abstract void tickPlayers();

    // 穿戴件撞号时保留原件，清除复制件的重复标识
    void separateEquipped(ItemStack stack) {
        DirtyShoeServer.removeArmorId(stack);
    }

    // 在指令、加入或重生读取护甲前也要排除同一时刻的穿戴冲突
    @Override
    public final String[] getEquippedArmorIds(UUID uuid) {
        String[] result = new String[2];
        ServerPlayer player = player(uuid);

        if (player == null) return result;
        if (!inTick) armorIds.update(this);
        result[DirtyShoeServerCore.Slot.BOOTS] = equippedId(player, EquipmentSlot.FEET);
        result[DirtyShoeServerCore.Slot.LEGGINGS] = equippedId(player, EquipmentSlot.LEGS);
        return result;
    }

    // 只读取与当前穿戴槽匹配的护甲标识
    private static String equippedId(ServerPlayer player, EquipmentSlot slot) {
        ItemStack stack = player.getItemBySlot(slot);

        if (!DirtyShoeServer.eligibleForSlot(stack, slot)) return null;
        return ArmorIdTracker.validId(DirtyShoeServer.armorId(stack));
    }

    // 将核心槽位映射为有效穿戴件，拒绝未识别的槽位和不匹配的物品
    private static ItemStack equippedStack(ServerPlayer player, int slot) {
        EquipmentSlot target = switch (slot) {
            case DirtyShoeServerCore.Slot.BOOTS -> EquipmentSlot.FEET;
            case DirtyShoeServerCore.Slot.LEGGINGS -> EquipmentSlot.LEGS;
            default -> null;
        };
        ItemStack stack;

        if (target == null) return null;
        stack = player.getItemBySlot(target);
        return DirtyShoeServer.eligibleForSlot(stack, target) ? stack : null;
    }

    // 仅在穿戴件首次沾污时懒分配标识
    @Override
    public final String assignArmorId(UUID uuid, int slot) {
        String id;
        ServerPlayer player = player(uuid);
        ItemStack stack;

        if (player == null || !isRealPlayer(uuid)) return null;
        stack = equippedStack(player, slot);
        if (stack == null) return null;
        id = ArmorIdTracker.validId(DirtyShoeServer.armorId(stack));
        if (id != null) return core.isArmorUnavailable(id) ? null : id;
        id = core.newArmorId();
        if (id == null) return null;
        DirtyShoeServer.writeArmorId(stack, id);
        syncInventory(player);
        return id;
    }

    // 穿戴护甲洗净时移除其标识并同步槽位
    @Override
    public final boolean clearArmorId(UUID uuid, int slot) {
        String id;
        ServerPlayer player = player(uuid);
        ItemStack stack;

        if (player == null || !isRealPlayer(uuid)) return false;
        stack = equippedStack(player, slot);
        if (stack == null) return false;
        id = ArmorIdTracker.validId(DirtyShoeServer.armorId(stack));
        if (id == null || core.isArmorUnavailable(id) || !DirtyShoeServer.removeArmorId(stack)) return false;
        syncInventory(player);
        return true;
    }

    // 将护甲标签变化通知背包与当前容器
    static void syncInventory(ServerPlayer player) {
        player.getInventory().setChanged();
        player.containerMenu.broadcastChanges();
    }

    // 输出服务端普通日志
    @Override
    public final void logInfo(String message) {
        LOG.info(message);
    }

    // 输出服务端警告与异常日志
    @Override
    public final void logWarn(String message, Throwable error) {
        LOG.warn(message, error);
    }
}
