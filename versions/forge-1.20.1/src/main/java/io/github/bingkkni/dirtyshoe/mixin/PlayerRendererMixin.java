package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.render.SkinCache;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.player.PlayerRenderer;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 注入玩家渲染器纹理查询，为渲染管线中的本地及远端玩家替换为带污渍的皮肤贴图
@Mixin(PlayerRenderer.class)
public abstract class PlayerRendererMixin {
    // 在 getTextureLocation 返回前替换玩家皮肤纹理为合成后的动态污渍皮肤
    @Inject(method = "getTextureLocation(Lnet/minecraft/client/player/AbstractClientPlayer;)Lnet/minecraft/resources/ResourceLocation;", at = @At("RETURN"), cancellable = true)
    private void dirtyshoe$skin(AbstractClientPlayer player, CallbackInfoReturnable<ResourceLocation> cir) {
        ResourceLocation original = cir.getReturnValue();
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        if (engine == null || original == null) return;
        SkinCache.replaceIfChanged(cir, engine.textures.skin(player, original));
    }
}
