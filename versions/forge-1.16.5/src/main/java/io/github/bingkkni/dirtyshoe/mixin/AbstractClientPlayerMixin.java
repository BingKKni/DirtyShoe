package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.DirtyTextures;
import net.minecraft.client.entity.player.AbstractClientPlayerEntity;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(AbstractClientPlayerEntity.class)
public abstract class AbstractClientPlayerMixin {
    @Inject(method = "getSkinTextureLocation()Lnet/minecraft/util/ResourceLocation;", at = @At("RETURN"), cancellable = true)
    private void dirtyshoe$skinLocation(CallbackInfoReturnable<ResourceLocation> cir) {
        if (DirtyTextures.isReadingOriginalSkin()) return;
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine != null) {
            cir.setReturnValue(engine.textures.skin((AbstractClientPlayerEntity) (Object) this, cir.getReturnValue()));
        }
    }
}
