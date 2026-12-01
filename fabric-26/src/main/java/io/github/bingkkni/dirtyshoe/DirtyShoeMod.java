package io.github.bingkkni.dirtyshoe;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerPlayer;

public final class DirtyShoeMod implements ModInitializer {
    @Override public void onInitialize() {
        PayloadTypeRegistry.clientboundPlay().register(DirtyShoePayload.TYPE, DirtyShoePayload.CODEC);
        PayloadTypeRegistry.serverboundPlay().register(DirtyShoePayload.TYPE, DirtyShoePayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(DirtyShoePayload.TYPE, (payload, context) -> {
            var adapter = DirtyShoeServer.get(context.server());
            if (adapter != null) adapter.onPayload(context.player(), payload.data());
        });
        ServerLifecycleEvents.SERVER_STARTING.register(DirtyShoeServer::start);
        ServerLifecycleEvents.BEFORE_SAVE.register((server, flush, force) -> {
            var adapter = DirtyShoeServer.get(server);
            if (adapter != null) adapter.core.saveAll();
        });
        ServerLifecycleEvents.SERVER_STOPPING.register(DirtyShoeServer::stop);
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> {
            var adapter = DirtyShoeServer.get(server);
            if (adapter != null) adapter.join(handler.player);
        });
        ServerPlayConnectionEvents.DISCONNECT.register((handler, server) -> {
            var adapter = DirtyShoeServer.get(server);
            if (adapter != null) adapter.leave(handler.player);
        });
        ServerTickEvents.END_SERVER_TICK.register(server -> {
            var adapter = DirtyShoeServer.get(server);
            if (adapter != null) adapter.tick();
        });
        ServerPlayerEvents.AFTER_RESPAWN.register((oldPlayer, newPlayer, alive) -> {
            var adapter = DirtyShoeServer.get(newPlayer.level().getServer());
            if (adapter != null && !alive) adapter.respawn(newPlayer);
        });
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer player) {
                var adapter = DirtyShoeServer.get(player.level().getServer());
                if (adapter != null && adapter.isRealPlayer(player.getUUID())) adapter.core.onPlayerDeath(player.getUUID());
            }
        });
    }
}
