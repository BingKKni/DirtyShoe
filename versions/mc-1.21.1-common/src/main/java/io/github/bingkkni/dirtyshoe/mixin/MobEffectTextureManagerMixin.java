package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.EffectSprites;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.MobEffectTextureManager;
import net.minecraft.client.resources.TextureAtlasHolder;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.effect.MobEffect;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 注入状态效果图集管理器，为未注册的虚拟潮湿/干燥效果直接提供对应图标精灵
@Mixin(MobEffectTextureManager.class)
public abstract class MobEffectTextureManagerMixin extends TextureAtlasHolder {
    // 满足 Mixin 继承 TextureAtlasHolder 所需的占位构造，运行时不会被实例化
    private MobEffectTextureManagerMixin() {
        super(null, null, null);
    }

    // 拦截未注册虚拟效果的贴图查询，避免原版按注册表键查找失败而返回紫黑缺失贴图
    @Inject(method = "get", at = @At("HEAD"), cancellable = true)
    private void dirtyshoe$sprite(Holder<MobEffect> effect, CallbackInfoReturnable<TextureAtlasSprite> cir) {
        ResourceLocation sprite = EffectSprites.sprite(effect);

        if (sprite != null) cir.setReturnValue(this.getSprite(sprite));
    }
}
