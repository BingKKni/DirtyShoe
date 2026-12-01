package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.LocalEffects;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.MobEffectTextureManager;
import net.minecraft.client.resources.TextureAtlasHolder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffect;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(MobEffectTextureManager.class)
public abstract class MobEffectTextureManagerMixin extends TextureAtlasHolder {
    private MobEffectTextureManagerMixin() { super(null, null, null); }

    @Inject(method = "get", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$sprite(MobEffect effect, CallbackInfoReturnable<TextureAtlasSprite> cir) {
        ResourceLocation sprite = LocalEffects.sprite(effect);
        if (sprite != null) cir.setReturnValue(this.getSprite(sprite));
    }
}
