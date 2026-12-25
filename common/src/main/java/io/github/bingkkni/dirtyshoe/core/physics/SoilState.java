package io.github.bingkkni.dirtyshoe.core.physics;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.function.IntPredicate;

// 单个玩家的整体脏污物理状态，协调护甲层与皮肤内外层的遮挡、沾染与清洗
public final class SoilState {
    // 沾染预算上限、护甲保护阈值与清洗步长常量
    public static final class Const {
        public static final int MAX_WALK_OPERATIONS = 4096; // 单次行走最大沾灰结算次数
        public static final int MAX_STAIN_OPERATIONS = 8192; // 单次浑水最大浸染结算次数
        public static final double WALK_DIVISOR = 32.0; // 行走距离换算为沾灰预算的基准除数
        public static final double COLOR_MAX_MULTIPLIER = 1.08; // 拒绝采样使用的底色倍率上界
        public static final double ARMOR_PROTECT_LIMIT = 0.6999; // 护甲优先拦截灰尘的浓度阈值
        public static final double SATURATION_LIMIT = 0.9499; // 单像素接近饱和时的浓度上限
        public static final double SPREAD_RATIO = 0.35; // 优先向未脏像素扩散的覆盖率阈值
        public static final int SEDIMENT_BASE_RGB = 0x10120f; // 浑水沉积泥垢压暗基准色
        public static final float SEDIMENT_MIX = 0.38f; // 群系水色混入泥垢基准色的比例
        public static final int CHANNEL_LOW = 0; // 低覆盖上限浑水浸染预算通道
        public static final int CHANNEL_HIGH = 1; // 高覆盖上限浑水浸染预算通道
        public static final double WASH_STEP_DISTANCE = 0.5; // 每次结算清洗预算所需的移动步长
        public static final double WASH_MAX_VISIT = 0.05; // 单轮访问单个像素最多洗去的浓度
        public static final double WASH_EPSILON = 1e-7; // 预算与阈值比较的浮点容差

        private Const() {}
    }

    public final SoilLayer inner = new SoilLayer();
    public final SoilLayer outer = new SoilLayer();
    public SoilLayer boots;
    public SoilLayer leggings;
    public boolean armorCheck = true;
    public boolean leftOuter = true;
    public boolean rightOuter = true;
    private final SplittableRandom random;
    private double dustBudget;
    private final double[] stainBudgets = new double[2];
    private long contacts;
    private final int[] contactPixels = new int[LegPixel.Const.COUNT];
    private final int[] candidates = new int[LegPixel.Const.COUNT];
    private final boolean[] coveredPixels = new boolean[LegPixel.Const.COUNT];

    // 使用指定随机种子初始化玩家脏污状态，外层默认标记为透明等待实际贴图采样
    public SoilState(long seed) {
        this.random = new SplittableRandom(seed);
        outer.outerOwner = this;
        Arrays.fill(outer.original, 0);
    }

    // 获取累计有效沾灰接触次数
    public long contacts() {
        return contacts;
    }

    // 获取尚未消耗的行走沾灰小数预算
    public double dustBudget() {
        return dustBudget;
    }

    // 获取指定通道的浑水浸染小数预算
    public double stainBudget(int channel) {
        return stainBudgets[channel];
    }

    // 从存档或同步包恢复全部标量状态
    public void restoreScalars(boolean armorCheck, long contacts, double dustBudget, double stain0, double stain1) {
        this.armorCheck = armorCheck;
        this.contacts = Math.max(0L, contacts);
        this.dustBudget = validBudget(dustBudget) ? dustBudget : 0.0;
        stainBudgets[Const.CHANNEL_LOW] = validBudget(stain0) ? stain0 : 0.0;
        stainBudgets[Const.CHANNEL_HIGH] = validBudget(stain1) ? stain1 : 0.0;
    }

    // 结算后只允许保留不足一次操作的非负预算
    public static boolean validBudget(double value) {
        return value >= 0.0 && value < 1.0;
    }

    // 仅清空皮肤内外层与积累预算（死亡重生时保留护甲脏污记录）
    public void clearSkinOnly() {
        inner.clear();
        outer.clear();
        contacts = 0L;
        dustBudget = 0.0;
        Arrays.fill(stainBudgets, 0.0);
    }

    // 按从外到内的遮挡顺序返回当前参与模拟的有效图层列表
    public List<SoilLayer> layers() {
        boolean hasBoots = armorCheck && boots != null;
        boolean hasLegs = armorCheck && leggings != null;

        if (hasBoots && hasLegs) return List.of(boots, leggings, outer, inner);
        if (hasBoots) return List.of(boots, outer, inner);
        if (hasLegs) return List.of(leggings, outer, inner);
        return List.of(outer, inner);
    }

    // 判断指定像素处的皮肤外层是否有效且玩家开启显示
    public boolean outerVisible(int i) {
        return outer.exists(i) && (LegPixel.LEGS[i] == LegPixel.Const.LEG_RIGHT ? rightOuter : leftOuter);
    }

    // 返回指定像素位置最外侧暴露在外的图层
    public SoilLayer exposed(int i) {
        if (armorCheck && boots != null && boots.exists(i)) return boots;
        if (armorCheck && leggings != null && leggings.exists(i)) return leggings;
        return outerVisible(i) ? outer : inner;
    }

    // 决定下一次沾染应落到哪一层：护甲未达保护阈值前优先挡灰，达到后再渗透至皮肤
    public SoilLayer target(int i) {
        if (armorCheck && boots != null && boots.exists(i) && boots.depth[i] < Const.ARMOR_PROTECT_LIMIT) return boots;
        if (armorCheck && leggings != null && leggings.exists(i) && leggings.depth[i] < Const.ARMOR_PROTECT_LIMIT) return leggings;
        if (outerVisible(i)) {
            if (!outer.dirty(i)) return outer;
            if (!inner.dirty(i)) return inner;
            if (outer.depth[i] < Const.SATURATION_LIMIT || inner.depth[i] < Const.SATURATION_LIMIT) {
                return outer.depth[i] <= inner.depth[i] ? outer : inner;
            }
        } else if (inner.depth[i] < Const.SATURATION_LIMIT) {
            return inner;
        }
        // 皮肤接近饱和时，护甲继续吸收剩余灰尘直至浓度上限
        if (armorCheck && boots != null && boots.exists(i) && boots.depth[i] < Const.SATURATION_LIMIT) return boots;
        if (armorCheck && leggings != null && leggings.exists(i) && leggings.depth[i] < Const.SATURATION_LIMIT) return leggings;
        return outerVisible(i) ? outer : inner;
    }

    // 按地面接触权重计算满足掩码像素的平均底色附着倍率
    public double meanColor(IntPredicate mask) {
        double sum = 0.0;
        double weights = 0.0;
        double weight;
        SoilLayer layer;

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (!mask.test(i)) continue;
            layer = target(i);
            if (!layer.exists(i)) continue;
            weight = LegPixel.GROUND_WEIGHTS[i];
            // 按逻辑像素的地面接触权重加权累加原色倍率
            sum += SoilLayer.colorMultiplier(layer.original[i]) * weight;
            weights += weight;
        }
        // 用命中区域的总权重归一化原色倍率
        return weights == 0.0 ? 1.0 : sum / weights;
    }

    // 根据行走距离与环境综合倍率推进灰尘沉积
    public void walk(double distance, double multiplier) {
        int operations;
        int total;
        int covered;
        int count;
        int chosen;
        double ceiling;
        double sum;
        double cleanSum;
        boolean spread;
        SoilLayer layer;
        SoilLayer exp;

        if (!Double.isFinite(distance) || distance <= 0.0 || !Double.isFinite(multiplier) || multiplier <= 0.0) return;
        // 提取有界操作次数，丢弃超出上限的整数积压与溢出余量
        dustBudget += distance * multiplier * Const.COLOR_MAX_MULTIPLIER / Const.WALK_DIVISOR;
        operations = Math.min(Const.MAX_WALK_OPERATIONS, (int) dustBudget);
        dustBudget = Double.isFinite(dustBudget) ? dustBudget % 1.0 : 0.0;
        for (int n = 0; n < operations; n++) {
            // 按累计接触次数逐渐提高可沾染高度
            ceiling = Math.min(12.0, 3.0 + contacts / 45.0);
            total = covered = count = 0;
            sum = cleanSum = 0.0;
            for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                if (LegPixel.HEIGHTS[i] > ceiling) continue;
                exp = exposed(i);
                if (!exp.exists(i)) continue;
                // 统计可接触范围内已有污渍的像素比例
                total++;
                coveredPixels[i] = exp.dirty(i);
                if (coveredPixels[i]) covered++;
                layer = target(i);
                if (!layer.exists(i) || layer.depth[i] >= Const.SATURATION_LIMIT) continue;
                // 一次扫描同时准备全部候选和未覆盖候选的权重
                candidates[count++] = i;
                sum += LegPixel.GROUND_WEIGHTS[i];
                if (!coveredPixels[i]) cleanSum += LegPixel.GROUND_WEIGHTS[i];
            }
            // 低覆盖时只向干净像素扩散
            spread = covered < total * Const.SPREAD_RATIO;
            if (spread) sum = cleanSum;
            if (sum == 0.0) break;
            chosen = draw(count, sum, spread);
            layer = target(chosen);
            // 通过拒绝采样应用像素原色倍率，避免改变不同颜色像素之间的抽中分布
            if (random.nextDouble() <= SoilLayer.colorMultiplier(layer.original[chosen]) / Const.COLOR_MAX_MULTIPLIER) {
                layer.hit(chosen, SoilLayer.Const.DEFAULT_TINT_RGB, true);
                if (contacts < Long.MAX_VALUE) contacts++;
            }
        }
    }

    // 按接触权重抽取候选，浮点尾差归入最后一个有效像素
    private int draw(int count, double sum, boolean cleanOnly) {
        int chosen = -1;
        int pixel;
        // 将随机落点映射到累计权重区间
        double draw = random.nextDouble() * sum;

        for (int n = 0; n < count; n++) {
            pixel = candidates[n];
            if (cleanOnly && coveredPixels[pixel]) continue;
            chosen = pixel;
            // 逐项扣减权重直至落入目标区间
            draw -= LegPixel.GROUND_WEIGHTS[pixel];
            if (draw <= 0.0) break;
        }
        return chosen;
    }

    // 模拟沼泽等浑水对浸水区域像素的局部染色与固着沉积
    public void stain(boolean[] mask, double coverageIncrease, double cap, int waterColor) {
        int count = 0;
        int channel;
        int operations;
        int sediment;
        int covered = 0;
        int eligible;
        int pixel;
        int chosen;
        double threshold;
        double sum;
        boolean expand;
        SoilLayer exp;
        SoilLayer layer;

        if (mask == null || !Double.isFinite(coverageIncrease) || coverageIncrease <= 0.0 || !(cap > 0.0 && cap <= 1.0)) return;
        // 压缩接触掩码并建立初始覆盖计数
        for (int i = 0; i < Math.min(mask.length, LegPixel.Const.COUNT); i++) {
            if (!mask[i]) continue;
            exp = exposed(i);
            if (!exp.exists(i)) continue;
            contactPixels[count++] = i;
            if (exp.dirty(i)) covered++;
        }
        // 按覆盖上限区分静止与移动两条独立预算通道并累积浸染预算
        channel = cap <= 0.5 ? Const.CHANNEL_LOW : Const.CHANNEL_HIGH;
        stainBudgets[channel] += count * coverageIncrease * Const.COLOR_MAX_MULTIPLIER;
        operations = Math.min(Const.MAX_STAIN_OPERATIONS, (int) stainBudgets[channel]);
        // 不将限流丢弃的操作转移到后续帧
        stainBudgets[channel] = Double.isFinite(stainBudgets[channel]) ? stainBudgets[channel] % 1.0 : 0.0;
        if (operations <= 0) return;
        // 水体本身半透明，将群系水色与深色泥垢基底混合得到实际沉积色
        sediment = SoilLayer.mix(Const.SEDIMENT_BASE_RGB, waterColor, Const.SEDIMENT_MIX);
        // 计算本次浸水区域允许扩展的最大脏像素数阈值
        threshold = Math.floor(count * cap + Const.WASH_EPSILON);
        for (int n = 0; n < operations; n++) {
            expand = covered < threshold;
            sum = 0.0;
            eligible = 0;
            for (int j = 0; j < count; j++) {
                pixel = contactPixels[j];
                if (exposed(pixel).dirty(pixel) == expand || target(pixel).depth[pixel] >= Const.SATURATION_LIMIT) continue;
                // 仅累加当前浸水范围的有效候选权重
                candidates[eligible++] = pixel;
                sum += LegPixel.GROUND_WEIGHTS[pixel];
            }
            if (sum == 0.0) break;
            chosen = draw(eligible, sum, false);
            layer = target(chosen);
            // 拒绝采样应用像素原色倍率，且浑水污渍不可被跳跃抖落
            if (random.nextDouble() <= SoilLayer.colorMultiplier(layer.original[chosen]) / Const.COLOR_MAX_MULTIPLIER) {
                layer.hit(chosen, sediment, false);
                // 只有实际命中外露层才扩大可见覆盖面积
                if (expand && exposed(chosen).dirty(chosen)) covered++;
            }
        }
    }

    // 通过指令将当前各有效层调整到目标覆盖面积比例
    public void setCoverage(double value) {
        int count;
        int index;
        List<Integer> eligible = new ArrayList<>(LegPixel.Const.COUNT);

        for (SoilLayer layer : layers()) {
            eligible.clear();
            for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                if (layer.exists(i)) eligible.add(i);
            }
            // 按高度由低到高并辅以确定性哈希打散同高度像素顺序
            eligible.sort(Comparator.<Integer>comparingDouble(i -> LegPixel.HEIGHTS[i])
                .thenComparingInt(i -> Integer.rotateLeft(i * 0x9e3779b9, 11)));
            // 按目标覆盖比例换算应保留的脏污像素数量
            count = (int) Math.round(eligible.size() * value);
            for (int n = 0; n < eligible.size(); n++) {
                index = eligible.get(n);
                if (n >= count) layer.clear(index);
                else if (!layer.dirty(index)) layer.hit(index, SoilLayer.Const.DEFAULT_TINT_RGB, true);
            }
        }
    }

    // 通过指令统一修改现有污渍浓度，当前无污渍时返回 false
    public boolean setConcentration(double value) {
        boolean any = false;

        for (SoilLayer layer : layers()) {
            any |= layer.concentration() > 0.0;
            layer.setDepth((float) value);
        }
        return any;
    }

    // 对所有参与模拟的图层执行一次跳跃抖落浮尘
    public void shake() {
        for (SoilLayer layer : layers()) {
            layer.shake();
        }
    }

    // 单次清洗介质接触会话，累计入水基准污渍量并按移动步长分批淡化
    public static final class WashSession {
        private final Map<SoilLayer, boolean[]> seen = new IdentityHashMap<>();
        private final int[] candidates = new int[LegPixel.Const.COUNT];
        private final SplittableRandom random;
        private List<SoilLayer> active = List.of();
        private boolean armorCheck;
        private boolean leftOuter;
        private boolean rightOuter;
        private double base;
        private double budget;
        private double travel;

        // 使用指定种子初始化清洗会话
        public WashSession(long seed) {
            this.random = new SplittableRandom(seed);
        }

        // 记录新接触到清洗介质的脏污像素并将其浓度纳入本次清洗基准总量
        public void observe(List<SoilLayer> layers, boolean[] mask) {
            boolean changed = !active.equals(layers);
            boolean[] marked;
            SoilState owner;

            for (SoilLayer layer : layers) {
                owner = layer.outerOwner;
                if (owner == null) continue;
                changed |= armorCheck != owner.armorCheck || leftOuter != owner.leftOuter || rightOuter != owner.rightOuter;
                armorCheck = owner.armorCheck;
                leftOuter = owner.leftOuter;
                rightOuter = owner.rightOuter;
            }
            if (changed) {
                // 换装或切换可见性时解除旧层引用，不能继承先前的移动距离和预算
                active = List.copyOf(layers);
                seen.clear();
                base = budget = travel = 0.0;
            }

            for (SoilLayer layer : layers) {
                if (layer.isEmpty()) continue;
                marked = seen.computeIfAbsent(layer, ignored -> new boolean[LegPixel.Const.COUNT]);
                for (int i = 0; i < Math.min(mask.length, LegPixel.Const.COUNT); i++) {
                    if (mask[i] && layer.visible(i) && layer.dirty(i) && !marked[i]) {
                        marked[i] = true;
                        // 新接触像素只计入一次基准浓度
                        base += layer.depth[i];
                    }
                }
            }
        }

        // 按累计移动步长结算清洗预算并随机分散淡化最外层污渍，返回彻底洗净的像素数
        public int wash(List<SoilLayer> layers, boolean[] mask, double distance, double fraction) {
            int steps;
            int removed = 0;
            int candidateCount;
            int swapIndex;
            int pixelIndex;
            double before;
            boolean left = false;
            SoilLayer layer;

            if (!Double.isFinite(distance) || distance < 0.0 || !Double.isFinite(fraction) || fraction <= 0.0) return 0;
            observe(layers, mask);
            // 累计移动距离，每满一个清洗步长即按基准污渍总量追加一次清洗预算
            travel += distance;
            steps = (int) Math.floor((travel + 1e-9) / Const.WASH_STEP_DISTANCE);
            travel = Math.max(0.0, travel - steps * Const.WASH_STEP_DISTANCE) % Const.WASH_STEP_DISTANCE;
            if (steps == 0) return 0;
            // 清洗量不必超过全部参与层的理论总浓度
            budget = Math.min((double) layers.size() * LegPixel.Const.COUNT, budget + base * fraction * steps);
            // 每轮按需随机抽取接触区像素并限制单次访问扣减量，让污渍均匀自然淡出
            while (budget > Const.WASH_EPSILON) {
                candidateCount = 0;
                for (int i = 0; i < Math.min(mask.length, LegPixel.Const.COUNT); i++) {
                    if (mask[i] && outermostDirty(layers, i) != null) {
                        candidates[candidateCount++] = i;
                    }
                }
                if (candidateCount == 0) break;
                before = budget;
                for (int idx = 0; idx < candidateCount && budget > Const.WASH_EPSILON; idx++) {
                    // 按需抽取未访问的随机像素，预算用尽即停止洗牌
                    swapIndex = random.nextInt(idx, candidateCount);
                    pixelIndex = candidates[swapIndex];
                    candidates[swapIndex] = candidates[idx];
                    layer = outermostDirty(layers, pixelIndex);
                    if (layer == null) continue;
                    // 扣除实际洗去的浓度并更新剩余清洗预算
                    budget = Math.max(0.0, budget - layer.wash(pixelIndex, Math.min(Const.WASH_MAX_VISIT, budget)));
                    if (!layer.dirty(pixelIndex)) removed++;
                }
                if (budget >= before) break;
            }
            // 接触区域全部洗净后清空基准与预算，防止后续新沾污渍被旧预算误洗
            for (int i = 0; i < Math.min(mask.length, LegPixel.Const.COUNT); i++) {
                if (mask[i] && outermostDirty(layers, i) != null) {
                    left = true;
                    break;
                }
            }
            if (!left) {
                base = 0.0;
                budget = 0.0;
                seen.clear();
            }
            return removed;
        }

        // 查找指定像素坐标下最外层仍带污渍的图层，保证由外向内逐层清洗
        private SoilLayer outermostDirty(List<SoilLayer> layers, int i) {
            SoilLayer layer;

            for (int k = 0; k < layers.size(); k++) {
                layer = layers.get(k);
                if (!layer.isEmpty() && layer.visible(i) && layer.dirty(i)) return layer;
            }
            return null;
        }
    }
}
