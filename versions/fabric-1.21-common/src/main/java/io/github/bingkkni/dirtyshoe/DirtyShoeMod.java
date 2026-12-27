package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServerCommands;
import io.github.bingkkni.dirtyshoe.server.FabricServerPlatform;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.EntityTrackingEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;

// Fabric 1.21 公共与服务端入口，禁止引用任何客户端类以保证专用服务端安全加载
public final class DirtyShoeMod implements ModInitializer {
    // 注册双向网络通道与全部服务端生命周期、玩家连接、死亡重生和 tick 事件
    @Override
    public void onInitialize() {
        PayloadTypeRegistry.playS2C().register(DirtyShoePayload.TYPE, DirtyShoePayload.S2C_CODEC);
        PayloadTypeRegistry.playC2S().register(DirtyShoePayload.TYPE, DirtyShoePayload.C2S_CODEC);
        ServerPlayNetworking.registerGlobalReceiver(DirtyShoePayload.TYPE, (payload, context) -> {
            DirtyShoeServer adapter = DirtyShoeServer.get(context.server());
            if (adapter != null) adapter.onPayload(context.player(), payload.data());
        });
        CommandRegistrationCallback.EVENT.register((dispatcher, registry, selection) ->
            DirtyShoeServerCommands.register(dispatcher, selection));
        ServerLifecycleEvents.SERVER_STARTING.register(server -> DirtyShoeServer.start(server, FabricServerPlatform.INSTANCE));
        ServerLifecycleEvents.END_DATA_PACK_RELOAD.register((server, resources, success) -> {
            if (success) DirtyShoeServer.reloadRules(server);
        });
        ServerLifecycleEvents.BEFORE_SAVE.register((server, flush, force) -> {
            DirtyShoeServer adapter = DirtyShoeServer.get(server);
            if (adapter != null) adapter.core.saveDirty();
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(DirtyShoeServer::stop);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            DirtyShoeServer adapter = DirtyShoeServer.get(server);
            if (adapter != null) adapter.join(handler.player);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            DirtyShoeServer adapter = DirtyShoeServer.get(server);
            if (adapter != null) adapter.leave(handler.player);
        });
        EntityTrackingEvents.START_TRACKING.register((trackedEntity, player) -> {
            DirtyShoeServer adapter;

            if (trackedEntity instanceof ServerPlayer target) {
                adapter = DirtyShoeServer.get(player.level().getServer());
                if (adapter != null) adapter.core.onStartTracking(player.getUUID(), target.getUUID());
            }
        });
        EntityTrackingEvents.STOP_TRACKING.register((trackedEntity, player) -> {
            DirtyShoeServer adapter;

            if (trackedEntity instanceof ServerPlayer target) {
                adapter = DirtyShoeServer.get(player.level().getServer());
                if (adapter != null) adapter.core.onStopTracking(player.getUUID(), target.getUUID());
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            DirtyShoeServer adapter = DirtyShoeServer.get(server);
            if (adapter != null) adapter.tick();
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            DirtyShoeServer adapter = DirtyShoeServer.get(newPlayer.level().getServer());
            // 仅处理死亡后的真正重生，跳过通关末地返回传送门（alive == true）
            if (adapter != null && !alive) adapter.respawn(newPlayer);
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            DirtyShoeServer adapter;

            if (entity instanceof ServerPlayer player) {
                adapter = DirtyShoeServer.get(player.level().getServer());
                if (adapter != null && adapter.isRealPlayer(player.getUUID())) {
                    adapter.core.onPlayerDeath(player.getUUID());
                }
            }
        });
    }
}
