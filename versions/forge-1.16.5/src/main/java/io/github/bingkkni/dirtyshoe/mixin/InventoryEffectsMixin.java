package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.LocalEffects;
import java.util.Collection;
import net.minecraft.client.gui.DisplayEffectsScreen;
import net.minecraft.client.gui.screen.inventory.ContainerScreen;
import net.minecraft.inventory.container.Container;
import net.minecraft.potion.EffectInstance;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.common.MinecraftForge;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(DisplayEffectsScreen.class)
public abstract class InventoryEffectsMixin<T extends Container> extends ContainerScreen<T> {
    @Shadow protected boolean doRenderEffects;

    private InventoryEffectsMixin() { super(null, null, null); }

    @Inject(method = "checkEffectRendering", at = @At("TAIL"))
    private void dirtyshoe$checkEffects(CallbackInfo ci) {
        if (!this.doRenderEffects && LocalEffects.hasActiveEffects()) {
            if (MinecraftForge.EVENT_BUS.post(new GuiScreenEvent.PotionShiftEvent((DisplayEffectsScreen<?>) (Object) this))) {
                this.leftPos = (this.width - this.imageWidth) / 2;
            } else {
                this.leftPos = 160 + (this.width - this.imageWidth - 200) / 2;
            }
            this.doRenderEffects = true;
        }
    }

    @ModifyVariable(method = "renderEffects", at = @At(value = "STORE", ordinal = 0), ordinal = 0)
    private Collection<EffectInstance> dirtyshoe$renderEffects(Collection<EffectInstance> effects) {
        return LocalEffects.append(effects);
    }
}
