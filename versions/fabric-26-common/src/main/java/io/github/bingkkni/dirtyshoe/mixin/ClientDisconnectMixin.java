package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 在原版断开连接前挂载断线确认屏障，确保末尾状态包先送达服务端
@Mixin(Minecraft.class)
public abstract class ClientDisconnectMixin {
    // 拦截 Minecraft.disconnect：需要等待服务端回执时暂缓关闭，否则立即同步冲刷
    @Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$flush(Screen screen, boolean transferring, boolean showScreen, CallbackInfo ci) {
        if (DirtyShoeClient.deferDisconnect(() -> {
            Minecraft client = (Minecraft) (Object) this;
            if (showScreen) client.disconnect(screen, transferring);
            else client.disconnect(screen, transferring, false);
        })) {
            ci.cancel();
        } else {
            DirtyShoeClient.beforeDisconnect();
        }
    }
}
