package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.render.DirtyTextures;
import io.github.bingkkni.dirtyshoe.client.render.SkinCache;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 注入客户端玩家皮肤查询方法，将含污渍的动态皮肤替换返回给调用方
@Mixin(AbstractClientPlayer.class)
public abstract class AbstractClientPlayerMixin {
    // 在 getSkinTextureLocation 返回前替换为带污渍的皮肤纹理路径
    @Inject(method = "getSkinTextureLocation()Lnet/minecraft/resources/ResourceLocation;", at = @At("RETURN"), cancellable = true)
    private void dirtyshoe$skinLocation(CallbackInfoReturnable<ResourceLocation> cir) {
        ResourceLocation original = cir.getReturnValue();
        DirtyShoeEngine engine;

        // 重入保护：DirtyTextures 读取原始皮肤路径时必须直接放行，避免与 prepareSkin 形成无限递归
        if (DirtyTextures.isReadingOriginalSkin()) return;
        engine = DirtyShoeClient.engine();
        if (engine == null || original == null) return;
        SkinCache.replaceIfChanged(cir, engine.textures.skin((AbstractClientPlayer) (Object) this, original));
    }
}
