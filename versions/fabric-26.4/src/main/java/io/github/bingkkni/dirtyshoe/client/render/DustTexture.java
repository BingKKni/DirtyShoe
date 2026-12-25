package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;

// 26.4 外部纹理提供器不拥有资源，由生成贴图负责画布和显存的释放
public final class DustTexture implements AutoCloseable {
    // 下载线程只保留托管像素副本，不向渲染线程传递即将关闭的原生图像
    record Skin(int width, int height, int[] pixels) {}

    private static final Map<Identifier, Skin> SKINS = Collections.synchronizedMap(new WeakHashMap<>()); // 随原版皮肤标识回收的下载快照
    private final Identifier id;
    private final NativeImage pixels;
    private final TextureResources resources;

    // 在渲染线程创建纹理并注册外部提供器
    DustTexture(Identifier id, int width, int height) {
        this.id = id;
        pixels = new NativeImage(width, height, true);
        resources = TextureResources.from2dImage(id::toString, pixels);
        Minecraft.getInstance().getTextureManager().registerProvider(id, new ExternalTextureProvider(resources));
    }

    // 在原版将在线皮肤交给渲染线程之前深拷贝已展开的 RGBA 像素
    public static void capture(Identifier id, NativeImage image) {
        Skin skin;

        if (!id.getPath().startsWith("skins/") || image.format() != NativeImage.Format.RGBA) return;
        skin = new Skin(image.getWidth(), image.getHeight(), image.getPixelsABGR());
        // 同名纹理重新下载时让弱键跟随新标识，避免旧标识被回收时移除最新快照
        synchronized (SKINS) {
            SKINS.remove(id);
            SKINS.put(id, skin);
        }
    }

    // 快照引用变化时通知共享渲染器重新采样皮肤
    static Skin source(Identifier id) {
        return SKINS.get(id);
    }

    // 检测同一纹理对象替换底图时的来源变化
    static Object identity(Skin source) {
        return source;
    }

    // 从下载快照还原独立画布，静态贴图直接读取资源包
    static NativeImage read(Identifier id, Skin skin) {
        NativeImage image;

        if (skin == null) return DirtyTextures.readResource(id);
        image = new NativeImage(skin.width(), skin.height(), false);
        // 按行将 ABGR 像素还原到原生图像，避免重复转换颜色通道
        for (int y = 0; y < skin.height(); y++) {
            for (int x = 0; x < skin.width(); x++) {
                image.setPixelABGR(x, y, skin.pixels()[y * skin.width() + x]);
            }
        }
        return image;
    }

    // 获取当前可写画布
    NativeImage getPixels() {
        return pixels;
    }

    // 复用显存纹理，仅上传变化后的像素
    void upload() {
        pixels.writeToGpuTexture(RenderSystem.getDevice().createCommandEncoder(), resources.texture());
    }

    // 先解除原版提供器绑定，再释放外部持有的显存与画布
    @Override
    public void close() {
        Minecraft.getInstance().getTextureManager().release(id);
        resources.close();
        pixels.close();
    }
}
