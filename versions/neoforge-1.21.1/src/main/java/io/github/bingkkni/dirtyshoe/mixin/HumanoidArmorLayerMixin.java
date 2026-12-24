package io.github.bingkkni.dirtyshoe.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.Model;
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
    // 在护甲底图和纹饰绘制后调用 DirtyTextures 绘制靴子与护腿的半透明污渍覆盖层
    @Inject(method = "renderArmorPiece(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/EquipmentSlot;ILnet/minecraft/client/model/HumanoidModel;FFFFFF)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;hasFoil()Z", shift = At.Shift.AFTER))
    private void dirtyshoe$armor(
        PoseStack pose,
        MultiBufferSource buffers,
        T entity,
        EquipmentSlot slot,
        int light,
        A original,
        float limbSwing,
        float limbAmount,
        float partialTick,
        float age,
        float headYaw,
        float headPitch,
        CallbackInfo ci,
        @Local Model actual
    ) {
        DirtyShoeEngine engine = ClientRuntime.engine();

        // 复用已应用模组动画的实际模型，跳过非人形护甲
        if (engine != null && actual instanceof HumanoidModel<?> model) {
            engine.textures.armor(entity, slot, model, pose, buffers, light);
        }
    }
}
