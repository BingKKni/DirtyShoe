package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 注入人形生物护甲渲染层，在原版及模组护甲绘制完毕后叠加污渍层
@Mixin(HumanoidArmorLayer.class)
public abstract class HumanoidArmorLayerMixin<T extends LivingEntity, M extends HumanoidModel<T>, A extends HumanoidModel<T>> {
    // 在单件护甲渲染尾部调用 DirtyTextures 绘制靴子与护腿的半透明污渍覆盖层
    @Inject(method = "renderArmorPiece", at = @At("TAIL"))
    private void dirtyshoe$armor(
        PoseStack pose,
        MultiBufferSource buffers,
        T entity,
        EquipmentSlot slot,
        int light,
        A model,
        CallbackInfo ci
    ) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        if (engine != null) engine.textures.armor(entity, slot, model, pose, buffers, light);
    }
}
