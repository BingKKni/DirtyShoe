package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.LocalEffects;
import java.util.Collection;
import net.minecraft.client.gui.IngameGui;
import net.minecraft.potion.EffectInstance;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(IngameGui.class)
public abstract class HudEffectsMixin {
    @ModifyVariable(method = "renderEffects", at = @At(value = "STORE", ordinal = 0), ordinal = 0)
    private Collection<EffectInstance> dirtyshoe$effects(Collection<EffectInstance> effects) {
        return LocalEffects.appendHud(effects);
    }
}
