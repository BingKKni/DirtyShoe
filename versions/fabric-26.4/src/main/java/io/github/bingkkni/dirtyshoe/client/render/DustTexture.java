package io.github.bingkkni.dirtyshoe.client.render;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.collect.MapMaker;
import com.google.common.hash.HashCode;
import com.google.common.hash.Hashing;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import java.io.IOException;
import java.io.InputStream;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Semaphore;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.IoSupplier;
import net.minecraft.util.PngInfo;
import net.minecraft.util.Util;

// 26.4 外部纹理提供器不拥有资源，由生成贴图负责画布和显存的释放
public final class DustTexture implements AutoCloseable {
    // 在线与第三方皮肤快照缓存容量常量
    public static final class Const {
        public static final int SKIN_CACHE_LIMIT = 256; // 托管像素快照容量上限
        private static final int READ_LIMIT = 8; // 缓存淘汰后并行重读的任务上限
        private static final int FILE_LIMIT = 8 * 1024 * 1024; // 重读单张皮肤文件的字节上限

        private Const() {}
    }

    // 原版下载器提供的文件和像素转换规则，不根据外部纹理标识拼接路径
    private record SkinFile(IoSupplier<InputStream> open, UnaryOperator<NativeImage> convert) {}

    // 身份跟随原版注册项，不能因托管像素被淘汰而使已合成的皮肤失效
    record Skin(int width, int height, HashCode fingerprint, SkinFile file) {
        // 后台只处理独立打开的原图，旧版展开可能返回另一张图并关闭输入
        private int[] restore() {
            byte[] data;
            PngInfo info;

            try (var in = file.open().get()) {
                // 解码前检查长度和尺寸，允许原版展开前的旧皮肤高度
                data = in.readNBytes(Const.FILE_LIMIT + 1);
                if (data.length > Const.FILE_LIMIT) return null;
                info = PngInfo.fromBytes(data);
                if (info.width() != width || info.height() != height && info.height() * 2L != height) return null;
                try (var raw = NativeImage.read(data); var image = file.convert().apply(raw)) {
                    // 文件可能已被同名下载覆盖，禁止把不同内容绑定到旧纹理
                    if (image.getWidth() != width || image.getHeight() != height
                            || !fingerprint.equals(Hashing.sha256().hashBytes(image.getPixelBytes()))) return null;
                    return image.getPixelsABGR();
                }
            } catch (IOException | RuntimeException ex) {
                return null;
            }
        }
    }

    private static final Map<NativeImage, SkinFile> DOWNLOADS = new MapMaker().weakKeys().makeMap(); // 下载到上传之间按图像身份传递路径
    private static final Map<Object, Skin> SOURCES = new MapMaker().weakKeys().makeMap(); // 注册项释放后只读来源随之回收
    private static final Cache<Skin, CompletableFuture<int[]>> SKINS = CacheBuilder.newBuilder()
        .weakKeys().concurrencyLevel(1).maximumSize(Const.SKIN_CACHE_LIMIT).build(); // 按注册身份淘汰，不影响原版纹理
    private static final Semaphore READS = new Semaphore(Const.READ_LIMIT); // 限制后台重读及未完成像素副本数量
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

    // 仅关联本次下载的图像身份，不在后台保存原生缓冲区或修改渲染缓存
    public static void rememberFile(NativeImage image, IoSupplier<InputStream> open, UnaryOperator<NativeImage> convert) {
        if (image != null) DOWNLOADS.put(image, new SkinFile(open, convert));
    }

    // 原版注册任务会释放图像，先深拷贝像素，只有成功注册才发布来源
    public static <T> T capture(DirtyTextures.RegisteredTextures manager, Identifier id, NativeImage image, Supplier<T> register) {
        int[] pixels;
        Skin skin;
        T result;
        Object entry;

        if (id == null || "dirtyshoe".equals(id.getNamespace()) || image == null
                || image.isClosed() || image.format() != NativeImage.Format.RGBA) return register.get();
        pixels = image.getPixelsABGR();
        skin = new Skin(image.getWidth(), image.getHeight(), Hashing.sha256().hashBytes(image.getPixelBytes()), DOWNLOADS.remove(image));
        result = register.get();
        entry = manager.dirtyshoe$registeredTexture(id);
        if (entry != null) {
            SOURCES.put(entry, skin);
            SKINS.put(skin, CompletableFuture.completedFuture(pixels));
        }
        return result;
    }

    // 只查已注册的纹理，缺失时不能触发原版占位纹理加载
    static Skin source(Identifier id) {
        return forEntry(((DirtyTextures.RegisteredTextures) Minecraft.getInstance().getTextureManager()).dirtyshoe$registeredTexture(id));
    }

    // 同名重新注册会产生新的注册项，资源包重载则会复用在线纹理的原有注册项
    static Skin forEntry(Object entry) {
        return entry == null ? null : SOURCES.get(entry);
    }

    // 仅注册项更换才需要重新采样，像素缓存命中与否不影响身份
    static Object identity(Skin source) {
        return source;
    }

    // 主线程按纹理身份合并恢复任务，后台任务只返回托管像素，不能重新发布过期来源
    static CompletableFuture<int[]> request(Skin skin) {
        CompletableFuture<int[]> pending = SKINS.getIfPresent(skin);

        if (pending != null) return pending;
        if (skin.file() == null || !READS.tryAcquire()) return null;
        try {
            pending = CompletableFuture.supplyAsync(skin::restore, Util.nonCriticalIoPool());
        } catch (RuntimeException ex) {
            READS.release();
            throw ex;
        }
        pending.whenComplete((result, error) -> READS.release());
        SKINS.put(skin, pending);
        return pending;
    }

    // 首次缺图异步恢复，当前帧放行原皮肤，由共享读取限频逻辑稍后重试
    static NativeImage read(Identifier id, Skin skin) {
        int[] pixels;
        CompletableFuture<int[]> pending;
        NativeImage image;

        if (skin == null) return DirtyTextures.readResource(id);
        pending = request(skin);
        if (pending == null || !pending.isDone()) return null;
        pixels = pending.getNow(null);
        if (pixels == null) {
            SKINS.invalidate(skin);
            return null;
        }
        image = new NativeImage(skin.width(), skin.height(), false);
        // 按原生字节序完整复制 ABGR 像素，避免跨线程共享原生缓冲区
        image.getPixelBytes().asIntBuffer().put(pixels);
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
