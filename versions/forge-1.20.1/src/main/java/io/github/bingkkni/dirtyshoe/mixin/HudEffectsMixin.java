package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.LocalEffects;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;
import java.util.Collection;

@Mixin(Gui.class)
public abstract class HudEffectsMixin {
    @Redirect(method = "renderEffects", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getActiveEffects()Ljava/util/Collection;"))
    private Collection<MobEffectInstance> dirtyshoe$effects(LocalPlayer player) {
        return LocalEffects.append(player.getActiveEffects());
    }
}
