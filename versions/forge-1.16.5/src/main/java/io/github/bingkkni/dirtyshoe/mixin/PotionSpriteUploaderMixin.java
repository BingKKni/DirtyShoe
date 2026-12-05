package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.LocalEffects;
import net.minecraft.client.renderer.texture.PotionSpriteUploader;
import net.minecraft.client.renderer.texture.SpriteUploader;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.potion.Effect;
import net.minecraft.util.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.stream.Stream;

@Mixin(PotionSpriteUploader.class)
public abstract class PotionSpriteUploaderMixin extends SpriteUploader {
    private PotionSpriteUploaderMixin() { super(null, null, null); }

    @Inject(method = "getResourcesToLoad", at = @At("RETURN"), cancellable = true)
    private void dirtyshoe$resources(CallbackInfoReturnable<Stream<ResourceLocation>> cir) {
        LocalEffects.refreshClassicEffectStyle();
        cir.setReturnValue(Stream.concat(cir.getReturnValue(), Stream.of(
                LocalEffects.WET_SPRITE, LocalEffects.DRY_SPRITE,
                LocalEffects.WET_CLASSIC_SPRITE, LocalEffects.DRY_CLASSIC_SPRITE)));
    }

    @Inject(method = "get", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$sprite(Effect effect, CallbackInfoReturnable<TextureAtlasSprite> cir) {
        ResourceLocation sprite = LocalEffects.sprite(effect);
        if (sprite != null) cir.setReturnValue(this.getSprite(sprite));
    }
}
