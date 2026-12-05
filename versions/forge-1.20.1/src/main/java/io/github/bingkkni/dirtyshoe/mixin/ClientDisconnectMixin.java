package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericDirtMessageScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Flush before Minecraft tears down the still-live play connection, preserving post-disconnect target screens. */
@Mixin(Minecraft.class)
public abstract class ClientDisconnectMixin {
    @Inject(method = "clearLevel(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$flush(Screen screen, CallbackInfo ci) {
        if (DirtyShoeClient.deferDisconnect(() -> ((Minecraft) (Object) this).clearLevel(screen))) ci.cancel();
        else DirtyShoeClient.beforeDisconnect();
    }

    @Inject(method = "setScreen(Lnet/minecraft/client/gui/screens/Screen;)V", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$deferScreen(Screen screen, CallbackInfo ci) {
        if (DirtyShoeClient.isDisconnectPending() && !DirtyShoeClient.isDisconnectCompleting()
                && screen != null && !(screen instanceof GenericDirtMessageScreen)) {
            DirtyShoeClient.setPendingPostDisconnectScreen(screen);
            ((Minecraft) (Object) this).setScreen(new GenericDirtMessageScreen(Component.translatable("multiplayer.status.quitting")));
            ci.cancel();
        }
    }
}
