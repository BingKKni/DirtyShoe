package io.github.bingkkni.dirtyshoe.core.physics;

import java.util.ArrayList;
import java.util.List;

// 玩家腿部标准逻辑像素网格定义，独立于具体贴图分辨率
public record LegPixel(
    int leg,
    int u,
    int v,
    int armorU,
    double x,
    double height,
    double z,
    boolean sole,
    double groundWeight
) {
    // 腿部像素网格尺寸与权重衰减常量
    public static final class Const {
        public static final int LEG_RIGHT = 0; // 右腿编号
        public static final int LEG_LEFT = 1; // 左腿编号
        public static final int PER_LEG = 224; // 单腿总逻辑像素数
        public static final int COUNT = PER_LEG * 2; // 双腿总逻辑像素数
        public static final double SOLE_WEIGHT = 8.0; // 脚底直接接触地面的采样权重
        public static final double HEIGHT_DECAY = 2.8; // 腿部侧面权重随高度衰减的特征常数
        public static final double BASE_WEIGHT = 0.025; // 高处侧面保底采样权重

        private Const() {}
    }

    public static final List<LegPixel> ALL = build(); // 双腿全部逻辑像素定义表
    public static final int[] LEGS = new int[Const.COUNT]; // 各像素所属腿部编号查表
    public static final double[] HEIGHTS = new double[Const.COUNT]; // 各像素离地高度查表
    public static final double[] GROUND_WEIGHTS = new double[Const.COUNT]; // 各像素地表沾灰权重查表

    static {
        LegPixel pixel;

        // 展平为原始类型数组，避免高频物理循环反复拆解记录对象
        for (int i = 0; i < Const.COUNT; i++) {
            pixel = ALL.get(i);
            LEGS[i] = pixel.leg;
            HEIGHTS[i] = pixel.height;
            GROUND_WEIGHTS[i] = pixel.groundWeight;
        }
    }

    // 创建单个腿部逻辑像素并预计算护甲镜像 U 坐标与沾灰权重
    public static LegPixel create(int leg, int u, int v, double x, double height, double z, boolean sole) {
        int armorU;
        double weight;

        // 原版人形模型的左腿启用了水平镜像，护甲贴图 U 坐标需要翻转对齐
        armorU = leg == Const.LEG_RIGHT
            ? u
            : (v < 4 ? (u < 8 ? 11 - u : 19 - u) : (u < 12 ? 11 - u : 27 - u));
        // 脚底取高权重，腿侧按高度指数衰减以自然呈现由下而上的沾灰分布
        weight = sole ? Const.SOLE_WEIGHT : Math.exp(-height / Const.HEIGHT_DECAY) + Const.BASE_WEIGHT;
        return new LegPixel(leg, u, v, armorU, x, height, z, sole, weight);
    }

    // 枚举左右腿四面侧壁及顶面、脚底全部逻辑像素
    private static List<LegPixel> build() {
        double a;
        double px;
        double pz;
        List<LegPixel> pixels = new ArrayList<>(Const.COUNT);

        for (int leg = 0; leg < 2; leg++) {
            // 四个侧面按列和高度自上而下展开
            for (int face = 0; face < 4; face++) {
                for (int y = 0; y < 12; y++) {
                    for (int x = 0; x < 4; x++) {
                        // 将格子索引居中到局部坐标系原点
                        a = x - 1.5;
                        px = switch (face) {
                            case 0 -> -2.0;
                            case 1 -> a;
                            case 2 -> 2.0;
                            default -> -a;
                        };
                        pz = switch (face) {
                            case 0 -> -a;
                            case 1 -> -2.0;
                            case 2 -> a;
                            default -> 2.0;
                        };
                        // 按面序展开侧面纹理列，将自上而下的行号换算为离地高度
                        pixels.add(create(leg, face * 4 + x, 4 + y, px, 11.5 - y, pz, false));
                    }
                }
            }
            // 顶面与脚底面像素
            for (int side = 0; side < 2; side++) {
                for (int z = 0; z < 4; z++) {
                    for (int x = 0; x < 4; x++) {
                        // 顶面与脚底共用居中坐标，按面选择纹理列和高度
                        pixels.add(create(leg, 4 + side * 4 + x, z, x - 1.5, side == 0 ? 12.0 : 0.0, z - 1.5, side == 1));
                    }
                }
            }
        }
        return List.copyOf(pixels);
    }

    // 计算当前像素在标准皮肤贴图中的 U 坐标
    public int skinU(boolean outer) {
        // 仅左腿内层需要横移到对应的纹理列
        return u + (leg == Const.LEG_LEFT && !outer ? 16 : 0);
    }

    // 计算当前像素在标准皮肤贴图中的 V 坐标
    public int skinV(boolean outer) {
        // 右腿按内外层选择行偏移，左腿两层共用起始行
        return v + (leg == Const.LEG_RIGHT ? (outer ? 32 : 16) : 48);
    }
}
