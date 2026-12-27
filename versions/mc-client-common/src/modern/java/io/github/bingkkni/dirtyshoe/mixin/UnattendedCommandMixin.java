package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.CommandScreen;
import io.github.bingkkni.dirtyshoe.client.DirtyCommands;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 点击事件可绕过普通命令发送入口直接发包
@Mixin(value = ClientPacketListener.class, priority = 1200)
public abstract class UnattendedCommandMixin {
    // 仅接管单边指令并恢复返回界面，其余命令保留原版确认流程
    @Inject(method = "sendUnattendedCommand", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$sendUnattendedCommand(String command, Screen screen, CallbackInfo ci) {
        if (!DirtyCommands.intercept(command)) return;
        ci.cancel();
        CommandScreen.restore(screen);
    }
}
