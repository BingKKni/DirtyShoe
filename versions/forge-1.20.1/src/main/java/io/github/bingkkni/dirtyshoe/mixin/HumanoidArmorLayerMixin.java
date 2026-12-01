package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(HumanoidArmorLayer.class)
public abstract class HumanoidArmorLayerMixin<T extends LivingEntity, M extends HumanoidModel<T>, A extends HumanoidModel<T>> {
    @Inject(method = "renderArmorPiece", at = @At("TAIL"))
    private void dirtyshoe$armor(PoseStack pose, MultiBufferSource buffers, T entity, EquipmentSlot slot, int light, A model, CallbackInfo ci) {
        var engine = DirtyShoeClient.engine();
        if (engine != null) engine.textures.armor(entity, slot, model, pose, buffers, light);
    }
}
