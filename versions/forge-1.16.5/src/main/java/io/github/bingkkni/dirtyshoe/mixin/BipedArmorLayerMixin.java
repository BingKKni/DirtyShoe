package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.matrix.MatrixStack;
import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.DirtyShoeEngine;
import net.minecraft.client.renderer.IRenderTypeBuffer;
import net.minecraft.client.renderer.entity.layers.BipedArmorLayer;
import net.minecraft.client.renderer.entity.model.BipedModel;
import net.minecraft.entity.LivingEntity;
import net.minecraft.inventory.EquipmentSlotType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(BipedArmorLayer.class)
public abstract class BipedArmorLayerMixin<T extends LivingEntity, M extends BipedModel<T>, A extends BipedModel<T>> {
    @Inject(method = "renderArmorPiece", at = @At("TAIL"))
    private void dirtyshoe$armor(MatrixStack pose, IRenderTypeBuffer buffers, T entity, EquipmentSlotType slot, int light, A model, CallbackInfo ci) {
        if (slot != EquipmentSlotType.FEET && slot != EquipmentSlotType.LEGS) return;
        DirtyShoeEngine engine = DirtyShoeClient.engine();
        if (engine != null) engine.textures.armor(entity, slot, model, pose, buffers, light);
    }
}
