package io.github.bingkkni.dirtyshoe.mixin;

import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.render.DirtyTextures;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.resources.PlayerSkin;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 为直接查询玩家皮肤的独立渲染层提供同一张合成贴图
@Mixin(AbstractClientPlayer.class)
public abstract class AbstractClientPlayerMixin {
    // 仅在可见污渍合成完成后替换皮肤正文，保留其余原版属性
    @Inject(method = "getSkin()Lnet/minecraft/client/resources/PlayerSkin;", at = @At("RETURN"), cancellable = true)
    private void dirtyshoe$skin(CallbackInfoReturnable<PlayerSkin> cir) {
        PlayerSkin original = cir.getReturnValue();
        ResourceLocation replacement;
        DirtyShoeEngine engine;

        if (original == null || DirtyTextures.isReadingOriginalSkin()) return;
        engine = ClientRuntime.engine();
        if (engine == null) return;
        replacement = engine.textures.skin((AbstractClientPlayer) (Object) this, original.texture());
        if (replacement == null || replacement.equals(original.texture())) return;
        cir.setReturnValue(new PlayerSkin(replacement, original.textureUrl(), original.capeTexture(),
            original.elytraTexture(), original.model(), original.secure()));
    }
}
