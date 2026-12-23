package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 拦截暂停菜单先断开 ClientLevel 的退出路径，保证在 PLAY 连接尚存活时冲刷末尾状态
@Mixin(ClientLevel.class)
public abstract class LevelDisconnectMixin {
    // 客户端世界断开前先挂入断线确认屏障，确保末尾状态送达服务端
    @Inject(method = "disconnect", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$flush(Component reason, CallbackInfo ci) {
        if (DirtyShoeClient.deferDisconnect(() -> ((ClientLevel) (Object) this).disconnect(reason))) ci.cancel();
        else DirtyShoeClient.beforeDisconnect();
    }
}
