package io.github.bingkkni.dirtyshoe.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.bingkkni.dirtyshoe.LocalEffects;
import net.minecraft.client.gui.Hud;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.Collection;

@Mixin(Hud.class)
public abstract class HudEffectsMixin {
    @ModifyExpressionValue(method = "extractEffects", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getActiveEffects()Ljava/util/Collection;"))
    private Collection<MobEffectInstance> dirtyshoe$effects(Collection<MobEffectInstance> original) { return LocalEffects.appendHud(original); }
    @Inject(method = "getMobEffectSprite", at = @At("HEAD"), cancellable = true)
    private static void dirtyshoe$sprite(Holder<MobEffect> effect, CallbackInfoReturnable<Identifier> cir) {
        Identifier sprite = LocalEffects.sprite(effect); if (sprite != null) cir.setReturnValue(sprite);
    }
}
