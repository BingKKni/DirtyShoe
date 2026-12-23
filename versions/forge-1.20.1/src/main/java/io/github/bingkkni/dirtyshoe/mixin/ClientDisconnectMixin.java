package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.DirtyShoeClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericDirtMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 注入 Minecraft 客户端断连与切屏入口，协调退出前同步刷盘与目标界面恢复
@Mixin(Minecraft.class)
public abstract class ClientDisconnectMixin {
    // 拦截 clearLevel 延迟真正清理世界，等待服务端确认最终同步后再重新执行
    @Inject(method = "clearLevel(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$flush(Screen screen, CallbackInfo ci) {
        if (DirtyShoeClient.deferDisconnect(() -> ((Minecraft) (Object) this).clearLevel(screen))) ci.cancel();
        else DirtyShoeClient.beforeDisconnect();
    }

    // 在等待断线确认期间拦截 setScreen，暂存目标界面并先展示退出提示屏
    @Inject(method = "setScreen(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$deferScreen(Screen screen, CallbackInfo ci) {
        // 跳过退出提示屏自身及完成阶段回调，防止递归拦截，待断线完成后由 runDisconnectCompletion 恢复目标界面
        if (DirtyShoeClient.isDisconnectPending()
                && !DirtyShoeClient.isDisconnectCompleting()
                && screen != null
                && !(screen instanceof GenericDirtMessageScreen)) {
            DirtyShoeClient.setPendingPostDisconnectScreen(screen);
            ((Minecraft) (Object) this).setScreen(new GenericDirtMessageScreen(Component.translatable("multiplayer.status.quitting")));
            ci.cancel();
        }
    }
}
