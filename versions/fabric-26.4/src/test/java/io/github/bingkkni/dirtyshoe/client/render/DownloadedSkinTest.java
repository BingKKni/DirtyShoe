package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 使用真实原生图像和原版资源流验证注册、缓存淘汰、重载与换源边界
class DownloadedSkinTest extends SkinCache<String> {
    private final Map<Identifier, Object> registered = new HashMap<>();
    private final Identifier id = Identifier.fromNamespaceAndPath("custom", "player/body");

    // 只读取现有的同尺寸测试素材，不访问网络和用户皮肤目录
    private static InputStream fixture(String name) {
        return DownloadedSkinTest.class.getResourceAsStream("/assets/dirtyshoe/textures/gui/sprites/mob_effect/" + name + ".png");
    }

    // 模拟原版任务用完就释放图像并用新注册项替换同名纹理
    private DustTexture.Skin register(Identifier path, NativeImage image) {
        DustTexture.capture(registered::get, path, image, () -> {
            image.close();
            return registered.put(path, new Object());
        });
        assertTrue(image.isClosed());
        return DustTexture.forEntry(registered.get(path));
    }

    // 持有所有注册项，确保淘汰由容量而非垃圾回收触发
    private void evict() {
        for (int i = 0; i < DustTexture.Const.SKIN_CACHE_LIMIT; i++) {
            register(Identifier.withDefaultNamespace("skins/" + i), new NativeImage(1, 1, true));
        }
    }

    // 淘汰不释放有效合成图，重载后的新画布能从原版缓存再次取得同样的像素
    @Test
    void evictionKeepsCompositeAndReloadRestoresPixels() throws Exception {
        AtomicInteger opens = new AtomicInteger();
        List<String> released = new ArrayList<>();
        SoilState soil = new SoilState(1);
        NativeImage image = NativeImage.read(fixture("dry"));
        DustTexture.Skin source;
        CompletableFuture<int[]> recovery;

        // 非对称通道同时验证原生字节序、透明度和下载器额外处理的重放
        image.setPixel(0, 0, 0x7f1234ab);
        DustTexture.rememberFile(image, () -> {
            opens.incrementAndGet();
            return fixture("dry");
        }, raw -> {
            raw.setPixel(0, 0, 0x7f1234ab);
            return raw;
        });
        source = register(id, image);
        assertTrue(beginRead(id, source, DustTexture.identity(source), released::add));
        try (var first = DustTexture.read(id, source)) {
            assertEquals(0x7f1234ab, first.getPixel(0, 0));
            skin = first;
            soil.inner.hit(0, 0, true);
            soilSource = soil;
            skinVersion = soil.inner.version;
            generated.put("skin", "composite");
            evict();
            assertSame(source, DustTexture.forEntry(registered.get(id)));
            assertFalse(beginRead(id, source, DustTexture.identity(source), released::add));
            assertEquals("composite", skinOrOriginal(soil, "original", value -> value));
            assertTrue(released.isEmpty());
            assertEquals(0, opens.get());
        }
        recovery = DustTexture.request(source);
        assertSame(recovery, DustTexture.request(source));
        assertNotNull(recovery.get(5, TimeUnit.SECONDS));
        try (var restored = DustTexture.read(id, source)) {
            assertEquals(0x7f1234ab, restored.getPixel(0, 0));
            assertEquals(1, opens.get());
        }
    }

    // 原版缓存内容被覆盖时不得展示其他皮肤，失败重试必须限频且不能覆盖后来的同名注册
    @Test
    void staleRecoveryCannotReplaceNewRegistration() throws Exception {
        CountDownLatch gate = new CountDownLatch(1);
        AtomicInteger opens = new AtomicInteger();
        List<String> released = new ArrayList<>();
        NativeImage image = NativeImage.read(fixture("dry"));
        NativeImage replacement;
        DustTexture.Skin old;
        DustTexture.Skin current;
        CompletableFuture<int[]> recovery;

        DustTexture.rememberFile(image, () -> {
            opens.incrementAndGet();
            try {
                if (!gate.await(5, TimeUnit.SECONDS)) throw new IOException();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IOException(ex);
            }
            return fixture("wet");
        }, raw -> raw);
        old = register(id, image);
        evict();
        assertTrue(beginRead(id, old, DustTexture.identity(old), released::add));
        assertNull(DustTexture.read(id, old));
        recovery = DustTexture.request(old);
        try {
            for (int i = 0; i < 100; i++) {
                assertFalse(beginRead(id, old, DustTexture.identity(old), released::add));
                assertSame(recovery, DustTexture.request(old));
            }
            replacement = new NativeImage(18, 18, true);
            replacement.setPixel(0, 0, 0x6312abcd);
            current = register(id, replacement);
            assertNotSame(old, current);
            assertTrue(beginRead(id, current, DustTexture.identity(current), released::add));
        } finally {
            gate.countDown();
        }
        assertNull(recovery.get(5, TimeUnit.SECONDS));
        assertEquals(1, opens.get());
        assertSame(current, DustTexture.forEntry(registered.get(id)));
        try (var result = DustTexture.read(id, current)) {
            assertEquals(0x6312abcd, result.getPixel(0, 0));
        }
        try (var failed = new NativeImage(18, 18, true)) {
            assertThrows(IllegalStateException.class, () -> DustTexture.capture(registered::get, id, failed, () -> {
                throw new IllegalStateException();
            }));
        }
        assertSame(current, DustTexture.forEntry(registered.get(id)));
        registered.remove(id);
        assertNull(DustTexture.forEntry(registered.get(id)));
        assertNull(DustTexture.forEntry(new Object()));
    }
}
