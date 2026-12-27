package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.DirtyCommands;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 旧版无签名发送入口同样遵守单边指令归属
@Mixin(value = ClientPacketListener.class, priority = 1200)
public abstract class UnsignedCommandMixin {
    // 只拦截实际发送，不参与聊天框的解析和补全
    @Inject(method = "sendUnsignedCommand", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$sendUnsignedCommand(String command, CallbackInfoReturnable<Boolean> ci) {
        if (DirtyCommands.intercept(command)) ci.setReturnValue(true);
    }
}
