package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.LocalEffects;
import net.minecraft.client.gui.screens.inventory.EffectRenderingInventoryScreen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import java.util.Collection;

@Mixin(EffectRenderingInventoryScreen.class)
public abstract class InventoryEffectsMixin {
    @ModifyVariable(method = "renderEffects", at = @At("STORE"), ordinal = 0)
    private Collection<MobEffectInstance> dirtyshoe$effects(Collection<MobEffectInstance> effects) {
        return LocalEffects.append(effects);
    }

    @Inject(method = "getEffectName", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$name(MobEffectInstance effect, CallbackInfoReturnable<Component> cir) {
        Component name = LocalEffects.name(effect);
        if (name != null) cir.setReturnValue(name);
    }
}
