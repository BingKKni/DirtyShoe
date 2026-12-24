package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.render.DirtyTextures;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer;
import net.minecraft.client.resources.model.EquipmentAssetManager;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.equipment.EquipmentAsset;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 捕获装备资产管理器并在原版人形护甲层绘制完毕后叠加半透明灰尘层
@Mixin(EquipmentLayerRenderer.class)
public abstract class EquipmentLayerMixin {
    @Shadow
    @Final
    private EquipmentAssetManager equipmentAssets;

    // 渲染器初始化完成时将原版装备资产管理器注入 DirtyTextures
    @Inject(method = "<init>", at = @At("RETURN"))
    private void dirtyshoe$init(CallbackInfo ci) {
        DirtyTextures.setEquipmentAssets(this.equipmentAssets);
    }

    // 在护甲渲染完成后提交叠加层，保持原版返回的提交顺序不变
    @Inject(method = "renderLayers(Lnet/minecraft/client/resources/model/EquipmentClientInfo$LayerType;Lnet/minecraft/resources/ResourceKey;Lnet/minecraft/client/model/Model;Ljava/lang/Object;Lnet/minecraft/world/item/ItemStack;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;ILnet/minecraft/resources/Identifier;II)I", at = @At("TAIL"))
    private void dirtyshoe$armor(
        EquipmentClientInfo.LayerType type,
        ResourceKey<EquipmentAsset> asset,
        Model<?> model,
        Object state,
        ItemStack stack,
        PoseStack pose,
        SubmitNodeCollector collector,
        int light,
        Identifier override,
        int outline,
        int order,
        CallbackInfoReturnable<Integer> cir
    ) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        if (engine != null && (type == EquipmentClientInfo.LayerType.HUMANOID || type == EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS)) {
            DirtyTextures.setEquipmentAssets(this.equipmentAssets);
            engine.textures.armor(this.equipmentAssets.get(asset), model, state, stack, pose, collector, light);
        }
    }
}
