package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.GameAccess;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import java.nio.file.Path;
import java.util.EnumMap;
import java.util.Map;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.util.FakePlayer;
import net.neoforged.neoforge.event.OnDatapackSyncEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.level.LevelEvent;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.network.PacketDistributor;
import net.neoforged.neoforge.server.permission.PermissionAPI;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;
import net.neoforged.neoforge.server.permission.nodes.PermissionTypes;

// NeoForge 1.21 服务端平台桥接与事件总线注册器
public final class NeoForgeServerPlatform implements ServerPlatform {
    public static final NeoForgeServerPlatform INSTANCE = new NeoForgeServerPlatform(); // 单例平台适配器
    private static final Map<DirtyPermission, PermissionNode<Boolean>> PERMISSION_NODES = createPermissionNodes(); // 权限节点查表

    private NeoForgeServerPlatform() {}

    // 为全部 DirtyPermission 枚举值构建 NeoForge 布尔权限节点及默认解析回退
    private static Map<DirtyPermission, PermissionNode<Boolean>> createPermissionNodes() {
        Map<DirtyPermission, PermissionNode<Boolean>> map = new EnumMap<>(DirtyPermission.class);

        for (DirtyPermission perm : DirtyPermission.values()) {
            map.put(perm, new PermissionNode<>(
                "dirtyshoe",
                perm.id,
                PermissionTypes.BOOLEAN,
                (player, id, ctx) -> perm.defaultAllowInMultiplayer
                    || (player != null && GameAccess.isGameMaster(player))
            ));
        }
        return map;
    }

    // 向 NeoForge 全局游戏事件总线注册权限收集、存档、连接、死亡重生与服务端 tick 监听器
    public static void registerEvents(IEventBus bus) {
        bus.addListener(PermissionGatherEvent.Nodes.class, event -> {
            for (PermissionNode<Boolean> node : PERMISSION_NODES.values()) event.addNodes(node);
        });
        bus.addListener(RegisterCommandsEvent.class, event ->
            DirtyShoeServerCommands.register(event.getDispatcher(), event.getCommandSelection()));
        bus.addListener(ServerStartingEvent.class, event -> DirtyShoeServer.start(event.getServer(), INSTANCE));
        bus.addListener(ServerStoppingEvent.class, event -> DirtyShoeServer.stop(event.getServer()));
        bus.addListener(OnDatapackSyncEvent.class, event -> {
            // 单个玩家入服同步不代表服务端重载
            if (event.getPlayer() == null) DirtyShoeServer.reloadRules(event.getPlayerList().getServer());
        });
        bus.addListener(LevelEvent.Save.class, event -> {
            if (event.getLevel() instanceof ServerLevel level && level.dimension().equals(Level.OVERWORLD)) {
                DirtyShoeServer adapter = DirtyShoeServer.get(level.getServer());
                if (adapter != null) adapter.core.saveDirty();
            }
        });
        bus.addListener(PlayerEvent.PlayerLoggedInEvent.class, event -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                DirtyShoeServer adapter = DirtyShoeServer.get(player.level().getServer());
                if (adapter != null) adapter.join(player);
            }
        });
        bus.addListener(PlayerEvent.PlayerLoggedOutEvent.class, event -> {
            if (event.getEntity() instanceof ServerPlayer player && !(player instanceof FakePlayer)) {
                DirtyShoeServer adapter = DirtyShoeServer.get(player.level().getServer());
                if (adapter != null) adapter.leave(player);
            }
        });
        bus.addListener(PlayerEvent.PlayerRespawnEvent.class, event -> {
            // 仅处理死亡重生，跳过通关末地返回（isEndConquered == true）
            if (!event.isEndConquered() && event.getEntity() instanceof ServerPlayer player) {
                DirtyShoeServer adapter = DirtyShoeServer.get(player.level().getServer());
                if (adapter != null) adapter.respawn(player);
            }
        });
        bus.addListener(PlayerEvent.PlayerChangedDimensionEvent.class, event -> {
            if (event.getEntity() instanceof ServerPlayer player) {
                DirtyShoeServer adapter = DirtyShoeServer.get(player.level().getServer());
                if (adapter != null) adapter.onDimensionChanged(player);
            }
        });
        bus.addListener(PlayerEvent.StartTracking.class, event -> {
            DirtyShoeServer adapter;

            if (event.getEntity() instanceof ServerPlayer player && event.getTarget() instanceof ServerPlayer target) {
                adapter = DirtyShoeServer.get(player.level().getServer());
                if (adapter != null) adapter.core.onStartTracking(player.getUUID(), target.getUUID());
            }
        });
        bus.addListener(PlayerEvent.StopTracking.class, event -> {
            DirtyShoeServer adapter;

            if (event.getEntity() instanceof ServerPlayer player && event.getTarget() instanceof ServerPlayer target) {
                adapter = DirtyShoeServer.get(player.level().getServer());
                if (adapter != null) adapter.core.onStopTracking(player.getUUID(), target.getUUID());
            }
        });
        // 以 LOWEST 优先级监听死亡事件，确保免死图腾或其他模组取消死亡时不会误清玩家脏污
        bus.addListener(EventPriority.LOWEST, LivingDeathEvent.class, event -> {
            if (!event.isCanceled() && event.getEntity() instanceof ServerPlayer player) {
                DirtyShoeServer adapter = DirtyShoeServer.get(player.level().getServer());
                if (adapter != null && adapter.isRealPlayer(player.getUUID())) {
                    adapter.core.onPlayerDeath(player.getUUID());
                }
            }
        });
        bus.addListener(ServerTickEvent.Post.class, event -> {
            DirtyShoeServer adapter = DirtyShoeServer.get(event.getServer());
            if (adapter != null) adapter.tick();
        });
    }

    // 返回 NeoForge FML 提供的配置目录路径
    @Override
    public Path configDir() {
        return FMLPaths.CONFIGDIR.get();
    }

    // 通过 NeoForge FakePlayer 基类与底层连接完整性过滤假人实体
    @Override
    public boolean isFakePlayer(ServerPlayer player) {
        return player instanceof FakePlayer || player.connection == null || player.connection.getConnection() == null;
    }

    // 通过 NeoForge PermissionAPI 查询注册的权限节点结果
    @Override
    public Boolean checkPlatformPermission(ServerPlayer player, DirtyPermission permission) {
        PermissionNode<Boolean> node = PERMISSION_NODES.get(permission);

        return node == null ? null : Boolean.TRUE.equals(PermissionAPI.getPermission(player, node));
    }

    // 检查玩家网络连接是否已协商 DirtyShoe 自定义通道
    @Override
    public boolean canSend(ServerPlayer player) {
        return player.connection.hasChannel(DirtyShoePayload.TYPE);
    }

    // 通过 NeoForge PacketDistributor 向单个玩家发送协议字节包
    @Override
    public void sendToPlayer(ServerPlayer player, byte[] payload) {
        PacketDistributor.sendToPlayer(player, new DirtyShoePayload(payload));
    }

    // NeoForge 的 PlayerLoggedInEvent 触发时玩家已入表，可直接发起握手
    @Override
    public boolean deferJoinUntilTick() {
        return false;
    }
}
