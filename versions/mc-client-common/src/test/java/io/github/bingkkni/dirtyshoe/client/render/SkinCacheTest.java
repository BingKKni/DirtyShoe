package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 验证未完成合成的皮肤不能复用旧图
class SkinCacheTest extends SkinCache<String> {
    // 同源污渍变动保持身份，换源时即使分辨率不变也须先失效
    @Test
    void changingSourceInvalidatesBeforeLoading() {
        String first;
        String second;
        List<String> released = new ArrayList<>();
        SoilState state = new SoilState(1);
        Object texture = new Object();
        Object image = new Object();

        assertTrue(beginRead("first", texture, image, released::add));
        skin = new NativeImage(64, 64, true);
        state.inner.hit(0, 0, true);
        first = nextPath();
        generated.put("skin", first);
        generated.put("boots", "armor");
        assertEquals("first", skinOrOriginal(state, "first", id -> id));
        skinVersion = state.inner.version;
        soilSource = state;
        assertEquals(first, skinOrOriginal(state, "first", id -> id));
        state.inner.hit(1, 0, true);
        assertFalse(beginRead("first", texture, image, released::add));
        skinVersion = state.inner.version;
        assertEquals(first, skinOrOriginal(state, "first", id -> id));
        assertTrue(released.isEmpty());
        assertTrue(beginRead("second", texture, image, released::add));
        assertEquals(List.of(first), released);
        assertNull(skin);
        assertEquals("second", skinOrOriginal(state, "second", id -> id));
        assertEquals("armor", generated.get("boots"));
        assertTrue(beginRead("second", texture, new Object(), released::add));
        try (var replacement = new NativeImage(64, 64, true)) {
            skin = replacement;
            second = nextPath();
            generated.put("skin", second);
            skinVersion = state.inner.version;
            soilSource = state;
            assertNotEquals(first, second);
            assertEquals(second, skinOrOriginal(state, "second", id -> id));
            state.inner.clear();
            assertEquals("second", skinOrOriginal(state, "second", id -> id));
        }
    }

    // 两次常规刷新之间换皮时，外层网格首次查询就应取得新合成图
    @Test
    void localSkinSwitchBypassesUploadThrottle() {
        List<String> released = new ArrayList<>();
        SoilState state = new SoilState(1);

        state.outer.original[0] = 0xffffffff;
        state.outer.hit(0, 0, true);
        assertTrue(beginRead("first", null, null, released::add));
        skin = new NativeImage(64, 64, true);
        generated.put("skin", "previous");
        skinVersion = state.outer.version;
        soilSource = state;
        state.outer.hit(0, 0, true);
        assertFalse(prepareSkinUpload(state, true));
        assertTrue(prepareSkinUpload(state, false));
        assertTrue(beginRead("second", null, null, released::add));
        assertEquals(List.of("previous"), released);
        assertFalse(prepareSkinUpload(state, true));
        try (var image = new NativeImage(64, 64, true)) {
            skin = image;
            assertTrue(prepareSkinUpload(state, true));
        }
    }

    // 洗净后立即再沾灰可复用纹理标识，不能复用洗净前的颜色
    @Test
    void washingInvalidatesPixelsWithoutDiscardingCanvas() {
        SoilState state = new SoilState(1);

        try (var image = new NativeImage(64, 64, true)) {
            skin = image;
            state.outer.original[0] = 0xffffffff;
            state.outer.hit(0, 0, true);
            generated.put("skin", "canvas");
            skinVersion = state.outer.version;
            soilSource = state;
            state.outer.clear();
            assertFalse(prepareSkinUpload(state, true));
            assertNull(soilSource);
            state.outer.hit(0, 0xff0000, true);
            assertTrue(prepareSkinUpload(state, true));
            assertEquals("original", skinOrOriginal(state, "original", id -> id));
            assertEquals("canvas", generated.get("skin"));
        }
    }

    // 值相同的独立标识和读取失败均不得阻断其他返回值注入
    @Test
    void unchangedSkinLeavesCallbackOpen() {
        CallbackInfoReturnable<String> callback = new CallbackInfoReturnable<>("skin", true, "original");

        replaceIfChanged(callback, new String("original"));
        replaceIfChanged(callback, null);
        assertFalse(callback.isCancelled());
        replaceIfChanged(callback, "modified");
        assertTrue(callback.isCancelled());
        assertEquals("modified", callback.getReturnValue());
    }
}
