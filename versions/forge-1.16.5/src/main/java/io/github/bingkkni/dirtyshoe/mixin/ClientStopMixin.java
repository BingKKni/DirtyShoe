package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screen.Screen;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Flush or persist local state cleanly before level teardown and client shutdown. */
@Mixin(Minecraft.class)
public abstract class ClientStopMixin {
    @Inject(method = "clearLevel(Lnet/minecraft/client/gui/screen/Screen;)V", at = @At("HEAD"))
    private void dirtyshoe$clearLevel(Screen screen, CallbackInfo ci) {
        DirtyShoeClient.beforeDisconnect();
    }

    @Inject(method = "stop", at = @At("HEAD"))
    private void dirtyshoe$stop(CallbackInfo ci) {
        DirtyShoeClient.reset("client stopping");
    }
}
