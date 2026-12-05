package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.LocalEffects;
import io.github.bingkkni.dirtyshoe.TextureManagerAccess;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

@Mixin(TextureManager.class)
public abstract class TextureReloadMixin implements TextureManagerAccess {
    @Shadow @Final private Map<Identifier, AbstractTexture> byPath;

    @Override
    public AbstractTexture dirtyshoe$getLoadedTexture(Identifier id) {
        return this.byPath.get(id);
    }

    @Inject(method = "reload", at = @At("RETURN"))
    private void dirtyshoe$reload(CallbackInfoReturnable<CompletableFuture<Void>> cir) {
        cir.getReturnValue().thenRun(() -> {
            LocalEffects.invalidateStyleCache();
            var engine = DirtyShoeClient.engine();
            if (engine != null) engine.refreshTextures = true;
        });
    }
}
