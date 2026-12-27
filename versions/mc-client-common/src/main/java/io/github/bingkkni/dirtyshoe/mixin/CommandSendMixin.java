package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.DirtyCommands;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 在加载器默认命令处理前接管本地指令，避免语法错误透传或重复执行
@Mixin(value = ClientPacketListener.class, priority = 1200)
public abstract class CommandSendMixin {
    // 只拦截实际发送，不参与聊天框的解析和补全
    @Inject(method = "sendCommand", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$sendCommand(String command, CallbackInfo ci) {
        if (DirtyCommands.intercept(command)) ci.cancel();
    }
}
