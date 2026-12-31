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
        public static final int SEDIMENT_BASE_RGB = 0x10120f; // 浑水沉积泥垢压暗基准色
        public static final int CHANNEL_LOW = 0; // 低覆盖上限浑水浸染预算通道
        public static final int CHANNEL_HIGH = 1; // 高覆盖上限浑水浸染预算通道
        public static final float MIN_MANUAL_DEPTH = Math.nextUp(SoilLayer.Const.DIRTY_THRESHOLD); // 保住既有落点的最小非零指令浓度
        public static final float SEDIMENT_MIX = 0.38f; // 群系水色混入泥垢基准色的比例
        public static final double WALK_DIVISOR = 16.0; // 行走距离换算为沾灰预算的基准除数
        public static final double WALK_START_HEIGHT = 3.0; // 最初可被行走扬尘触及的高度
        public static final double WALK_CONTACTS_PER_HEIGHT = 45.0; // 扬尘每升高一格所需的接触次数
        public static final double MANUAL_ACTIVE_WEIGHT = Arrays.stream(LegPixel.GROUND_WEIGHTS).sum() * 0.5; // 估算扩散与饱和期间仍可命中的平均总权重
        public static final double SAVED_DEPTH_STEP = 1.0 / 65535; // 完整存档浓度量化步长
        public static final double DEPTH_TOLERANCE = SAVED_DEPTH_STEP * 0.5 + Math.ulp(1.0f); // 量化与浮点舍入的均值容差
        public static final double COLOR_MAX_MULTIPLIER = 1.08; // 拒绝采样使用的底色倍率上界
        public static final double ARMOR_PROTECT_LIMIT = 0.6999; // 护甲优先拦截灰尘的浓度阈值
        public static final double SATURATION_LIMIT = 0.9499; // 单像素接近饱和时的浓度上限
        public static final double SPREAD_RATIO = 0.35; // 优先向未脏像素扩散的覆盖率阈值
        public static final double WASH_STEP_DISTANCE = 0.5; // 每次结算清洗预算所需的移动步长
        public static final double WASH_MAX_VISIT = 0.05; // 单轮访问单个像素最多洗去的浓度
        public static final double STEP_EPSILON = 1e-9; // 清洗步距的舍入容差
        public static final double WASH_EPSILON = 1e-7; // 预算与阈值比较的浮点容差

        private Const() {}
    }

    // 每层固定使用独立的采样序列，不随换装或隐藏其他层改变
    private static final class LayerSeed {
        private static final long INNER = 1; // 皮肤内层序号
        private static final long OUTER = 2; // 皮肤外层序号
        private static final long BOOTS = 3; // 靴子序号
        private static final long LEGGINGS = 4; // 护腿序号

        private LayerSeed() {}
    }

    // 手动沾染时各像素的首次命中时刻
    private record Landing(int pixel, double time) {
        // 越早沾灰的部位积灰越深，以平滑衰减保留高处的浅色飞溅
        private double tone() {
            // 将等待时间映射为递减的浓度权重
            return 1.0 / (1.0 + time);
        }
    }

    // 玩家护甲检测覆写规则
    public static final class ArmorOverride {
        public static final int FOLLOW = 0; // 跟随服务端配置
        public static final int ENABLE = 1; // 强制启用
        public static final int DISABLE = 2; // 强制禁用

        private ArmorOverride() {}

        // 校验持久化覆写范围
        public static boolean valid(int override) {
            return override >= FOLLOW && override <= DISABLE;
        }

        // 按玩家覆写优先解析生效值
        public static boolean resolve(int override, boolean globalConfig) {
            return switch (override) {
                case FOLLOW -> globalConfig;
                case ENABLE -> true;
                case DISABLE -> false;
                default -> throw new IllegalArgumentException("Invalid armor override");
            };
        }
    }

    private final long manualSeed;
    private long contacts;
    private double dustBudget;
    public int armorOverride = ArmorOverride.FOLLOW;
    public boolean armorCheck = true;
    public boolean leftOuter = true;
    public boolean rightOuter = true;
    public final SoilLayer inner = new SoilLayer();
    public final SoilLayer outer = new SoilLayer();
    public SoilLayer boots;
    public SoilLayer leggings;
    private final SplittableRandom random;
    private final double[] stainBudgets = new double[2];
    private final int[] contactPixels = new int[LegPixel.Const.COUNT];
    private final int[] candidates = new int[LegPixel.Const.COUNT];
    private final boolean[] coveredPixels = new boolean[LegPixel.Const.COUNT];

    // 使用指定随机种子初始化玩家脏污状态，外层默认标记为透明等待实际贴图采样
    public SoilState(long seed) {
        this.random = new SplittableRandom(seed);
        manualSeed = seed;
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
            // 累加参与平均的有效权重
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
        // 限制本次可执行的沾灰次数
        operations = Math.min(Const.MAX_WALK_OPERATIONS, (int) dustBudget);
        // 仅保留不足一次沾染的预算
        dustBudget = Double.isFinite(dustBudget) ? dustBudget % 1.0 : 0.0;
        for (int n = 0; n < operations; n++) {
            // 按累计接触次数逐渐提高可沾染高度
            ceiling = Math.min(12.0, Const.WALK_START_HEIGHT + contacts / Const.WALK_CONTACTS_PER_HEIGHT);
            total = covered = count = 0;
            sum = cleanSum = 0.0;
            for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                if (LegPixel.HEIGHTS[i] > ceiling) continue;
                exp = exposed(i);
                if (!exp.exists(i)) continue;
                // 统计可接触范围内已有污渍的像素比例
                total++;
                coveredPixels[i] = exp.dirty(i);
                // 统计已覆盖的落点
                if (coveredPixels[i]) covered++;
                layer = target(i);
                if (!layer.exists(i) || layer.depth[i] >= Const.SATURATION_LIMIT) continue;
                // 一次扫描同时准备全部候选和未覆盖候选的权重
                candidates[count++] = i;
                // 分别累计全部和未被遮挡像素的着地权重
                sum += LegPixel.GROUND_WEIGHTS[i];
                // 累计未覆盖落点的采样权重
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
                // 饱和前累计有效接触次数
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
            // 记录接触落点并推进样本计数
            contactPixels[count++] = i;
            // 累计已染色的接触像素数
            if (exp.dirty(i)) covered++;
        }
        // 按覆盖上限区分静止与移动两条独立预算通道并累积浸染预算
        channel = cap <= 0.5 ? Const.CHANNEL_LOW : Const.CHANNEL_HIGH;
        // 按可用像素数和目标增量累积染色预算
        stainBudgets[channel] += count * coverageIncrease * Const.COLOR_MAX_MULTIPLIER;
        // 限制当前通道的浸染次数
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
                // 累计候选像素的着地采样权重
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

    // 按默认灰尘材质调整各层有效面积覆盖率
    public void setCoverage(double value) {
        setCoverage(value, StainMaterial.Const.DEFAULT_DUST);
    }

    // 按各层有效面积只补足或移除差额，新沾区域采用指定材质并保留既有污渍
    public void setCoverage(double value, StainMaterial material) {
        int current;
        int target;
        StainMaterial active = material == null ? StainMaterial.Const.DEFAULT_DUST : material;
        List<Landing> spots;

        if (!(value >= 0.0 && value <= 1.0)) return;
        for (SoilLayer layer : layers()) {
            current = layer.count(layer::dirty);
            // 每层按自身可见像素总数取最接近目标比例的整数面积
            target = (int) Math.round(layer.count(i -> true) * value);
            if (target == current) continue;
            if (target == 0) {
                layer.setDepth(0.0f);
                continue;
            }
            spots = landings(layer, target < current);
            spots.sort(Comparator.comparingDouble(Landing::time));
            if (target < current) {
                // 褪去较晚才会沾灰的落点，优先留下鞋底和低处污渍
                for (int n = target; n < current; n++) layer.clear(spots.get(n).pixel);
            } else {
                // 新沾区域沿用本层平均深浅，干净图层则采用传入材质的初始浓度
                adjustDepth(layer, spots.subList(0, target - current),
                    current == 0 ? active.initialDepth() : layer.concentration(),
                    current == 0 ? SoilLayer.Const.MAX_DEPTH : 1.0, active);
            }
        }
    }

    // 调整各层可见污渍的平均浓度，无可调落点时不改动任何图层
    public boolean setConcentration(double value) {
        boolean any = false;

        if (!(value >= 0.0 && value <= 1.0)) return false;
        for (SoilLayer layer : layers()) {
            if (layer.concentration() == 0.0) continue;
            any = true;
            if (value == 0.0 || value == 1.0) layer.setDepth((float) value);
            else adjustDepth(layer, landings(layer, true), Math.max(Const.MIN_MANUAL_DEPTH, value), 1.0,
                StainMaterial.Const.DEFAULT_DUST);
        }
        return any;
    }

    // 计算当前最外露有效像素中已沾污的面积比例
    public double exposedCoverage() {
        int total = 0;
        int dirty = 0;
        SoilLayer exp;

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            exp = exposed(i);
            if (!exp.exists(i)) continue;
            total++;
            if (exp.dirty(i)) dirty++;
        }
        // 以全部外露有效像素数归一化脏像素占比
        return total == 0 ? 0.0 : (double) dirty / total;
    }

    // 计算当前最外露有效脏污像素的平均浓度
    public double exposedConcentration() {
        int count = 0;
        double sum = 0.0;
        SoilLayer exp;

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            exp = exposed(i);
            if (exp.exists(i) && exp.dirty(i)) {
                // 仅累计最外露可见污渍浓度
                sum += exp.depth[i];
                count++;
            }
        }
        // 无外露脏像素时返回零
        return count == 0 ? 0.0 : sum / count;
    }

    // 按固定腿部像素基数计算皮肤本体脏污占比，忽略外层裤腿显隐开关
    public double bodyCoverage() {
        int dirty = 0;

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            // 刻意不检查外层显隐开关，防止隐藏裤腿绕过覆盖率统计
            if ((inner.exists(i) && inner.dirty(i)) || (outer.exists(i) && outer.dirty(i))) dirty++;
        }
        // 使用完整腿部网格像素总数作分母
        return (double) dirty / LegPixel.Const.COUNT;
    }

    // 按行走扬尘高度和材质附着率生成无放回的加权命中顺序
    private List<Landing> landings(SoilLayer layer, boolean dirty) {
        long slot = layer == inner ? LayerSeed.INNER : layer == outer ? LayerSeed.OUTER
            : layer == boots ? LayerSeed.BOOTS : LayerSeed.LEGGINGS;
        double wait;
        double delay;
        double weight;
        // 独立序列不消耗正常行走的随机数，也不依赖当前穿戴的其他层
        SplittableRandom sampler = new SplittableRandom(manualSeed ^ slot);
        List<Landing> spots = new ArrayList<>(LegPixel.Const.COUNT);

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            // 每格固定取样一次，改变遮罩或连续调节面积时其他落点的次序不变
            wait = sampler.nextExponential();
            if (!layer.visible(i) || layer.dirty(i) != dirty) continue;
            // 将扬尘触及该高度前需要的行走接触次数折算为等待时间
            delay = Math.max(0.0, LegPixel.HEIGHTS[i] - Const.WALK_START_HEIGHT)
                * Const.WALK_CONTACTS_PER_HEIGHT / Const.MANUAL_ACTIVE_WEIGHT;
            // 指数等待时间除以有效命中权重，等价于按权重逐个抽取但无需重复扫描
            weight = LegPixel.GROUND_WEIGHTS[i] * SoilLayer.colorMultiplier(layer.original[i]);
            // 按权重折算首次命中的等待时间
            spots.add(new Landing(i, delay + wait / weight));
        }
        return spots;
    }

    // 按目标均值调整深浅，保留原有反差占可用范围的比例，避免反复调节后变成纯色
    private static void adjustDepth(SoilLayer layer, List<Landing> spots, double target, double ceiling, StainMaterial material) {
        double min = 1.0;
        double max = 0.0;
        double sum = 0.0;
        double toneSum = 0.0;
        double mean;
        double scale;
        double source;
        boolean uniform;

        for (Landing spot : spots) {
            source = layer.depth[spot.pixel];
            min = Math.min(min, source);
            max = Math.max(max, source);
            // 同时统计原始深浅和按命中早晚生成的自然色阶
            sum += source;
            // 累计各落点的初始色调
            toneSum += spot.tone();
        }
        // 同值指令忽略量化误差，仅在有足够色阶空间时为均匀旧污渍补充深浅差
        mean = sum / spots.size();
        uniform = max <= SoilLayer.Const.DIRTY_THRESHOLD || min == max;
        // 量化误差内保留已有浓度分布
        if (min > SoilLayer.Const.DIRTY_THRESHOLD && Math.abs(mean - target) <= Const.DEPTH_TOLERANCE
                && (!uniform || spots.size() == 1 || target <= Const.SAVED_DEPTH_STEP + Const.DEPTH_TOLERANCE
                    || target >= 1.0 - Const.DEPTH_TOLERANCE)) return;
        if (spots.size() == 1) {
            layer.setPixelDepth(spots.get(0).pixel, (float) target, material);
            return;
        }
        if (uniform) {
            // 以整段色阶为参照，避免小片区域的轻微差异被放大
            mean = toneSum / spots.size();
            // 取上下边界允许的最小缩放幅度
            scale = Math.min((target - Const.MIN_MANUAL_DEPTH) / mean, (ceiling - target) / (1.0 - mean));
        } else {
            // 比较新旧均值两侧允许的最大缩放倍数，受最浅或最深的一端限制
            scale = Math.min((target - Const.MIN_MANUAL_DEPTH) / (mean - min), (1.0 - target) / (max - mean))
                / Math.min((mean - Const.MIN_MANUAL_DEPTH) / (mean - min), (1.0 - mean) / (max - mean));
        }
        for (Landing spot : spots) {
            source = uniform ? spot.tone() : layer.depth[spot.pixel];
            // 围绕均值缩放，既不改变深浅次序，也不会让浅污渍跌出可见范围
            layer.setPixelDepth(spot.pixel, (float) (target + (source - mean) * scale), material);
        }
    }

    // 对所有参与模拟的图层执行一次跳跃抖落浮尘
    public void shake(double multiplier) {
        // 将抖落倍率换算为不超过剩余浮尘总量的比例
        float fraction = Math.min(1.0f, (float) (SoilLayer.Const.SHAKE_DECAY * multiplier));

        if (!Double.isFinite(multiplier) || !(fraction > 0.0f)) return;
        if (armorCheck && boots != null) boots.shake(fraction);
        if (armorCheck && leggings != null) leggings.shake(fraction);
        outer.shake(fraction);
        inner.shake(fraction);
    }

    // 单次清洗介质接触会话，累计入水基准污渍量并按移动步长分批淡化
    public static final class WashSession {
        private double base;
        private double budget;
        private double travel;
        private boolean armorCheck;
        private boolean leftOuter;
        private boolean rightOuter;
        private final Map<SoilLayer, boolean[]> seen = new IdentityHashMap<>();
        private final int[] candidates = new int[LegPixel.Const.COUNT];
        private final SplittableRandom random;
        private List<SoilLayer> active = List.of();

        // 使用指定种子初始化清洗会话
        public WashSession(long seed) {
            this.random = new SplittableRandom(seed);
        }

        // 记录新接触到清洗介质的脏污像素并将其浓度纳入本次清洗基准总量
        public void observe(List<SoilLayer> layers, boolean[] mask) {
            boolean changed = active != layers && !active.equals(layers);
            boolean[] marked;
            SoilLayer layer;
            SoilState owner;

            for (int k = 0; k < layers.size(); k++) {
                layer = layers.get(k);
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

            for (int k = 0; k < layers.size(); k++) {
                layer = layers.get(k);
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
            int removed = 0;
            int candidateCount;
            int swapIndex;
            int pixelIndex;
            double stepDistance = Const.WASH_STEP_DISTANCE;
            double steps;
            double remainder;
            double perStep;
            double maximum;
            double before;
            boolean left = false;
            SoilLayer layer;

            if (!Double.isFinite(distance) || distance < 0.0 || !Double.isFinite(fraction) || fraction <= 0.0) return 0;
            observe(layers, mask);
            if (fraction > 1.0) {
                // 超过整层清洗量时缩短触发距离，单步只清洗一份基准量
                stepDistance = Math.max(PlayerSimulation.Const.MOVE_EPSILON, Const.WASH_STEP_DISTANCE / fraction);
                fraction = 1.0;
            }
            // 先拆出新距离的余量，避免长距离吞掉已累计的零头
            remainder = travel + distance % stepDistance;
            // 提取新旧余量合并后凑出的完整步数
            steps = Math.floor(remainder / stepDistance);
            // 保留不足整步的距离供后续清洗使用
            travel = remainder % stepDistance;
            // 仅在接近下一步时提前结算，避免容差累积
            if (stepDistance - travel <= Const.STEP_EPSILON) {
                // 补计因舍入误差未满的最后一步
                steps++;
                travel = 0.0;
            }
            // 按接触基准和单步清洗比例换算预算
            perStep = base * fraction;
            // 判断距离换算成步数是否会溢出
            if (distance >= Double.MAX_VALUE * stepDistance) {
                // 改用原始距离作为计费单位数
                steps = distance;
                // 将每步预算换算为单位距离预算
                perStep /= stepDistance;
            } else {
                // 累加本次位移中不含余量的完整清洗步数
                steps += Math.floor(distance / stepDistance);
            }
            if (steps == 0 || perStep == 0.0) return 0;
            // 以所有图层的像素总数限制清洗容量
            maximum = (double) layers.size() * LegPixel.Const.COUNT;
            // 累计清洗预算，超过剩余容量时直接封顶
            budget = perStep >= (maximum - budget) / steps ? maximum : budget + perStep * steps;
            // 每轮按需随机抽取接触区像素并限制单次访问扣减量，让污渍均匀自然淡出
            while (budget > Const.WASH_EPSILON) {
                candidateCount = 0;
                for (int i = 0; i < Math.min(mask.length, LegPixel.Const.COUNT); i++) {
                    if (mask[i] && outermostDirty(layers, i) != null) {
                        // 收集可清洗像素并累计候选数量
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
                    // 仅累计已完全洗净的落点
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
                // 保留当前图层对应的标记数组，仅清零像素记录避免清水行走稳态反复分配
                seen.forEach((ignored, marked) -> Arrays.fill(marked, false));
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
