package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import net.minecraft.client.multiplayer.ClientLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The pause-menu path disconnects ClientLevel before Minecraft clears it. */
@Mixin(ClientLevel.class)
public abstract class LevelDisconnectMixin {
    @Inject(method = "disconnect", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$flush(CallbackInfo ci) {
        if (DirtyShoeClient.deferDisconnect(() -> ((ClientLevel) (Object) this).disconnect())) ci.cancel();
        else DirtyShoeClient.beforeDisconnect();
    }
}
