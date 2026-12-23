package io.github.bingkkni.dirtyshoe.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.bingkkni.dirtyshoe.client.render.DirtyTextures;
import net.minecraft.client.renderer.texture.HttpTexture;
import net.minecraft.client.renderer.texture.SimpleTexture;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 注入在线皮肤纹理加载类，在上传显存前保留一份 RGBA 像素副本供皮肤污渍合成使用
@Mixin(HttpTexture.class)
public abstract class HttpTextureMixin extends SimpleTexture implements DirtyTextures.CapturedSkin {
    @Unique
    private NativeImage dirtyshoe$image;

    // 满足 Mixin 继承 SimpleTexture 所需的占位构造，运行时不会被实例化
    private HttpTextureMixin() {
        super(null);
    }

    // 在 HttpTexture.upload 上传并释放原始 NativeImage 前深拷贝一份 RGBA 副本
    @Inject(method = "upload(Lcom/mojang/blaze3d/platform/NativeImage;)V", at = @At("HEAD"))
    private void dirtyshoe$capture(NativeImage image, CallbackInfo ci) {
        NativeImage copy;

        this.dirtyshoe$closeImage();
        if (image != null && image.format() == NativeImage.Format.RGBA) {
            // 原版 upload 内部会立即关闭传入的 image，因此必须提前深拷贝像素到独立原生缓冲区
            copy = new NativeImage(image.getWidth(), image.getHeight(), false);
            copy.copyFrom(image);
            this.dirtyshoe$image = copy;
        }
    }

    // 释放缓存的皮肤像素副本并置空引用，防止重复释放或本地内存泄漏
    @Unique
    private void dirtyshoe$closeImage() {
        NativeImage img = this.dirtyshoe$image;

        this.dirtyshoe$image = null;
        if (img != null) img.close();
    }

    // 返回已捕获的在线皮肤 RGBA 副本供 DirtyTextures 读取
    @Override
    public NativeImage dirtyshoe$getImage() {
        return this.dirtyshoe$image;
    }

    // 纹理关闭时同步释放捕获的原生图像内存，避免本地内存泄漏
    @Override
    public void close() {
        super.close();
        this.dirtyshoe$closeImage();
    }

    // 纹理释放 GL ID 时同步清理原生图像副本，覆盖资源回收路径
    @Override
    public void releaseId() {
        super.releaseId();
        this.dirtyshoe$closeImage();
    }
}
