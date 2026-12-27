package io.github.bingkkni.dirtyshoe.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.NativeImage;
import io.github.bingkkni.dirtyshoe.client.render.DirtyTextures;
import io.github.bingkkni.dirtyshoe.client.render.DustTexture;
import java.nio.file.Path;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Supplier;
import net.minecraft.client.renderer.texture.SkinTextureDownloader;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.core.ClientAsset;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.IoSupplier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

// 将下载器提供的本地缓存路径与主线程实际注册的纹理关联
@Mixin(SkinTextureDownloader.class)
public abstract class TextureSourceMixin {
    @Shadow
    @Final
    private TextureManager textureManager;

    // 重读原版缓存文件时必须执行与首次下载相同的透明度修正和旧皮肤展开
    @Shadow
    private static NativeImage processLegacySkin(NativeImage image, String name) {
        throw new AssertionError();
    }

    // 只传递原版已有的文件路径和转换规则，不在下载线程访问游戏或纹理管理器
    @ModifyExpressionValue(method = "downloadAndRegisterSkin", at = @At(value = "INVOKE",
        target = "Ljava/util/concurrent/CompletableFuture;supplyAsync(Ljava/util/function/Supplier;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<NativeImage> dirtyshoe$rememberFile(CompletableFuture<NativeImage> download, Identifier id,
                                                               Path path, String url, boolean legacy) {
        return download.thenApply(image -> {
            DustTexture.rememberFile(image, IoSupplier.create(path), source -> legacy ? processLegacySkin(source, id.toString()) : source);
            return image;
        });
    }

    // 原图由注册任务关闭，只在同一个主线程任务内先复制像素、成功后再绑定来源
    @WrapOperation(method = "registerTextureInManager", at = @At(value = "INVOKE",
        target = "Ljava/util/concurrent/CompletableFuture;supplyAsync(Ljava/util/function/Supplier;Ljava/util/concurrent/Executor;)Ljava/util/concurrent/CompletableFuture;"))
    private CompletableFuture<ClientAsset.Texture> dirtyshoe$capture(Supplier<ClientAsset.Texture> task, Executor executor,
        Operation<CompletableFuture<ClientAsset.Texture>> original, ClientAsset.Texture skin, NativeImage image) {
        Supplier<ClientAsset.Texture> capture = () -> DustTexture.capture((DirtyTextures.RegisteredTextures) textureManager,
            skin.texturePath(), image, task);

        return original.call(capture, executor);
    }
}
