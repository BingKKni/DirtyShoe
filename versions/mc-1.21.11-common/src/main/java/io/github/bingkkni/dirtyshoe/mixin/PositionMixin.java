package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 监听服务端下发的重生与强制拉回位置包，区分死亡重生清污与普通传送/切服重置
@Mixin(ClientPacketListener.class)
public abstract class PositionMixin {
    // 在替换旧玩家实体之前检测是否确实处于死亡状态，避免代理切服清空 KEEP_ENTITY_DATA 时误清存活玩家脏污
    @Inject(method = "handleRespawn", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/network/protocol/game/ClientboundRespawnPacket;commonPlayerSpawnInfo()Lnet/minecraft/network/protocol/game/CommonPlayerSpawnInfo;"))
    private void dirtyshoe$respawn(ClientboundRespawnPacket packet, CallbackInfo ci) {
        var player = Minecraft.getInstance().player;

        if (player != null && player.isDeadOrDying()) ClientRuntime.onRespawnAfterDeath();
    }

    // 位置拉回或重生处理完毕后重置位移基点与清洗会话，防止跨大段位移被误算为步行沾灰
    @Inject(method = {"handleMovePlayer", "handleRespawn"}, at = @At("RETURN"))
    private void dirtyshoe$teleport(CallbackInfo ci) {
        DirtyShoeEngine engine = ClientRuntime.engine();

        if (engine != null) engine.teleport();
    }
}
