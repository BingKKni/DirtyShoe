package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Flush before Minecraft tears down the still-live play connection. */
@Mixin(Minecraft.class)
public abstract class ClientDisconnectMixin {
    @Inject(method = "disconnect(Lnet/minecraft/client/gui/screens/Screen;ZZ)V", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$flush(net.minecraft.client.gui.screens.Screen screen, boolean transferring, boolean showScreen, CallbackInfo ci) {
        if (DirtyShoeClient.deferDisconnect(() -> {
            Minecraft client = (Minecraft) (Object) this;
            if (showScreen) client.disconnect(screen, transferring);
            else client.disconnect(screen, transferring, false);
        })) ci.cancel();
        else DirtyShoeClient.beforeDisconnect();
    }
}
