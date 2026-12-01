package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.LocalEffects;
import net.minecraft.client.entity.player.ClientPlayerEntity;
import net.minecraft.client.gui.IngameGui;
import net.minecraft.potion.EffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import java.util.Collection;

@Mixin(IngameGui.class)
public abstract class HudEffectsMixin {
    @Redirect(method = "renderEffects", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/entity/player/ClientPlayerEntity;getActiveEffects()Ljava/util/Collection;"))
    private Collection<EffectInstance> dirtyshoe$effects(ClientPlayerEntity player) {
        return LocalEffects.append(player.getActiveEffects());
    }
}
