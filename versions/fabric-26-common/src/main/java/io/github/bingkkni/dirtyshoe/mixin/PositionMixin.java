package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class PositionMixin {
    // Run after the packet's thread check, but before it replaces the old player.
    // Proxy switches may clear KEEP_ENTITY_DATA even though the player never died.
    @Inject(method = "handleRespawn", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;commonPlayerSpawnInfo()Lnet/minecraft/network/protocol/game/CommonPlayerSpawnInfo;"))
    private void dirtyshoe$respawn(ClientboundRespawnPacket packet, CallbackInfo ci) {
        var player = net.minecraft.client.Minecraft.getInstance().player;
        if (player != null && player.isDeadOrDying()) DirtyShoeClient.reset("respawn after death");
    }
    @Inject(method = {"handleMovePlayer", "handleRespawn"}, at = @At("RETURN"))
    private void dirtyshoe$teleport(CallbackInfo ci) {
        var engine = DirtyShoeClient.engine(); if (engine != null) engine.teleport();
    }
}
