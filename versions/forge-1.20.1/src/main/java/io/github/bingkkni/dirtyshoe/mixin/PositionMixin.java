package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public abstract class PositionMixin {
    @Inject(method = "handleRespawn", at = @At("HEAD"))
    private void dirtyshoe$respawn(ClientboundRespawnPacket packet, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.isSameThread() && mc.player != null && mc.player.isDeadOrDying()) {
            DirtyShoeClient.reset("respawn after death");
        }
    }

    @Inject(method = {"handleMovePlayer", "handleRespawn"}, at = @At("RETURN"))
    private void dirtyshoe$teleport(CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        var engine = DirtyShoeClient.engine();
        if (mc.isSameThread() && engine != null) engine.teleport();
    }
}
