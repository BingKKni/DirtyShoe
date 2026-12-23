package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 注入客户端网络包监听器的位置同步与重生处理，区分死亡重生并消除传送位移毛刺
@Mixin(ClientPacketListener.class)
public abstract class PositionMixin {
    // 在 handleRespawn 头部检测玩家是否由死亡触发重生，避免与正常切维度混淆
    @Inject(method = "handleRespawn", at = @At("HEAD"))
    private void dirtyshoe$respawn(ClientboundRespawnPacket packet, CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();

        // 仅在主线程触发，跳过网络 IO 线程的初次调用（PacketUtils.ensureRunningOnSameThread 会二次调度）
        if (mc.isSameThread() && mc.player != null && mc.player.isDeadOrDying()) {
            DirtyShoeClient.onRespawnAfterDeath();
        }
    }

    // 在服务端强制拉回位置或重生完成后重置引擎位移基线，防止瞬移距离被计为步行积灰
    @Inject(method = {"handleMovePlayer", "handleRespawn"}, at = @At("RETURN"))
    private void dirtyshoe$teleport(CallbackInfo ci) {
        Minecraft mc = Minecraft.getInstance();
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        if (mc.isSameThread() && engine != null) engine.teleport();
    }
}
