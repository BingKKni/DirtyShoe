package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.LocalEffects;
import net.minecraft.client.gui.Gui;
import net.minecraft.world.effect.MobEffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import java.util.Collection;

@Mixin(Gui.class)
public abstract class HudEffectsMixin {
    @ModifyVariable(method = "renderEffects", at = @At("STORE"), ordinal = 0)
    private Collection<MobEffectInstance> dirtyshoe$effects(Collection<MobEffectInstance> effects) {
        return LocalEffects.appendHud(effects);
    }
}
