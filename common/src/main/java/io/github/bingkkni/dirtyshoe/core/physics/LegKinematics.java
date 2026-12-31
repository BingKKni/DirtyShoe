package io.github.bingkkni.dirtyshoe.core.physics;

// 纯数学人形双腿骨骼变换与介质接触采样器，供服务端与客户端共用
public final class LegKinematics {
    // 原版人形双腿骨骼尺寸、旋转偏移与采样容差常量
    public static final class Const {
        public static final int CACHE_CAPACITY = 16; // 单次采样循环复用的方块槽位数
        public static final double PLAYER_RENDER_SCALE = 0.9375; // 原版玩家模型基础缩放比例
        public static final double MODEL_ORIGIN_Y = 1.501; // 原版模型原点相对脚底的纵向偏移
        public static final double LEG_PIVOT_X = 1.9 / 16.0; // 左右腿枢轴相对中线的横向偏移
        public static final double LEG_PIVOT_Y = 12.0 / 16.0; // 站立状态腿部枢轴纵向偏移
        public static final double CROUCH_PIVOT_Y = 12.2 / 16.0; // 1.20.1 与 1.21.1 潜行时的腿部枢轴高度
        public static final double CROUCH_PIVOT_Z = 4.0 / 16.0; // 潜行状态腿部枢轴前后偏移
        public static final double CROUCH_RENDER_Y = -2.0 / 16.0; // 潜行时整个实体相对脚底的渲染偏移
        private static final double LEG_TILT = 0.005; // 原版双腿绕纵轴和前后轴的对称微倾角
        private static final double COS_TILT = Math.cos(LEG_TILT); // 腿部微倾角余弦
        private static final double SIN_TILT = Math.sin(LEG_TILT); // 右腿微倾角正弦
        public static final double LEG_LENGTH = 12.0 / 16.0; // 腿部逻辑长度（方块单位）
        public static final double PIXEL_UNIT = 1.0 / 16.0; // 逻辑像素换算为方块单位的系数
        public static final double SWIM_OFFSET_Y = -1.0; // 俯卧姿态相对旋转轴的纵向修正
        public static final double SWIM_OFFSET_Z = 0.3; // 俯卧姿态相对旋转轴的前后修正
        public static final double SWIM_PITCH_DEGREES = -90.0; // 俯卧基础倾角（度）
        public static final double WALK_FREQUENCY = 0.6662; // 原版步行摆腿角频率
        public static final double WALK_AMPLITUDE = 1.4; // 原版步行摆腿最大弧度幅度
        public static final double SWIM_KICK_FREQUENCY = 1.0 / 3.0; // 游泳腿部踢水角频率
        public static final double SWIM_KICK_AMPLITUDE = 0.3; // 游泳腿部踢水最大弧度幅度
        public static final double SPLASH_IDLE_PIXELS = 1.0; // 静止时的水花飞溅带像素高度
        public static final double SPLASH_MOVING_PIXELS = 2.0; // 移动时的水花飞溅带像素高度
        public static final double SNOW_FLOOR_EPSILON = 1e-4; // 雪层采样相对脚底的微幅抬高容差
        public static final double CAULDRON_BOTTOM = 4.0 / 16.0; // 炼药锅内腔底部相对格底高度
        public static final double CAULDRON_INSET = 2.0 / 16.0; // 炼药锅内腔相对外框的水平内缩
        public static final double CAULDRON_BASE_HEIGHT = 6.0 / 16.0; // 炼药锅空底到液面基准高度
        public static final double CAULDRON_LEVEL_STEP = 3.0 / 16.0; // 炼药锅每档水位增量高度
        public static final double DEGREE_TO_RAD = Math.PI / 180.0; // 角度转弧度系数

        private Const() {}
    }

    // 方块流体介质编码常量
    public static final class Medium {
        public static final int NONE = 0; // 无流体介质
        public static final int WATER = 1; // 清水或装水炼药锅
        public static final int LAVA = 2; // 岩浆
        public static final int DIRTY_WATER = 4; // 浑水（沼泽或自定义群系）

        private Medium() {}
    }

    // 单个玩家用于双腿运动学投影的姿态输入快照
    public record Pose(
        double x,
        double y,
        double z,
        float bodyRot,
        float xRot,
        float walkPos,
        float walkSpeed,
        boolean crouching,
        boolean swimming,
        boolean inWater,
        float swimAmount,
        float scale,
        boolean visuallySwimming
    ) {
        // 构造普通站立、行走或潜行姿态快照
        public Pose(
            double x,
            double y,
            double z,
            float bodyRot,
            float walkPos,
            float walkSpeed,
            boolean crouching,
            boolean swimming,
            float scale
        ) {
            this(x, y, z, bodyRot, 0.0f, walkPos, walkSpeed, crouching, swimming, swimming, swimming ? 1.0f : 0.0f, scale, swimming);
        }
    }

    // 单个方块格子的介质查询结果槽位
    public static final class Cell {
        public int fluid;
        public int waterColor = MediumContact.Const.DEFAULT_WATER_COLOR;
        long key;
        public double fluidBottom;
        public double fluidTop;
        public double fluidInset;
        public double snowTop;
        public double fireTop;
        public boolean fire;
        public boolean snow;
        public boolean powderSnow;

        // 火焰与点燃的营火均按整格火焰高度判定
        public void setFire(int by) {
            fire = true;
            // 将火格顶面换算为世界高度
            fireTop = by + 1.0;
        }

        // 重置槽位为空气无接触状态
        public void reset() {
            fluid = Medium.NONE;
            fluidBottom = 0.0;
            fluidTop = 0.0;
            fluidInset = 0.0;
            waterColor = MediumContact.Const.DEFAULT_WATER_COLOR;
            fire = false;
            fireTop = 0.0;
            snow = false;
            powderSnow = false;
            snowTop = 0.0;
        }
    }

    // 按整数方块坐标查询介质信息的可回调接口
    @FunctionalInterface
    public interface BlockLookup {
        // 读取目标方块格子的流体与积雪信息并写入结果槽位
        void lookup(int bx, int by, int bz, Cell out);
    }

    // 在同一线程顺序复用投影缓冲和方块槽位，每次返回独立的非空接触结果
    public static final class Sampler {
        private int size;
        private int cursor;
        private final boolean legacyCrouchPivot;
        private final Cell[] cache = new Cell[Const.CACHE_CAPACITY];
        private double[] coords;

        // 默认使用 1.21.11 与 26.x 的潜行枢轴
        public Sampler() {
            this(false);
        }

        // 仅 1.20.1 与 1.21.1 的潜行动画会额外下移腿部枢轴
        public Sampler(boolean legacyCrouchPivot) {
            this.legacyCrouchPivot = legacyCrouchPivot;
        }

        // 按当前姿态投影双腿并采样周围介质
        public MediumContact sample(Pose pose, boolean moving, boolean checkSnow, boolean checkFluid, BlockLookup lookup) {
            if ((!checkSnow && !checkFluid) || lookup == null) return MediumContact.Const.EMPTY;
            if (coords == null) coords = new double[LegPixel.Const.COUNT * 3];
            project(pose, coords, legacyCrouchPivot);
            return sampleProjected(pose.y(), coords, splashHeight(moving, pose.scale()), checkSnow, checkFluid, lookup);
        }

        // 逐像素判定介质接触，只有命中时才分配结果掩码
        private MediumContact sampleProjected(
            double playerY,
            double[] worldCoords,
            double splash,
            boolean checkSnow,
            boolean checkFluid,
            BlockLookup lookup
        ) {
            int colors = 0;
            int base;
            int bx;
            int by;
            int bz;
            int probeY;
            long red = 0L;
            long green = 0L;
            long blue = 0L;
            double x;
            double y;
            double z;
            double sy;
            double edge;
            MediumContact result = null;
            Cell cell;
            Cell fireCell;

            // 槽位对象可以复用，世界和方块状态只能在本次采样中命中
            size = cursor = 0;
            for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                // 取像素世界坐标，雪层采样点不低于脚底以免摆腿穿入地面
                base = i * 3;
                x = worldCoords[base];
                y = worldCoords[base + 1];
                z = worldCoords[base + 2];
                sy = checkSnow ? Math.max(y, playerY + Const.SNOW_FLOOR_EPSILON) : y;
                bx = floor(x);
                by = floor(sy);
                bz = floor(z);
                cell = lookupCell(bx, by, bz, lookup);
                if (checkSnow && (cell.powderSnow || (cell.snow && sy <= cell.snowTop))) {
                    if (result == null) result = new MediumContact();
                    if (cell.powderSnow) {
                        result.powderSnow[i] = true;
                        result.hasPowderSnow = true;
                    } else {
                        result.snow[i] = true;
                        result.hasSnow = true;
                    }
                }
                if (!checkFluid) continue;
                // 液体按真实像素高度判定，只有跨格时才需要另查方块
                probeY = floor(y);
                if (probeY != by) cell = lookupCell(bx, probeY, bz, lookup);
                // 火焰复用流体采样开关，但不参与飞溅扩展
                // 整格边界上的像素也可能恰好落在下方火焰顶面
                fireCell = !cell.fire && y == probeY ? lookupCell(bx, probeY - 1, bz, lookup) : cell;
                if (fireCell.fire && y <= fireCell.fireTop) {
                    if (result == null) result = new MediumContact();
                    result.fire[i] = true;
                    result.hasFire = true;
                }
                if (!insideFluid(cell, x, y, z, bx, bz, cell.fluidTop)) {
                    // 向下探测飞溅带所在方块
                    by = floor(y - splash);
                    if (by != probeY) cell = lookupCell(bx, by, bz, lookup);
                    // 按像素编号生成稳定的高度扰动，让飞溅带边缘自然起伏
                    edge = splash * (0.6 + 0.4 * ((i * 37 % 101) / 100.0));
                    if (y < by || !insideFluid(cell, x, y, z, bx, bz, cell.fluidTop + edge)) continue;
                }
                if ((cell.fluid & Medium.LAVA) != 0) {
                    if (result == null) result = new MediumContact();
                    result.lava[i] = true;
                    result.hasLava = true;
                } else if ((cell.fluid & Medium.WATER) != 0) {
                    if (result == null) result = new MediumContact();
                    result.water[i] = true;
                    result.hasWater = true;
                    if ((cell.fluid & Medium.DIRTY_WATER) != 0) {
                        result.dirty[i] = true;
                        result.hasDirty = true;
                        // 按浸入浑水的像素累加平均群系水色
                        red += (cell.waterColor >> 16) & 255;
                        green += (cell.waterColor >> 8) & 255;
                        blue += cell.waterColor & 255;
                        colors++;
                    } else if (cell.fluidInset > 0.0) {
                        result.cauldron[i] = true;
                    }
                }
            }
            if (result == null) return MediumContact.Const.EMPTY;
            if (colors > 0) {
                // 合成接触区域的平均浑水色调
                result.waterColor = ((int) (red / colors) << 16) | ((int) (green / colors) << 8) | (int) (blue / colors);
            }
            return result;
        }

        // 只检索本次采样已填充的槽位，满容量后循环替换最早查询的方块
        private Cell lookupCell(int bx, int by, int bz, BlockLookup lookup) {
            long key = packKey(bx, by, bz);
            Cell cell;

            for (int i = 0; i < size; i++) {
                if (cache[i].key == key) return cache[i];
            }
            cell = cache[cursor];
            if (cell == null) {
                cell = new Cell();
                cache[cursor] = cell;
            }
            cell.reset();
            cell.key = key;
            lookup.lookup(bx, by, bz, cell);
            // 更新循环写入位置和有效槽位数量
            cursor = (cursor + 1) % cache.length;
            if (size < cache.length) size++;
            return cell;
        }
    }

    private LegKinematics() {}

    // 根据炼药锅整数水位计算世界坐标下的液面顶部高度
    public static double cauldronTop(int blockY, int level) {
        // 炼药锅液面按基准高度与档位步进叠加
        return blockY + Const.CAULDRON_BASE_HEIGHT + level * Const.CAULDRON_LEVEL_STEP;
    }

    // 根据运动状态与体型缩放计算水花飞溅判定带高度
    public static double splashHeight(boolean moving, float scale) {
        double safeScale = Double.isFinite(scale) && scale > 0.0 ? scale : 1.0;

        // 将像素级飞溅带换算为方块单位并随体型缩放
        return (moving ? Const.SPLASH_MOVING_PIXELS : Const.SPLASH_IDLE_PIXELS)
            * Const.PIXEL_UNIT * Const.PLAYER_RENDER_SCALE * safeScale;
    }

    // 将双腿全部逻辑像素按原版人形骨骼姿态投影到世界坐标数组
    public static void project(Pose pose, double[] outCoords) {
        project(pose, outCoords, false);
    }

    // 按版本选择潜行腿轴，并将每条腿共用的骨骼变换移到像素循环外
    private static void project(Pose pose, double[] outCoords, boolean legacyCrouchPivot) {
        int base;
        int start;
        double safeScale;
        double totalScale;
        double renderY;
        double bodyRad;
        double cosBody;
        double sinBody;
        double swimWeight;
        double swimY;
        double swimZ;
        double targetPitch;
        double pitchRad;
        double cosPitch;
        double sinPitch;
        double pivotX;
        double pivotY;
        double pivotZ;
        double speed;
        double legRot;
        double cosLeg;
        double sinLeg;
        double sinTilt;
        double lx;
        double ly;
        double lz;
        double rx;
        double ry;
        double rz;
        double mx;
        double my;
        double mz;
        double sx;
        double sy;
        double sz;
        double pz;
        boolean prone;
        boolean right;
        LegPixel pixel;

        safeScale = Double.isFinite(pose.scale()) && pose.scale() > 0.0 ? pose.scale() : 1.0;
        // 潜行整体下移只受实体缩放影响，不跟随模型缩放或俯仰旋转
        renderY = pose.y() + (pose.crouching() ? Const.CROUCH_RENDER_Y * safeScale : 0.0);
        totalScale = safeScale * Const.PLAYER_RENDER_SCALE;
        // 原版身体水平朝向先按偏航补角绕纵轴旋转
        bodyRad = (180.0 - pose.bodyRot()) * Const.DEGREE_TO_RAD;
        cosBody = Math.cos(bodyRad);
        sinBody = Math.sin(bodyRad);
        // 游泳和爬行共用姿态插值，只有真正入水才跟随视角俯仰
        swimWeight = Float.isFinite(pose.swimAmount()) ? Math.max(0.0, Math.min(1.0, pose.swimAmount())) : 0.0;
        targetPitch = pose.inWater() && Float.isFinite(pose.xRot()) ? Const.SWIM_PITCH_DEGREES - pose.xRot() : Const.SWIM_PITCH_DEGREES;
        // 按游泳权重插值俯仰角并转为弧度
        pitchRad = targetPitch * swimWeight * Const.DEGREE_TO_RAD;
        cosPitch = Math.cos(pitchRad);
        sinPitch = Math.sin(pitchRad);
        // 原版只在俯卧渲染时施加完整平移，退出时仍可有旋转插值
        prone = swimWeight > 0.0 && pose.visuallySwimming();
        swimY = prone ? Const.SWIM_OFFSET_Y * safeScale : 0.0;
        swimZ = prone ? Const.SWIM_OFFSET_Z * safeScale : 0.0;
        pivotY = pose.crouching() && legacyCrouchPivot ? Const.CROUCH_PIVOT_Y : Const.LEG_PIVOT_Y;
        pivotZ = pose.crouching() ? Const.CROUCH_PIVOT_Z : 0.0;
        speed = Float.isFinite(pose.walkSpeed()) ? Math.max(0.0, Math.min(1.0, pose.walkSpeed())) : 0.0;
        // 左右腿摆动相位相反，插值到踢水角后可共用余弦和相反的正弦
        legRot = Math.cos(pose.walkPos() * Const.WALK_FREQUENCY) * Const.WALK_AMPLITUDE * speed;
        if (swimWeight > 0.0) {
            // 用游泳权重将行走摆角平滑过渡到踢水摆角
            legRot += (Math.cos(pose.walkPos() * Const.SWIM_KICK_FREQUENCY) * Const.SWIM_KICK_AMPLITUDE - legRot) * swimWeight;
        }
        cosLeg = Math.cos(legRot);
        for (int leg = LegPixel.Const.LEG_RIGHT; leg <= LegPixel.Const.LEG_LEFT; leg++) {
            right = leg == LegPixel.Const.LEG_RIGHT;
            pivotX = right ? -Const.LEG_PIVOT_X : Const.LEG_PIVOT_X;
            sinLeg = Math.sin(right ? legRot : -legRot);
            sinTilt = right ? Const.SIN_TILT : -Const.SIN_TILT;
            // 按单腿连续布局遍历像素，避免逐点判断所属腿部
            start = leg * LegPixel.Const.PER_LEG;
            for (int i = start; i < start + LegPixel.Const.PER_LEG; i++) {
                pixel = LegPixel.ALL.get(i);
                // 将逻辑像素坐标换算到腿部枢轴局部空间
                lx = pixel.x() * Const.PIXEL_UNIT;
                ly = Const.LEG_LENGTH - pixel.height() * Const.PIXEL_UNIT;
                lz = pixel.z() * Const.PIXEL_UNIT;
                // 原版模型先绕 X 轴摆腿，再绕 Y 和 Z 轴微倾并平移至枢轴
                ry = ly * cosLeg - lz * sinLeg;
                rz = ly * sinLeg + lz * cosLeg;
                rx = lx * Const.COS_TILT + rz * sinTilt;
                mx = pivotX + rx * Const.COS_TILT - ry * sinTilt;
                my = pivotY + rx * sinTilt + ry * Const.COS_TILT;
                mz = pivotZ + rz * Const.COS_TILT - lx * sinTilt;
                // 翻转并缩放模型，在俯仰旋转前施加俯卧平移
                sx = -mx * totalScale;
                sy = (Const.MODEL_ORIGIN_Y - my) * totalScale + swimY;
                sz = mz * totalScale + swimZ;
                pz = sy * sinPitch + sz * cosPitch;
                // 按身体偏航旋转到世界坐标方向并叠加玩家渲染位置
                base = i * 3;
                outCoords[base] = pose.x() + (sx * cosBody + pz * sinBody);
                outCoords[base + 1] = renderY + (sy * cosPitch - sz * sinPitch);
                outCoords[base + 2] = pose.z() + (-sx * sinBody + pz * cosBody);
            }
        }
    }

    // 投影双腿像素并直接执行流体、炼药锅与积雪接触采样
    public static MediumContact sample(Pose pose, boolean moving, boolean checkSnow, boolean checkFluid, BlockLookup lookup) {
        return new Sampler().sample(pose, moving, checkSnow, checkFluid, lookup);
    }

    // 根据已投影到世界坐标的双腿像素执行带槽位缓存的介质接触判定
    public static MediumContact sampleProjected(
        double playerY,
        double[] worldCoords,
        double splash,
        boolean checkSnow,
        boolean checkFluid,
        BlockLookup lookup
    ) {
        if ((!checkSnow && !checkFluid) || lookup == null) return MediumContact.Const.EMPTY;
        return new Sampler().sampleProjected(playerY, worldCoords, splash, checkSnow, checkFluid, lookup);
    }

    // 判断世界坐标是否落入指定方块的液体或炼药锅内腔高度范围
    private static boolean insideFluid(Cell cell, double x, double y, double z, int bx, int bz, double topLimit) {
        double fx;
        double fz;

        if (cell.fluid == Medium.NONE || y < cell.fluidBottom || y > topLimit) return false;
        if (cell.fluidInset > 0.0) {
            // 炼药锅仅在内腔范围判定浸水，站上锅沿不误触发清洗
            fx = x - bx;
            fz = z - bz;
            return fx >= cell.fluidInset && fx <= 1.0 - cell.fluidInset
                && fz >= cell.fluidInset && fz <= 1.0 - cell.fluidInset;
        }
        return true;
    }

    // 将三维整数方块坐标压缩为长整型缓存键
    private static long packKey(int x, int y, int z) {
        // 按原版坐标位宽分别编码三轴整数分量
        return ((long) (x & 0x3ffffff) << 38) | ((long) (z & 0x3ffffff) << 12) | (long) (y & 0xfff);
    }

    // 执行与原版一致的向下取整
    private static int floor(double value) {
        int i = (int) value;

        return value < i ? i - 1 : i;
    }
}
