package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.LocalEffects;
import net.minecraft.client.entity.player.ClientPlayerEntity;
import net.minecraft.client.gui.DisplayEffectsScreen;
import net.minecraft.potion.EffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import java.util.Collection;

@Mixin(DisplayEffectsScreen.class)
public abstract class InventoryEffectsMixin {
    @Redirect(method = "checkEffectRendering", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/entity/player/ClientPlayerEntity;getActiveEffects()Ljava/util/Collection;"))
    private Collection<EffectInstance> dirtyshoe$checkEffects(ClientPlayerEntity player) {
        return LocalEffects.append(player.getActiveEffects());
    }

    @Redirect(method = "renderEffects", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/entity/player/ClientPlayerEntity;getActiveEffects()Ljava/util/Collection;"))
    private Collection<EffectInstance> dirtyshoe$renderEffects(ClientPlayerEntity player) {
        return LocalEffects.append(player.getActiveEffects());
    }
}
