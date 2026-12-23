package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.DirtyShoeClient;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 注入客户端世界主动断连方法，兜底未经过 clearLevel 的退出与断线路径
@Mixin(ClientLevel.class)
public abstract class LevelDisconnectMixin {
    // 拦截 ClientLevel.disconnect 延迟断连，确保服务端先确认最终同步后再断开底层连接
    @Inject(method = "disconnect", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$flush(CallbackInfo ci) {
        if (DirtyShoeClient.deferDisconnect(() -> ((ClientLevel) (Object) this).disconnect())) ci.cancel();
        else DirtyShoeClient.beforeDisconnect();
    }
}
