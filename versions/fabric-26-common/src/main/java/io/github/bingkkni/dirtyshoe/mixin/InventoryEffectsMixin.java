package io.github.bingkkni.dirtyshoe.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.bingkkni.dirtyshoe.LocalEffects;
import net.minecraft.client.gui.screens.inventory.EffectsInInventory;
import net.minecraft.network.chat.Component;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.Collection;

@Mixin(EffectsInInventory.class)
public abstract class InventoryEffectsMixin {
    @ModifyExpressionValue(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getActiveEffects()Ljava/util/Collection;"))
    private Collection<MobEffectInstance> dirtyshoe$effects(Collection<MobEffectInstance> original) { return LocalEffects.append(original); }
    @Inject(method = "getEffectName", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$name(MobEffectInstance effect, CallbackInfoReturnable<Component> cir) {
        Component name = LocalEffects.name(effect); if (name != null) cir.setReturnValue(name);
    }
}
