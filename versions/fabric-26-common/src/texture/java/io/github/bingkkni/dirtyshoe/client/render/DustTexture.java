package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.ReloadableTexture;
import net.minecraft.resources.Identifier;

// 通过原版动态纹理管理 26.1 至 26.3 的像素画布和显存生命周期
final class DustTexture implements AutoCloseable {
    private final Identifier id;
    private final DynamicTexture texture;

    // 创建画布并将纹理所有权交给原版管理器
    DustTexture(Identifier id, int width, int height) {
        this.id = id;
        texture = new DynamicTexture(id::toString, new NativeImage(width, height, true));
        Minecraft.getInstance().getTextureManager().register(id, texture);
    }

    // 查询已注册的源纹理，避免为未下载的皮肤注册占位符
    static AbstractTexture source(Identifier id) {
        return Minecraft.getInstance().getTextureManager() instanceof TextureManagerAccess access
            ? access.dirtyshoe$getLoadedTexture(id) : null;
    }

    // 检测同一纹理对象替换底图时的来源变化
    static Object identity(AbstractTexture source) {
        return source instanceof DynamicTexture dynamic ? dynamic.getPixels() : source;
    }

    // 从动态画布、可重载纹理或资源包中取得独立的原生图像
    static NativeImage read(Identifier id, AbstractTexture source) {
        NativeImage copy;

        if (source instanceof DynamicTexture dynamic) {
            copy = copyImage(dynamic.getPixels());
            if (copy != null) return copy;
        } else if (source instanceof ReloadableTexture reloadable) {
            try (var contents = reloadable.loadContents(Minecraft.getInstance().getResourceManager())) {
                copy = copyImage(contents.image());
                if (copy != null) return copy;
            } catch (Exception ignored) {}
        }
        return DirtyTextures.readResource(id);
    }

    // 原图可能已释放，且不能在纹理重载后继续持有原生缓冲区
    private static NativeImage copyImage(NativeImage image) {
        NativeImage copy;

        if (image == null || image.isClosed()) return null;
        copy = new NativeImage(image.getWidth(), image.getHeight(), true);
        copy.copyFrom(image);
        return copy;
    }

    // 获取当前可写画布
    NativeImage getPixels() {
        return texture.getPixels();
    }

    // 提交修改后的像素
    void upload() {
        texture.upload();
    }

    // 原版管理器同步释放显存与画布
    @Override
    public void close() {
        Minecraft.getInstance().getTextureManager().release(id);
    }
}
