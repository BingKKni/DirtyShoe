package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyCommands;
import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.DirtyShoeEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.network.play.ClientPlayNetHandler;
import net.minecraft.network.play.server.SCommandListPacket;
import net.minecraft.network.play.server.SRespawnPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPlayNetHandler.class)
public abstract class PositionMixin {
    @Inject(method = "handleRespawn", at = @At("HEAD"))
    private void dirtyshoe$respawn(SRespawnPacket packet, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (mc.isSameThread() && mc.player != null && mc.player.isDeadOrDying() && engine != null) {
            engine.session.death();
        }
    }

    @Inject(method = {"handleMovePlayer", "handleRespawn"}, at = @At("RETURN"))
    private void dirtyshoe$teleport(CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (mc.isSameThread() && engine != null) engine.teleport();
    }

    @Inject(method = "handleCommands", at = @At("RETURN"))
    private void dirtyshoe$commands(SCommandListPacket packet, CallbackInfo ci) {
        if (Minecraft.getInstance().isSameThread()) {
            DirtyCommands.registerSuggestions(((ClientPlayNetHandler) (Object) this).getCommands());
        }
    }
}
