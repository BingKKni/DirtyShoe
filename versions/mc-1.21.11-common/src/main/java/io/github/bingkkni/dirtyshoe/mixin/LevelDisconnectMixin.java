package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 拦截暂停菜单先断开 ClientLevel 再调用 Minecraft.disconnect 的路径，在 PLAY 连接仍存活时完成状态冲刷
@Mixin(ClientLevel.class)
public abstract class LevelDisconnectMixin {
    // 客户端世界断开前先挂入断线确认屏障，确保最后状态送达服务端
    @Inject(method = "disconnect", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$flush(Component reason, CallbackInfo ci) {
        if (ClientRuntime.deferDisconnect(() -> ((ClientLevel) (Object) this).disconnect(reason))) ci.cancel();
        else ClientRuntime.beforeDisconnect();
    }
}
