package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 在原版断开连接前挂接断线屏障，确保末尾状态先送达服务端再掐断网络通道
@Mixin(Minecraft.class)
public abstract class ClientDisconnectMixin {
    // 拦截 Minecraft.disconnect：需要等待服务端回执时暂缓关闭，否则立即同步冲刷
    @Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$flush(Screen screen, boolean transferring, boolean showScreen, CallbackInfo ci) {
        if (ClientRuntime.deferDisconnect(() -> {
            Minecraft client = (Minecraft) (Object) this;
            if (showScreen) client.disconnect(screen, transferring);
            else client.disconnect(screen, transferring, false);
        })) {
            ci.cancel();
        } else {
            ClientRuntime.beforeDisconnect();
        }
    }
}
