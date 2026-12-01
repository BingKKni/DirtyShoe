package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Flush while PLAY is live: the menu closes ClientLevel before Minecraft.disconnect. */
@Mixin(ClientLevel.class)
public abstract class LevelDisconnectMixin {
    @Inject(method = "disconnect", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$flush(net.minecraft.network.chat.Component reason, CallbackInfo ci) {
        if (DirtyShoeClient.deferDisconnect(() -> ((ClientLevel) (Object) this).disconnect(reason))) ci.cancel();
        else DirtyShoeClient.beforeDisconnect();
    }
}
