package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.render.SkinCache;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 拦截玩家皮肤贴图查询，在存在可见脏污时替换为合成后的动态皮肤贴图
@Mixin(AvatarRenderer.class)
public abstract class AvatarRendererMixin {
    // 在 getTextureLocation 返回前将原皮肤 ID 替换为带污渍的动态贴图 ID
    @Inject(method = "getTextureLocation(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;)Lnet/minecraft/resources/Identifier;", at = @At("RETURN"), cancellable = true)
    private void dirtyshoe$skin(AvatarRenderState state, CallbackInfoReturnable<Identifier> cir) {
        Identifier original = cir.getReturnValue();
        DirtyShoeEngine engine = ClientRuntime.engine();

        if (engine == null || original == null) return;
        SkinCache.replaceIfChanged(cir, engine.textures.skin(state, original));
    }
}
