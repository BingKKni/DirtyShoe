package io.github.bingkkni.dirtyshoe.client.render;

import com.mojang.blaze3d.platform.NativeImage;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// 跟踪玩家原始皮肤身份与合成就绪状态，仅由客户端主线程访问
public abstract class SkinCache<T> {
    // 皮肤资源尚未就绪时限制重试频率
    private static final class Const {
        private static final long RETRY_NANOS = 500_000_000L; // 失败重试间隔

        private Const() {}
    }

    private static long serial;
    private long retryAt;
    long skinVersion = Long.MIN_VALUE;
    protected long innerVersion = Long.MIN_VALUE;
    protected long outerVersion = Long.MIN_VALUE;
    protected long overlayInnerVersion = Long.MIN_VALUE;
    protected long overlayOuterVersion = Long.MIN_VALUE;
    private Object sourceId;
    private Object sourceTexture;
    private Object captured;
    final Map<String, T> generated = new HashMap<>();
    NativeImage skin;
    SoilState soilSource;
    protected SoilState overlaySource;
    SoilState sampledSoil;
    protected SoilState sampledOverlay;

    // 跨引擎重建保持纹理标识唯一，避免外部网格误命中旧缓存
    static String nextPath() {
        return "generated/" + serial++;
    }

    // 仅在替换确实生效时取消回调，允许其他皮肤模组继续处理原图
    public static <I> void replaceIfChanged(CallbackInfoReturnable<I> callback, I replacement) {
        if (replacement != null && !replacement.equals(callback.getReturnValue())) callback.setReturnValue(replacement);
    }

    // 来源变化时先使旧图失效，再由对应版本注销动态纹理
    final boolean beginRead(Object id, Object texture, Object pixels, Consumer<T> release) {
        long now = System.nanoTime();
        T previous;

        if (Objects.equals(id, sourceId) && texture == sourceTexture && pixels == captured
                && (skin != null || now - retryAt < 0L)) return false;
        sourceId = id;
        sourceTexture = texture;
        captured = pixels;
        // 下次失败重试按单调时钟限频，换源不受此限制
        retryAt = now + Const.RETRY_NANOS;
        skinVersion = Long.MIN_VALUE;
        innerVersion = outerVersion = overlayInnerVersion = overlayOuterVersion = Long.MIN_VALUE;
        sampledSoil = soilSource = overlaySource = sampledOverlay = null;
        if (skin != null) skin.close();
        skin = null;
        // 只清理皮肤，不能让换源影响同一玩家的护甲纹理
        previous = generated.remove("skin");
        if (previous != null) release.accept(previous);
        return true;
    }

    // 换皮或首次沾灰必须当场合成，仅同源的连续更新可以等常规刷新
    final boolean prepareSkinUpload(SoilState state, boolean deferUpdates) {
        if (skin == null) return false;
        if (!state.inner.hasVisibleSoil() && !state.outer.hasVisibleSoil()) {
            // 洗净后保留画布复用，但不能让节流把旧像素当成下一次沾灰的结果
            soilSource = null;
            return false;
        }
        return !deferUpdates || soilSource != state;
    }

    // 判断传入皮肤污渍来源是否包含可见像素
    private static boolean hasVisible(SoilState state) {
        return state != null && (state.inner.hasVisibleSoil() || state.outer.hasVisibleSoil());
    }

    // 双来源皮肤上传检查，任一来源带可见污渍时均允许触发合成
    protected final boolean prepareSkinUpload(SoilState ordinary, SoilState overlay, boolean deferUpdates) {
        if (skin == null) return false;
        if (!hasVisible(ordinary) && !hasVisible(overlay)) {
            soilSource = null;
            overlaySource = null;
            innerVersion = outerVersion = overlayInnerVersion = overlayOuterVersion = Long.MIN_VALUE;
            return false;
        }
        return !deferUpdates || soilSource != ordinary || overlaySource != overlay;
    }

    // 校验四路独立皮肤版本号与来源引用是否与上次上传完全一致
    protected final boolean skinVersionsMatch(SoilState ordinary, SoilState overlay) {
        long ordIn = ordinary == null ? Long.MIN_VALUE : ordinary.inner.version;
        long ordOut = ordinary == null ? Long.MIN_VALUE : ordinary.outer.version;
        long ovIn = overlay == null ? Long.MIN_VALUE : overlay.inner.version;
        long ovOut = overlay == null ? Long.MIN_VALUE : overlay.outer.version;

        return soilSource == ordinary && overlaySource == overlay
            && innerVersion == ordIn && outerVersion == ordOut
            && overlayInnerVersion == ovIn && overlayOuterVersion == ovOut;
    }

    // 记录双来源皮肤合成完成后的来源引用与四路独立版本号
    protected final void recordSkinUpload(SoilState ordinary, SoilState overlay) {
        soilSource = ordinary;
        overlaySource = overlay;
        innerVersion = ordinary == null ? Long.MIN_VALUE : ordinary.inner.version;
        outerVersion = ordinary == null ? Long.MIN_VALUE : ordinary.outer.version;
        overlayInnerVersion = overlay == null ? Long.MIN_VALUE : overlay.inner.version;
        overlayOuterVersion = overlay == null ? Long.MIN_VALUE : overlay.outer.version;
        skinVersion = 0L;
    }

    // 重建尚未完成时必须放行原皮肤，不能展示旧图或透明画布
    final <I> I skinOrOriginal(SoilState state, I original, Function<T, I> id) {
        T texture;

        if (skin == null || skinVersion == Long.MIN_VALUE || soilSource != state
                || !state.inner.hasVisibleSoil() && !state.outer.hasVisibleSoil()) return original;
        texture = generated.get("skin");
        return texture == null ? original : id.apply(texture);
    }

    // 双来源皮肤查询，未与当前普通及叠加来源匹配时回退原皮肤
    protected final <I> I skinOrOriginal(SoilState ordinary, SoilState overlay, I original, Function<T, I> id) {
        T texture;

        if (skin == null || skinVersion == Long.MIN_VALUE || soilSource != ordinary || overlaySource != overlay
                || (!hasVisible(ordinary) && !hasVisible(overlay))) return original;
        texture = generated.get("skin");
        return texture == null ? original : id.apply(texture);
    }
}
