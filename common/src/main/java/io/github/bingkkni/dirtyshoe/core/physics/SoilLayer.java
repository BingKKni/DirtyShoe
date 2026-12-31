package io.github.bingkkni.dirtyshoe.core.physics;

import java.util.Arrays;
import java.util.function.IntPredicate;

// 单层脏污像素网格（皮肤内层、皮肤外层、靴子或护腿各独立持有一份）
public final class SoilLayer {
    // 脏污层物理阈值与底色倍率常量
    public static final class Const {
        public static final int DEFAULT_ORIGINAL_ARGB = 0xffb6a58d; // 默认占位底色 ARGB
        public static final int DEFAULT_TINT_RGB = 0x171719; // 默认普通灰尘 RGB 色调
        public static final int MIN_ALPHA = 16; // 判定贴图原像素非透明的最小 Alpha 通道值
        public static final int MAX_HITS_ACCUM = 127; // 单像素运行期累计命中次数上限
        public static final int MAX_HITS_BYTE = 255; // 单像素序列化字节可表示的命中次数上限
        public static final float DIRTY_THRESHOLD = 0.00001f; // 判定像素带污渍的最低浓度阈值
        public static final float MAX_DEPTH = 0.95f; // 自然沉积的单像素浓度上限
        public static final float FIRST_HIT_DEPTH = 0.30f; // 干净像素首次沾灰的浓度增量
        public static final float LOOSE_RATIO = 0.3f; // 浮尘占新增灰尘浓度的比例
        public static final float SHAKE_DECAY = 0.005f; // 单次干燥跳跃抖落浮尘的比例
        public static final double WASH_EPSILON = 1e-7; // 清洗归零的浮点容差
        public static final double BRIGHT_MULTIPLIER = 1.08; // 浅色材质灰尘显色倍率
        public static final double DARK_MULTIPLIER = 0.86; // 深色材质灰尘显色倍率
        public static final double NORMAL_MULTIPLIER = 1.0; // 中性色及自然肤色灰尘显色倍率

        private Const() {}
    }

    public final float[] depth = new float[LegPixel.Const.COUNT];
    public final float[] loose = new float[LegPixel.Const.COUNT];
    public final int[] tint = new int[LegPixel.Const.COUNT];
    public final int[] original = new int[LegPixel.Const.COUNT];
    private final byte[] hits = new byte[LegPixel.Const.COUNT];
    private int dirtyCount;
    public long version;
    public boolean sampled;
    SoilState outerOwner;

    // 物理、指令与统计只处理贴图存在且未被玩家隐藏的像素
    boolean visible(int i) {
        return outerOwner == null ? exists(i) : outerOwner.outerVisible(i);
    }

    // 初始化干净的脏污层并填充默认占位底色与默认灰尘色调
    public SoilLayer() {
        Arrays.fill(original, Const.DEFAULT_ORIGINAL_ARGB);
        Arrays.fill(tint, Const.DEFAULT_TINT_RGB);
    }

    // 获取指定像素的无符号命中次数，越界视为未命中
    public int hits(int i) {
        return i >= 0 && i < hits.length ? Byte.toUnsignedInt(hits[i]) : 0;
    }

    // 获取当前处于脏污状态的像素总数
    public int dirtyCount() {
        return dirtyCount;
    }

    // 判断整层是否完全干净
    public boolean isEmpty() {
        return dirtyCount == 0;
    }

    // 判断指定像素在原始皮肤或护甲贴图上是否存在可见像素
    public boolean exists(int i) {
        return (original[i] >>> 24) >= Const.MIN_ALPHA;
    }

    // 判断指定像素浓度是否超过可见脏污阈值
    public boolean dirty(int i) {
        return depth[i] > Const.DIRTY_THRESHOLD;
    }

    // 判断是否存在既有效又带污渍的像素，避免纯干净状态仍触发贴图合成
    public boolean hasVisibleSoil() {
        if (dirtyCount == 0) return false;
        for (int i = 0; i < depth.length; i++) {
            if (exists(i) && dirty(i)) return true;
        }
        return false;
    }

    // 从存档或同步包恢复单个像素并同步维护脏像素计数
    public void restorePixel(int i, float d, float l, int rgb, int h) {
        boolean wasDirty;
        boolean nowDirty;

        if (i < 0 || i >= depth.length) return;
        wasDirty = dirty(i);
        // 规范化深度、浮尘上限、颜色掩码与无符号命中次数
        depth[i] = clamp(d);
        loose[i] = Math.min(depth[i], clamp(l));
        tint[i] = rgb & 0xffffff;
        hits[i] = (byte) Math.max(0, Math.min(Const.MAX_HITS_BYTE, h));
        // 仅在跨越可见阈值时增减脏像素计数
        nowDirty = dirty(i);
        if (!wasDirty && nowDirty) dirtyCount++;
        else if (wasDirty && !nowDirty) dirtyCount--;
        version++;
    }

    // 整体复制另一层的脏污数据，不覆盖目标层已采样的原始贴图颜色
    public void copyFrom(SoilLayer other) {
        System.arraycopy(other.depth, 0, depth, 0, depth.length);
        System.arraycopy(other.loose, 0, loose, 0, loose.length);
        System.arraycopy(other.tint, 0, tint, 0, tint.length);
        System.arraycopy(other.hits, 0, hits, 0, hits.length);
        dirtyCount = other.dirtyCount;
        version++;
    }

    // 按视觉差异就地刷新远端同步数据，仅在污渍变化时递增版本号以减少贴图重传
    public boolean copyVisualIfChanged(SoilLayer incoming) {
        boolean changed;
        boolean d1;
        boolean d2;

        if (incoming == null) {
            if (dirtyCount == 0) return false;
            clear();
            return true;
        }
        changed = dirtyCount != incoming.dirtyCount;
        if (!changed) {
            for (int i = 0; i < depth.length; i++) {
                d1 = dirty(i);
                d2 = incoming.dirty(i);
                if (d1 != d2 || (d2 && (depth[i] != incoming.depth[i] || tint[i] != incoming.tint[i]))) {
                    changed = true;
                    break;
                }
            }
        }
        if (!changed) return false;
        System.arraycopy(incoming.depth, 0, depth, 0, depth.length);
        Arrays.fill(loose, 0.0f);
        System.arraycopy(incoming.tint, 0, tint, 0, tint.length);
        Arrays.fill(hits, (byte) 0);
        dirtyCount = incoming.dirtyCount;
        // 采样后保留透明遮罩，但仍须通知渲染器重新上传污渍
        if (!sampled) {
            for (int i = 0; i < depth.length; i++) {
                if (dirty(i) && !exists(i)) original[i] = Const.DEFAULT_ORIGINAL_ARGB;
            }
        }
        version++;
        return true;
    }

    // 写入远端同步过来的单像素视觉污渍并确保在贴图采样前也可渲染
    public void applyVisualPixel(int i, float d, int rgb) {
        if (i < 0 || i >= depth.length) return;
        restorePixel(i, d, 0.0f, rgb, 0);
        if (!sampled && dirty(i) && !exists(i)) original[i] = Const.DEFAULT_ORIGINAL_ARGB;
    }

    // 计算满足掩码条件的有效像素中已沾污的面积比例
    public double coverage(IntPredicate mask) {
        int total = 0;
        int dirty = 0;

        for (int i = 0; i < depth.length; i++) {
            if (visible(i) && mask.test(i)) {
                total++;
                if (dirty(i)) dirty++;
            }
        }
        // 用已脏有效像素数除以总有效像素数得到覆盖率
        return total == 0 ? 0.0 : (double) dirty / total;
    }

    // 计算全部有效脏污像素的平均浓度
    public double concentration() {
        int n = 0;
        double sum = 0.0;

        if (dirtyCount == 0) return 0.0;
        for (int i = 0; i < depth.length; i++) {
            if (visible(i) && dirty(i)) {
                // 仅累计有效且可见的污渍
                sum += depth[i];
                n++;
            }
        }
        // 平均浓度不含空白像素
        return n == 0 ? 0.0 : sum / n;
    }

    // 统计满足掩码条件的有效像素总数
    public int count(IntPredicate mask) {
        int n = 0;

        for (int i = 0; i < depth.length; i++) {
            if (visible(i) && mask.test(i)) n++;
        }
        return n;
    }

    // 对指定像素施加一次沾染，随累计命中次数递减单次增浓幅度
    public void hit(int i, int color, boolean floating) {
        int hit = Byte.toUnsignedInt(hits[i]);
        float increment;

        // 首次沾染增幅最大，随后逐步放缓至微增档位
        increment = hit == 0 ? Const.FIRST_HIT_DEPTH : hit < 3 ? 0.20f : 0.05f;
        add(i, increment, color, floating);
        hits[i] = (byte) Math.min(Const.MAX_HITS_ACCUM, hit + 1);
    }

    // 叠加浓度并按新增占比混色，浮尘同步计入可被跳跃抖落的松散分量
    private void add(int i, float increment, int color, boolean floating) {
        float before = depth[i];
        float after;
        boolean wasDirty;

        // 累加浓度并截断到单像素上限
        after = Math.min(Const.MAX_DEPTH, before + increment);
        if (after <= before) return;
        wasDirty = dirty(i);
        // 按本次新增厚度占总厚度的比例与新污渍颜色混合
        tint[i] = mix(tint[i], color, (after - before) / after);
        depth[i] = after;
        // 若属于普通浮尘，按固定比例记入松散可抖落分量
        if (floating) loose[i] += (after - before) * Const.LOOSE_RATIO;
        if (!wasDirty && dirty(i)) dirtyCount++;
        version++;
    }

    // 清洗指定像素的污渍并保持松散浮尘比例不变，返回实际洗掉的浓度
    public double wash(int i, double amount) {
        float before = depth[i];
        float after;

        if (amount <= 0.0 || !dirty(i)) return 0.0;
        // 扣减本次清洗量得到剩余浓度
        after = (float) (before - amount);
        // 量化读盘后的像素多次扣减可能残留极小浮点尾数，跌破脏污阈值即彻底清零以保证编码脏计数一致
        if (amount >= before - Const.WASH_EPSILON || !(after > Const.DIRTY_THRESHOLD)) {
            clear(i);
            return before;
        }
        depth[i] = after;
        // 按剩余浓度比例同步缩减松散浮尘量
        loose[i] *= after / before;
        hits[i] = hitsForDepth(after);
        version++;
        return before - after;
    }

    // 清空单个像素的脏污记录
    public void clear(int i) {
        if (dirty(i)) dirtyCount--;
        depth[i] = 0.0f;
        loose[i] = 0.0f;
        hits[i] = 0;
        version++;
    }

    // 清空整层所有脏污记录
    public void clear() {
        Arrays.fill(depth, 0.0f);
        Arrays.fill(loose, 0.0f);
        Arrays.fill(hits, (byte) 0);
        dirtyCount = 0;
        version++;
    }

    // 干燥跳跃时抖落少量浮尘，不影响已固着灰尘与浑水污渍
    public void shake(float fraction) {
        float loss;
        float nextLoose;
        float nextDepth;
        boolean wasDirty;

        if (!Float.isFinite(fraction) || fraction <= 0.0f) return;
        // 限制单次抖落比例不超过现有浮尘总量
        fraction = Math.min(1.0f, fraction);
        if (dirtyCount == 0) return;
        for (int i = 0; i < depth.length; i++) {
            if (loose[i] <= 0.0f || !visible(i)) continue;
            wasDirty = dirty(i);
            // 按当前剩余浮尘量的指定比例计算单次抖落损失
            loss = loose[i] * fraction;
            // 扣除抖落的浮尘并从总浓度同步扣除相同损失
            nextLoose = Math.max(0.0f, loose[i] - loss);
            nextDepth = Math.max(0.0f, depth[i] - loss);
            if (nextLoose == loose[i] && nextDepth == depth[i]) continue;
            loose[i] = nextLoose;
            depth[i] = nextDepth;
            // 抖落后跨过脏污阈值时必须清零残值，防止后续编码计数错位
            if (wasDirty && !dirty(i)) {
                // 扣减已清洁的像素数
                dirtyCount--;
                depth[i] = 0.0f;
                loose[i] = 0.0f;
                hits[i] = 0;
            }
            version++;
        }
    }

    // 统计全部可见脏污像素的平均色调，无脏可见像素时返回 -1
    public int representativeTint() {
        int count = 0;
        int rgb;
        long rSum = 0L;
        long gSum = 0L;
        long bSum = 0L;

        if (dirtyCount == 0) return -1;
        for (int i = 0; i < depth.length; i++) {
            if (!visible(i) || !dirty(i)) continue;
            rgb = tint[i];
            // 分别累加三通道以便按可见脏像素数求均值
            rSum += (rgb >> 16) & 255;
            gSum += (rgb >> 8) & 255;
            bSum += rgb & 255;
            count++;
        }
        if (count == 0) return -1;
        // 将三通道均值重新打包为 RGB
        return ((int) (rSum / count) << 16) | ((int) (gSum / count) << 8) | (int) (bSum / count);
    }

    // 统一设置可见污渍深度，用于整层清除或完全染深
    public void setDepth(float value) {
        value = clamp(value);
        for (int i = 0; i < depth.length; i++) {
            if (visible(i) && dirty(i)) setPixelDepth(i, value, StainMaterial.Const.DEFAULT_DUST);
        }
    }

    // 按指定材质增添新污渍或调整原污渍深度，已脏像素保留原色调与固着比例
    void setPixelDepth(int i, float value, StainMaterial material) {
        if (i < 0 || i >= depth.length || !Float.isFinite(value)) return;
        // 规范化手动浓度到有效区间
        value = clamp(value);
        if (depth[i] == value) return;
        if (!(value > Const.DIRTY_THRESHOLD)) {
            clear(i);
        } else if (!dirty(i)) {
            // 新沾位置采用传入材质的色调与浮尘比例
            restorePixel(i, value, value * material.looseRatio(), material.tintRgb(), 1);
        } else {
            // 浮尘随总浓度同比缩放，完全固着的沉积物仍不受跳跃影响
            loose[i] = loose[i] / depth[i] * value;
            depth[i] = value;
            hits[i] = hitsForDepth(value);
            version++;
        }
    }

    // 根据浓度区间反推对应的命中档位
    private static byte hitsForDepth(float value) {
        return (byte) (value < 0.3f ? 1 : value < 0.5f ? 2 : value < 0.7f ? 3 : 4);
    }

    // 将浮点浓度限制在有效范围并过滤 NaN
    private static float clamp(float value) {
        return Float.isNaN(value) ? 0.0f : Math.max(0.0f, Math.min(1.0f, value));
    }

    // 按权重线性插值混合两个 RGB 颜色
    public static int mix(int a, int b, float f) {
        int r;
        int g;
        int bl;

        // 分别对红、绿、蓝三通道执行线性插值
        r = Math.round(((a >> 16) & 255) * (1.0f - f) + ((b >> 16) & 255) * f);
        g = Math.round(((a >> 8) & 255) * (1.0f - f) + ((b >> 8) & 255) * f);
        bl = Math.round((a & 255) * (1.0f - f) + (b & 255) * f);
        // 将插值后的通道打包成 RGB
        return (r << 16) | (g << 8) | bl;
    }

    // 根据原始像素亮度与色相计算灰尘显色/附着倍率
    public static double colorMultiplier(int argb) {
        double r;
        double g;
        double b;
        double brightness;
        boolean warmSkin;

        // 归一化 RGB 通道并按感知亮度公式计算明度
        r = ((argb >> 16) & 255) / 255.0;
        g = ((argb >> 8) & 255) / 255.0;
        b = (argb & 255) / 255.0;
        brightness = 0.2126 * r + 0.7152 * g + 0.0722 * b;
        // 暖色中等饱和度肤色优先判定为标准倍率，避免误归入浅米色或深棕色区间
        warmSkin = r > 0.48 && r > g && g > b && r - g < 0.28 && g - b < 0.24 && b > 0.22 && brightness > 0.43;
        if (warmSkin) return Const.NORMAL_MULTIPLIER;
        // 高亮低饱和浅色更容易显脏
        if (brightness > 0.78 && Math.max(r, Math.max(g, b)) - Math.min(r, Math.min(g, b)) < 0.22) {
            return Const.BRIGHT_MULTIPLIER;
        }
        // 低亮度或深棕暗色显脏较弱
        if (brightness < 0.24 || (r > g && g >= b && brightness < 0.43)) {
            return Const.DARK_MULTIPLIER;
        }
        return Const.NORMAL_MULTIPLIER;
    }
}
