package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.bingkkni.dirtyshoe.client.render.DustTexture;
import java.util.concurrent.CompletableFuture;
import net.minecraft.client.renderer.texture.SkinTextureDownloader;
import net.minecraft.core.ClientAsset;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 26.4 原版纹理句柄只保留显存视图，需在皮肤上传前捕获原色
@Mixin(SkinTextureDownloader.class)
public abstract class TextureSourceMixin {
    // 下载完成时原生图像尚未关闭，此处仅拷贝托管像素，不操作游戏状态和显存
    @Inject(method = "registerTextureInManager", at = @At("HEAD"))
    private void dirtyshoe$capture(ClientAsset.Texture skin, NativeImage image, CallbackInfoReturnable<CompletableFuture<ClientAsset.Texture>> cir) {
        if (skin != null) DustTexture.capture(skin.texturePath(), image);
    }
}
