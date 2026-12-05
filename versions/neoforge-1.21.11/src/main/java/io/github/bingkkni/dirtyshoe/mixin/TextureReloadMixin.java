package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.LocalEffects;
import net.minecraft.client.renderer.texture.TextureManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.concurrent.CompletableFuture;

@Mixin(TextureManager.class)
public abstract class TextureReloadMixin {
    @Inject(method = "reload", at = @At("RETURN"))
    private void dirtyshoe$reload(CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        cir.getReturnValue().thenRun(() -> {
            LocalEffects.invalidateStyleCache();
            var engine = DirtyShoeClient.engine();
            if (engine != null) {
                engine.rules.invalidateCache();
                engine.refreshTextures = true;
            }
        });
    }
}
