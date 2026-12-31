package io.github.bingkkni.dirtyshoe.core.physics;

import java.io.IOException;
import java.util.Arrays;

// 轻量皮肤腿部遮罩与底色显脏档位特征摘要，供客户端同步给权威服务端
public final class SkinMask {
    // 编解码布局、档位代表色及标准 64x32 护甲遮罩常量
    public static final class Const {
        public static final int HEADER_BYTES = 1; // 裤腿可见性开关字节数
        public static final int PIXEL_BYTES = LegPixel.Const.COUNT / 2; // 每字节打包两个像素特征的总字节数
        public static final int ENCODED_BYTES = HEADER_BYTES + PIXEL_BYTES; // 序列化固定总字节数
        public static final int FLAG_LEFT_OUTER = 1; // 左裤腿外层显示开关位
        public static final int FLAG_RIGHT_OUTER = 2; // 右裤腿外层显示开关位
        public static final int FLAG_MASK = FLAG_LEFT_OUTER | FLAG_RIGHT_OUTER; // 合法头标志位掩码
        public static final int DARK_ARGB = 0xff202020; // 深色档代表像素色
        public static final int NORMAL_ARGB = SoilLayer.Const.DEFAULT_ORIGINAL_ARGB; // 标准档代表像素色
        public static final int BRIGHT_ARGB = 0xfff0f0f0; // 浅色档代表像素色
        public static final double BOOTS_MAX_HEIGHT = 5.5; // 标准护甲靴子覆盖的最高侧面高度
        public static final double LEGGINGS_MIN_HEIGHT = 3.5; // 标准护甲护腿覆盖的最低侧面高度

        private Const() {}
    }

    // 皮肤底色显脏倍率档位编码
    public static final class Tier {
        public static final byte DARK = 0; // 深色弱显脏档
        public static final byte NORMAL = 1; // 标准显脏档
        public static final byte BRIGHT = 2; // 浅色强显脏档

        private Tier() {}
    }

    // 皮肤外层像素状态编码
    public static final class OuterState {
        public static final byte TRANSPARENT = 0; // 外层像素透明不存在
        public static final byte DARK = 1; // 外层可见且为深色档
        public static final byte NORMAL = 2; // 外层可见且为标准档
        public static final byte BRIGHT = 3; // 外层可见且为浅色档

        private OuterState() {}
    }

    public final boolean leftOuter;
    public final boolean rightOuter;
    private final byte[] innerTiers;
    private final byte[] outerStates;

    // 构造经校验的不可变皮肤遮罩对象
    private SkinMask(byte[] innerTiers, byte[] outerStates, boolean leftOuter, boolean rightOuter) {
        this.innerTiers = innerTiers;
        this.outerStates = outerStates;
        this.leftOuter = leftOuter;
        this.rightOuter = rightOuter;
    }

    // 从客户端已采样的皮肤状态提取轻量遮罩与底色倍率档位
    public static SkinMask capture(SoilState state) {
        byte[] inner = new byte[LegPixel.Const.COUNT];
        byte[] outer = new byte[LegPixel.Const.COUNT];

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            inner[i] = tierOf(state.inner.original[i]);
            // 透明状态占用首档，可见外层顺延编码
            outer[i] = state.outer.exists(i) ? (byte) (tierOf(state.outer.original[i]) + 1) : OuterState.TRANSPARENT;
        }
        return new SkinMask(inner, outer, state.leftOuter, state.rightOuter);
    }

    // 按当前采样结果逐像素对比，未变化时避免重复构造遮罩数组
    public boolean matches(SoilState state) {
        int outerState;

        if (state == null || leftOuter != state.leftOuter || rightOuter != state.rightOuter) return false;
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (innerTiers[i] != tierOf(state.inner.original[i])) return false;
            // 透明像素使用保留档位，存在的外层像素顺延编码
            outerState = state.outer.exists(i) ? tierOf(state.outer.original[i]) + 1 : OuterState.TRANSPARENT;
            if (outerStates[i] != outerState) return false;
        }
        return true;
    }

    // 将任意 ARGB 原色映射为对应的显脏倍率档位
    public static byte tierOf(int argb) {
        double multiplier = SoilLayer.colorMultiplier(argb);

        if (multiplier < SoilLayer.Const.NORMAL_MULTIPLIER) return Tier.DARK;
        if (multiplier > SoilLayer.Const.NORMAL_MULTIPLIER) return Tier.BRIGHT;
        return Tier.NORMAL;
    }

    // 返回档位编码对应的代表 ARGB 颜色
    private static int argbForTier(int tier) {
        return switch (tier) {
            case Tier.DARK -> Const.DARK_ARGB;
            case Tier.BRIGHT -> Const.BRIGHT_ARGB;
            default -> Const.NORMAL_ARGB;
        };
    }

    // 编码为定长紧凑字节数组（首字节存储开关位，后续每字节压缩存储两个像素特征）
    public byte[] encode() {
        int even;
        int odd;
        int low;
        int high;
        byte[] data = new byte[Const.ENCODED_BYTES];

        // 将左右裤腿外层显示状态打包进首字节低位
        data[0] = (byte) ((leftOuter ? Const.FLAG_LEFT_OUTER : 0) | (rightOuter ? Const.FLAG_RIGHT_OUTER : 0));
        for (int i = 0; i < Const.PIXEL_BYTES; i++) {
            // 每个字节对应相邻两个像素
            even = i * 2;
            odd = even + 1;
            // 低半字节和高半字节各自存放一个像素的内层档位与外层状态
            low = (innerTiers[even] << 2) | outerStates[even];
            // 奇数像素占高半字节
            high = (innerTiers[odd] << 2) | outerStates[odd];
            // 合并两组内外层特征
            data[Const.HEADER_BYTES + i] = (byte) ((high << 4) | low);
        }
        return data;
    }

    // 严格校验定长字节数组并解码为皮肤遮罩，拒绝非法长度、保留位及越界档位
    public static SkinMask decode(byte[] data) throws IOException {
        int flags;
        int packed;
        int low;
        int high;
        int innerLow;
        int innerHigh;
        int even;
        int odd;
        byte[] inner;
        byte[] outer;

        if (data == null || data.length != Const.ENCODED_BYTES) {
            throw new IOException("Invalid skin mask length");
        }
        flags = Byte.toUnsignedInt(data[0]);
        // 拒绝未定义的头部标志
        if ((flags & ~Const.FLAG_MASK) != 0) {
            throw new IOException("Invalid skin mask flags");
        }
        inner = new byte[LegPixel.Const.COUNT];
        outer = new byte[LegPixel.Const.COUNT];
        for (int i = 0; i < Const.PIXEL_BYTES; i++) {
            // 从无符号字节拆出两个像素
            packed = Byte.toUnsignedInt(data[Const.HEADER_BYTES + i]);
            low = packed & 0x0f;
            high = packed >>> 4;
            // 提取各像素的内层色阶
            innerLow = low >>> 2;
            innerHigh = high >>> 2;
            if (innerLow > Tier.BRIGHT || innerHigh > Tier.BRIGHT) {
                throw new IOException("Invalid skin mask tier");
            }
            // 还原连续像素下标
            even = i * 2;
            odd = even + 1;
            inner[even] = (byte) innerLow;
            // 低位保存外层透明度与色阶
            outer[even] = (byte) (low & 0x03);
            inner[odd] = (byte) innerHigh;
            // 提取奇数像素的外层特征
            outer[odd] = (byte) (high & 0x03);
        }
        return new SkinMask(
            inner,
            outer,
            // 分别恢复左右裤腿开关
            (flags & Const.FLAG_LEFT_OUTER) != 0,
            (flags & Const.FLAG_RIGHT_OUTER) != 0
        );
    }

    // 将遮罩应用至目标皮肤状态以还原外层可见性与底色倍率，并保留既有脏污像素
    public void applyTo(SoilState state) {
        state.leftOuter = leftOuter;
        state.rightOuter = rightOuter;
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            state.inner.original[i] = argbForTier(innerTiers[i]);
            state.outer.original[i] = outerStates[i] == OuterState.TRANSPARENT
                ? 0
                // 跳过透明状态还原可见色阶
                : argbForTier(outerStates[i] - 1);
        }
        state.inner.sampled = true;
        state.outer.sampled = true;
    }

    // 为服务端模拟写入标准 64x32 人形靴子或护腿默认遮罩
    public static void applyStandardArmorMask(SoilLayer layer, boolean boots) {
        boolean covered;
        LegPixel pixel;

        if (layer == null) return;
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            pixel = LegPixel.ALL.get(i);
            covered = boots
                ? (pixel.sole() || pixel.height() <= Const.BOOTS_MAX_HEIGHT)
                : (!pixel.sole() && pixel.height() >= Const.LEGGINGS_MIN_HEIGHT);
            layer.original[i] = covered ? Const.NORMAL_ARGB : 0;
        }
        layer.sampled = true;
    }

    // 比较两份遮罩内容是否完全一致，供客户端按需上报变更
    @Override
    public boolean equals(Object obj) {
        if (this == obj) return true;
        if (!(obj instanceof SkinMask other)) return false;
        return leftOuter == other.leftOuter
            && rightOuter == other.rightOuter
            && Arrays.equals(innerTiers, other.innerTiers)
            && Arrays.equals(outerStates, other.outerStates);
    }

    // 计算遮罩内容哈希值
    @Override
    public int hashCode() {
        int result = Boolean.hashCode(leftOuter);

        // 合并裤腿开关与像素特征哈希
        result = 31 * result + Boolean.hashCode(rightOuter);
        result = 31 * result + Arrays.hashCode(innerTiers);
        result = 31 * result + Arrays.hashCode(outerStates);
        return result;
    }
}
