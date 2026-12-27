package io.github.bingkkni.dirtyshoe.core.physics;

// 纯数学人形双腿骨骼变换与介质接触采样器，供服务端与客户端共用
public final class LegKinematics {
    // 原版人形双腿骨骼尺寸、旋转偏移与采样容差常量
    public static final class Const {
        public static final double PLAYER_RENDER_SCALE = 0.9375; // 原版玩家模型基础缩放比例
        public static final double MODEL_ORIGIN_Y = 1.501; // 原版模型原点相对脚底的纵向偏移
        public static final double LEG_PIVOT_X = 1.9 / 16.0; // 左右腿枢轴相对中线的横向偏移
        public static final double LEG_PIVOT_Y = 12.0 / 16.0; // 站立状态腿部枢轴纵向偏移
        public static final double CROUCH_PIVOT_Y = 12.2 / 16.0; // 潜行状态腿部枢轴纵向偏移
        public static final double CROUCH_PIVOT_Z = 4.0 / 16.0; // 潜行状态腿部枢轴前后偏移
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
        public static final int CACHE_CAPACITY = 16; // 单次采样循环复用的方块槽位数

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
        float scale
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
            this(x, y, z, bodyRot, 0.0f, walkPos, walkSpeed, crouching, swimming, swimming, swimming ? 1.0f : 0.0f, scale);
        }
    }

    // 单个方块格子的介质查询结果槽位
    public static final class Cell {
        long key;
        public int fluid;
        public double fluidBottom;
        public double fluidTop;
        public double fluidInset;
        public int waterColor = MediumContact.Const.DEFAULT_WATER_COLOR;
        public boolean snow;
        public boolean powderSnow;
        public double snowTop;

        // 重置槽位为空气无接触状态
        public void reset() {
            fluid = Medium.NONE;
            fluidBottom = 0.0;
            fluidTop = 0.0;
            fluidInset = 0.0;
            waterColor = MediumContact.Const.DEFAULT_WATER_COLOR;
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
        int base;
        double safeScale;
        double totalScale;
        double bodyRad;
        double cosBody;
        double sinBody;
        double swimWeight;
        double targetPitch;
        double pitchRad;
        double cosPitch;
        double sinPitch;
        double pivotY;
        double pivotZ;
        double speed;
        double rightRot;
        double leftRot;
        double legRot;
        double cosLeg;
        double sinLeg;
        double pivotX;
        double lx;
        double ly;
        double lz;
        double mx;
        double my;
        double mz;
        double sx;
        double sy;
        double sz;
        double px;
        double py;
        double pz;
        double wx;
        double wy;
        double wz;
        LegPixel pixel;

        safeScale = Double.isFinite(pose.scale()) && pose.scale() > 0.0 ? pose.scale() : 1.0;
        // 合并实体缩放与原版玩家模型基础缩放系数
        totalScale = safeScale * Const.PLAYER_RENDER_SCALE;
        // 原版身体水平朝向先按偏航补角绕纵轴旋转
        bodyRad = (180.0 - pose.bodyRot()) * Const.DEGREE_TO_RAD;
        cosBody = Math.cos(bodyRad);
        sinBody = Math.sin(bodyRad);
        swimWeight = pose.swimming()
            ? 1.0
            : Math.max(0.0, Math.min(1.0, Double.isFinite(pose.swimAmount()) ? pose.swimAmount() : 0.0));
        // 游泳或爬行时插值俯卧旋转倾角
        targetPitch = pose.inWater() ? Const.SWIM_PITCH_DEGREES - pose.xRot() : Const.SWIM_PITCH_DEGREES;
        pitchRad = targetPitch * swimWeight * Const.DEGREE_TO_RAD;
        cosPitch = Math.cos(pitchRad);
        sinPitch = Math.sin(pitchRad);
        pivotY = pose.crouching() ? Const.CROUCH_PIVOT_Y : Const.LEG_PIVOT_Y;
        pivotZ = pose.crouching() ? Const.CROUCH_PIVOT_Z : 0.0;
        speed = Double.isFinite(pose.walkSpeed()) ? Math.max(0.0, Math.min(1.0, pose.walkSpeed())) : 0.0;
        // 计算左右腿步行摆动角并在俯卧状态下平滑过渡至踢水角
        rightRot = Math.cos(pose.walkPos() * Const.WALK_FREQUENCY) * Const.WALK_AMPLITUDE * speed;
        leftRot = Math.cos(pose.walkPos() * Const.WALK_FREQUENCY + Math.PI) * Const.WALK_AMPLITUDE * speed;
        if (swimWeight > 0.0) {
            rightRot += (Math.cos(pose.walkPos() * Const.SWIM_KICK_FREQUENCY) * Const.SWIM_KICK_AMPLITUDE - rightRot) * swimWeight;
            leftRot += (Math.cos(pose.walkPos() * Const.SWIM_KICK_FREQUENCY + Math.PI) * Const.SWIM_KICK_AMPLITUDE - leftRot) * swimWeight;
        }
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            pixel = LegPixel.ALL.get(i);
            pivotX = pixel.leg() == LegPixel.Const.LEG_RIGHT ? -Const.LEG_PIVOT_X : Const.LEG_PIVOT_X;
            legRot = pixel.leg() == LegPixel.Const.LEG_RIGHT ? rightRot : leftRot;
            cosLeg = Math.cos(legRot);
            sinLeg = Math.sin(legRot);
            // 将逻辑像素坐标换算到腿部枢轴局部空间（方块单位）
            lx = pixel.x() * Const.PIXEL_UNIT;
            ly = (12.0 - pixel.height()) * Const.PIXEL_UNIT;
            lz = pixel.z() * Const.PIXEL_UNIT;
            // 绕腿部枢轴 X 轴执行前后摆动旋转并平移回模型空间
            mx = pivotX + lx;
            my = pivotY + ly * cosLeg - lz * sinLeg;
            mz = pivotZ + ly * sinLeg + lz * cosLeg;
            // 复现原版模型原点偏移、俯仰翻转与体型缩放
            sx = -mx * totalScale;
            sy = -(my - Const.MODEL_ORIGIN_Y) * totalScale;
            sz = mz * totalScale;
            // 俯卧状态下施加模型平移与绕横轴旋转
            if (swimWeight > 0.0) {
                sy += Const.SWIM_OFFSET_Y * swimWeight * safeScale;
                sz += Const.SWIM_OFFSET_Z * swimWeight * safeScale;
                py = sy * cosPitch - sz * sinPitch;
                pz = sy * sinPitch + sz * cosPitch;
                px = sx;
            } else {
                px = sx;
                py = sy;
                pz = sz;
            }
            // 按身体偏航角绕纵轴旋转到世界坐标方向并叠加玩家位置
            wx = px * cosBody + pz * sinBody;
            wy = py;
            wz = -px * sinBody + pz * cosBody;
            base = i * 3;
            outCoords[base] = pose.x() + wx;
            outCoords[base + 1] = pose.y() + wy;
            outCoords[base + 2] = pose.z() + wz;
        }
    }

    // 投影双腿像素并直接执行流体、炼药锅与积雪接触采样
    public static MediumContact sample(Pose pose, boolean moving, boolean checkSnow, boolean checkFluid, BlockLookup lookup) {
        double[] coords;

        if ((!checkSnow && !checkFluid) || lookup == null) return MediumContact.Const.EMPTY;
        coords = new double[LegPixel.Const.COUNT * 3];
        project(pose, coords);
        return sampleProjected(pose.y(), coords, splashHeight(moving, pose.scale()), checkSnow, checkFluid, lookup);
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
        int size = 0;
        int cursor = 0;
        int colors = 0;
        int base;
        int bx;
        int by;
        int bz;
        long red = 0L;
        long green = 0L;
        long blue = 0L;
        double x;
        double y;
        double z;
        double sy;
        double edge;
        boolean hit;
        MediumContact result;
        Cell[] cache;
        Cell cell;

        if ((!checkSnow && !checkFluid) || lookup == null) return MediumContact.Const.EMPTY;
        result = new MediumContact();
        cache = new Cell[Const.CACHE_CAPACITY];
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            base = i * 3;
            x = worldCoords[base];
            y = worldCoords[base + 1];
            z = worldCoords[base + 2];
            bx = floor(x);
            bz = floor(z);
            if (checkSnow) {
                // 雪层采样点不低于脚底，避免摆腿穿入地面
                sy = Math.max(y, playerY + Const.SNOW_FLOOR_EPSILON);
                by = floor(sy);
                cell = lookupDirect(cache, bx, by, bz);
                if (cell == null) {
                    cell = putCache(cache, cursor, bx, by, bz, lookup);
                    cursor = (cursor + 1) % Const.CACHE_CAPACITY;
                    size = Math.min(size + 1, Const.CACHE_CAPACITY);
                }
                if (cell.powderSnow) {
                    result.powderSnow[i] = true;
                    result.hasPowderSnow = true;
                } else if (cell.snow && sy <= cell.snowTop) {
                    result.snow[i] = true;
                    result.hasSnow = true;
                }
            }
            if (!checkFluid) continue;
            by = floor(y);
            cell = lookupDirect(cache, bx, by, bz);
            if (cell == null) {
                cell = putCache(cache, cursor, bx, by, bz, lookup);
                cursor = (cursor + 1) % Const.CACHE_CAPACITY;
                size = Math.min(size + 1, Const.CACHE_CAPACITY);
            }
            hit = insideFluid(cell, x, y, z, bx, bz, cell.fluidTop);
            if (!hit) {
                // 向下探测飞溅带，按像素编号扰动水线以形成自然过渡
                by = floor(y - splash);
                cell = lookupDirect(cache, bx, by, bz);
                if (cell == null) {
                    cell = putCache(cache, cursor, bx, by, bz, lookup);
                    cursor = (cursor + 1) % Const.CACHE_CAPACITY;
                    size = Math.min(size + 1, Const.CACHE_CAPACITY);
                }
                edge = splash * (0.6 + 0.4 * ((i * 37 % 101) / 100.0));
                hit = insideFluid(cell, x, y, z, bx, bz, cell.fluidTop + edge) && y >= by;
            }
            if (!hit) continue;
            if ((cell.fluid & Medium.LAVA) != 0) {
                result.lava[i] = true;
                result.hasLava = true;
            } else if ((cell.fluid & Medium.WATER) != 0) {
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
                }
            }
        }
        if (colors > 0) {
            // 合成接触区域的平均浑水色调
            result.waterColor = ((int) (red / colors) << 16) | ((int) (green / colors) << 8) | (int) (blue / colors);
        }
        return result.isEmpty() ? MediumContact.Const.EMPTY : result;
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

    // 在固定容量循环缓存中查找指定坐标槽位
    private static Cell lookupDirect(Cell[] cache, int bx, int by, int bz) {
        long key = packKey(bx, by, bz);

        for (Cell cell : cache) {
            if (cell != null && cell.key == key) return cell;
        }
        return null;
    }

    // 将新查询结果写入循环缓存槽位并记录打包坐标键
    private static Cell putCache(Cell[] cache, int cursor, int bx, int by, int bz, BlockLookup lookup) {
        Cell cell = cache[cursor];

        if (cell == null) {
            cell = new Cell();
            cache[cursor] = cell;
        }
        cell.reset();
        cell.key = packKey(bx, by, bz);
        lookup.lookup(bx, by, bz, cell);
        return cell;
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
