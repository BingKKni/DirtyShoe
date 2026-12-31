package io.github.bingkkni.dirtyshoe.client.compat.extragore;

import io.github.bingkkni.dirtyshoe.client.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.MissingTextureAtlasSprite;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.fml.ModList;

// Extra Gore 5.4 纯客户端只读反射桥：一次性绑定句柄、每 tick 复用空间桶并执行三级脚底命中采样
public final class ExtraGoreBridge {
    // 兼容常量、几何种类编码、图集采样与空间桶保护上限
    public static final class Const {
        public static final int DEFAULT_BLOOD_RGB = 0x720000; // 缺省校准后深血红色
        public static final int MIN_SPRITE_ALPHA = 26; // 判定贴图像素不透明的最小 Alpha 阈值
        public static final int DEFAULT_VARIANTS = 4; // 默认血渍变体贴图数量
        public static final int KIND_TOP = 0; // 方块顶面平面补丁类型
        public static final int KIND_MODEL_TRI_UP = 11; // 模型朝上三角形补丁类型
        public static final int INITIAL_BUCKETS = 4096; // 空间哈希桶初始容量（需为二的幂）
        public static final int INITIAL_NODES = 16384; // 桶链表节点初始容量
        public static final int MAX_NODES = 131072; // 桶链表节点上限以防异常内存膨胀
        public static final int INITIAL_QUERY_STAMPS = 1024; // 查询去重时间戳数组初始容量
        public static final float MIN_EFFECTIVE_ALPHA = 0.05f; // 忽略过淡血渍的最小有效透明度
        public static final float MIN_HALF_SIZE = 1e-4f; // 忽略过小血渍的最小半径
        public static final float NORMAL_TINT_FACTOR = 0.9025f; // 普通血渍双层着色有效系数
        public static final float VISCOUS_TINT_FACTOR = 0.9696f; // 黏性或凝固血渍双层着色有效系数
        public static final float FALLBACK_NORMAL_SCALE = 0.449f; // 图集未就绪时普通血渍亮度系数
        public static final float FALLBACK_VISCOUS_SCALE = 0.482f; // 图集未就绪时黏性血渍亮度系数
        public static final float DEFAULT_AVG_BRIGHTNESS = 0.4973f; // 默认四张血渍贴图平均灰度比例
        public static final double SQRT2 = 1.4142135623730951; // 旋转方形外接半径系数
        public static final double COARSE_FACTOR = 1.42; // 粗筛包围盒外扩系数
        public static final double MAX_BUCKET_RADIUS = 8.0; // 单粒子写入空间桶的最大半径上限
        public static final double Y_TOLERANCE = 0.12; // 脚底与血面高度匹配的垂直容差
        public static final double FALLBACK_UV_MIN = 0.25; // 默认贴图中心不透明区最小 UV
        public static final double FALLBACK_UV_MAX = 0.75; // 默认贴图中心不透明区最大 UV
        public static final double BARY_EPSILON = -1e-4; // 三角形重心坐标边界容差
        public static final double TRI_DET_EPSILON = 1e-10; // 退化三角形行列式阈值
        public static final String MOD_ID = "extragore"; // 目标兼容模组标识
        public static final String SPRITE_PREFIX = "blood_runtime/"; // 运行时血渍精灵前缀
        public static final String HANDLER_CLASS = "com.eruannie_9.extragore.particle.BloodParticleHandler"; // 粒子处理器类名
        public static final String PARTICLE_CLASS = "com.eruannie_9.extragore.particle.ParticleBlood"; // 粒子模拟类名
        public static final String GEOMETRY_CLASS = "com.eruannie_9.extragore.particle.geometry.BloodGeometry"; // 表面几何类名
        public static final String TEXTURES_CLASS = "com.eruannie_9.extragore.particle.render.texture.BloodTextures"; // 图集管理器类名
        public static final String SNAPSHOT_CLASS = "com.eruannie_9.extragore.particle.render.texture.BloodTextures$Snapshot"; // 图集快照类名
        public static final String CONFIG_CLASS = "com.eruannie_9.extragore.json.BloodEntityConfig"; // 血色配置类名
        public static final String CONFIG_VALUES_CLASS = "com.eruannie_9.extragore.json.BloodEntityConfig$Values"; // 血色配置记录类名
        public static final String STYLE_CLASS = "com.eruannie_9.extragore.json.BloodStyle"; // 血渍风格枚举类名
        public static final ResourceLocation BLOOD_ATLAS = new ResourceLocation(MOD_ID, "textures/atlas/blood.png"); // 运行时血渍图集路径

        private Const() {}
    }

    // 脚底地面血渍采样结果复用载体，避免每步采样分配对象
    public static final class SampleResult {
        public int rgb;
        public float strength;
        public boolean hit;

        // 重置为未命中状态
        public void clear() {
            hit = false;
            rgb = 0;
            strength = 0.0f;
        }
    }

    // 脱离 NativeImage 的轻量纯 Java 精灵像素快照
    private static final class SpritePixels {
        static final SpritePixels MISSING = new SpritePixels(0, 0, null); // 读取失败哨兵避免反复查图

        final int width;
        final int height;
        final int[] abgr;

        // 绑定精灵尺寸与一次性拷贝的 ABGR 像素数组
        SpritePixels(int width, int height, int[] abgr) {
            this.width = width;
            this.height = height;
            this.abgr = abgr;
        }
    }

    private static int gridStamp = 1;
    private static int queryStamp = 1;
    private static int bucketMask = Const.INITIAL_BUCKETS - 1;
    private static int usedBuckets;
    private static int nodeCount;
    private static long cachedResetGen = Long.MIN_VALUE;
    private static long cachedTickIndex = Long.MIN_VALUE;
    private static long cachedAtlasGen = Long.MIN_VALUE;
    private static boolean available;
    private static boolean initialized;
    private static boolean runtimeWarned;
    private static boolean cachedPopulated;
    private static boolean atlasSupported;
    private static Object cachedSim;
    private static Object cachedGeo;
    private static Object cachedSnapshot;
    private static long[] bucketKeys = new long[Const.INITIAL_BUCKETS];
    private static int[] bucketStamps = new int[Const.INITIAL_BUCKETS];
    private static int[] bucketHeads = new int[Const.INITIAL_BUCKETS];
    private static int[] nodeParticle = new int[Const.INITIAL_NODES];
    private static int[] nodeNext = new int[Const.INITIAL_NODES];
    private static int[] queryStamps = new int[Const.INITIAL_QUERY_STAMPS];
    private static final Map<Integer, SpritePixels> SPRITE_CACHE = new HashMap<>(); // 按图集索引缓存精灵像素数组

    private static MethodHandle mhSimulation;
    private static MethodHandle mhSize;
    private static MethodHandle mhTickIndex;
    private static MethodHandle mhResetGeneration;
    private static MethodHandle mhSettled;
    private static MethodHandle mhWall;
    private static MethodHandle mhCeiling;
    private static MethodHandle mhFluid;
    private static MethodHandle mhFluidSurface;
    private static MethodHandle mhHeavy;
    private static MethodHandle mhMagic;
    private static MethodHandle mhMagicOrigin;
    private static MethodHandle mhBoiling;
    private static MethodHandle mhHotGround;
    private static MethodHandle mhBlockUpdateFading;
    private static MethodHandle mhBlockUpdateDropping;
    private static MethodHandle mhRetiring;
    private static MethodHandle mhAmalgamConsuming;
    private static MethodHandle mhSlimy;
    private static MethodHandle mhClotted;
    private static MethodHandle mhX;
    private static MethodHandle mhSurfaceOffset;
    private static MethodHandle mhZ;
    private static MethodHandle mhHalfSize;
    private static MethodHandle mhSurfaceRotation;
    private static MethodHandle mhDisplayColor;
    private static MethodHandle mhAge;
    private static MethodHandle mhLifeAlpha;
    private static MethodHandle mhOpacityMultiplier;
    private static MethodHandle mhLimitAlpha;
    private static MethodHandle mhSprite;
    private static MethodHandle mhAmalgamationGroup;
    private static MethodHandle mhSurfaceGeometry;
    private static MethodHandle mhGeoCount;
    private static MethodHandle mhGeoKind;
    private static MethodHandle mhGeoPlane;
    private static MethodHandle mhGeoMinT;
    private static MethodHandle mhGeoMaxT;
    private static MethodHandle mhGeoMinS;
    private static MethodHandle mhGeoMaxS;
    private static MethodHandle mhGeoTriCoord;
    private static MethodHandle mhGeoSpriteOffset;
    private static MethodHandle mhGeoMapped;
    private static MethodHandle mhTexSnapshot;
    private static MethodHandle mhSnapGeneration;
    private static MethodHandle mhSnapResolve;
    private static MethodHandle mhDefaultValues;
    private static MethodHandle mhValuesRgb;
    private static MethodHandle mhValuesStyle;
    private static MethodHandle mhStyleIsSlimy;

    private ExtraGoreBridge() {}

    // 探测 Extra Gore 5.4 并一次性将全部公共方法解析为可精确调用的 MethodHandle
    public static void init() {
        ClassLoader loader;
        MethodHandles.Lookup lookup;
        Class<?> handlerClass;
        Class<?> particleClass;
        Class<?> geoClass;
        Class<?> texClass;
        Class<?> snapClass;
        Class<?> cfgClass;
        Class<?> valuesClass;
        Class<?> styleClass;

        if (initialized) return;
        initialized = true;
        try {
            if (!ModList.get().isLoaded(Const.MOD_ID)) return;
            loader = ExtraGoreBridge.class.getClassLoader();
            lookup = MethodHandles.publicLookup();
            // 延后类初始化以避免并行构造阶段提前触发 Extra Gore 静态初始化
            handlerClass = Class.forName(Const.HANDLER_CLASS, false, loader);
            particleClass = Class.forName(Const.PARTICLE_CLASS, false, loader);
            geoClass = Class.forName(Const.GEOMETRY_CLASS, false, loader);
            texClass = Class.forName(Const.TEXTURES_CLASS, false, loader);
            snapClass = Class.forName(Const.SNAPSHOT_CLASS, false, loader);

            mhSimulation = lookup.findStatic(handlerClass, "simulation", MethodType.methodType(particleClass))
                .asType(MethodType.methodType(Object.class));

            mhSize = bind(lookup, particleClass, "size", int.class);
            mhTickIndex = bind(lookup, particleClass, "tickIndex", long.class);
            mhResetGeneration = bind(lookup, particleClass, "resetGeneration", long.class);
            mhSettled = bind(lookup, particleClass, "settled", boolean.class, int.class);
            mhWall = bind(lookup, particleClass, "wall", boolean.class, int.class);
            mhCeiling = bind(lookup, particleClass, "ceiling", boolean.class, int.class);
            mhFluid = bind(lookup, particleClass, "fluid", byte.class, int.class);
            mhFluidSurface = bind(lookup, particleClass, "fluidSurface", boolean.class, int.class);
            mhHeavy = bind(lookup, particleClass, "heavy", boolean.class, int.class);
            mhMagic = bind(lookup, particleClass, "magic", boolean.class, int.class);
            mhMagicOrigin = bind(lookup, particleClass, "magicOrigin", boolean.class, int.class);
            mhBoiling = bind(lookup, particleClass, "boiling", boolean.class, int.class);
            mhHotGround = bind(lookup, particleClass, "hotGround", boolean.class, int.class);
            mhBlockUpdateFading = bind(lookup, particleClass, "blockUpdateFading", boolean.class, int.class);
            mhBlockUpdateDropping = bind(lookup, particleClass, "blockUpdateDropping", boolean.class, int.class);
            mhRetiring = bind(lookup, particleClass, "retiring", boolean.class, int.class);
            mhAmalgamConsuming = bind(lookup, particleClass, "amalgamConsuming", boolean.class, int.class);
            mhSlimy = bind(lookup, particleClass, "slimy", boolean.class, int.class);
            mhClotted = bind(lookup, particleClass, "clotted", boolean.class, int.class);
            mhX = bind(lookup, particleClass, "x", double.class, int.class);
            mhSurfaceOffset = bind(lookup, particleClass, "surfaceOffset", double.class, int.class);
            mhZ = bind(lookup, particleClass, "z", double.class, int.class);
            mhHalfSize = bind(lookup, particleClass, "halfSize", float.class, int.class);
            mhSurfaceRotation = bind(lookup, particleClass, "surfaceRotation", float.class, int.class);
            mhDisplayColor = bind(lookup, particleClass, "displayColor", int.class, int.class);
            mhAge = bind(lookup, particleClass, "age", int.class, int.class);
            mhLifeAlpha = bind(lookup, particleClass, "lifeAlpha", float.class, int.class, float.class);
            mhOpacityMultiplier = bind(lookup, particleClass, "opacityMultiplier", float.class, int.class);
            mhLimitAlpha = bind(lookup, particleClass, "limitAlpha", float.class, int.class, float.class);
            mhSprite = bind(lookup, particleClass, "sprite", int.class, int.class);
            mhAmalgamationGroup = bind(lookup, particleClass, "amalgamationGroup", String.class, int.class);
            mhSurfaceGeometry = lookup.findVirtual(particleClass, "surfaceGeometry", MethodType.methodType(geoClass))
                .asType(MethodType.methodType(Object.class, Object.class));

            mhGeoCount = bind(lookup, geoClass, "count", int.class, int.class);
            mhGeoKind = bind(lookup, geoClass, "kind", byte.class, int.class, int.class);
            mhGeoPlane = bind(lookup, geoClass, "plane", double.class, int.class, int.class);
            mhGeoMinT = bind(lookup, geoClass, "minT", double.class, int.class, int.class);
            mhGeoMaxT = bind(lookup, geoClass, "maxT", double.class, int.class, int.class);
            mhGeoMinS = bind(lookup, geoClass, "minS", double.class, int.class, int.class);
            mhGeoMaxS = bind(lookup, geoClass, "maxS", double.class, int.class, int.class);
            mhGeoTriCoord = bind(lookup, geoClass, "triangleCoordinate", double.class, int.class, int.class, int.class, int.class);
            mhGeoSpriteOffset = bind(lookup, geoClass, "spriteOffset", int.class, int.class, int.class);
            mhGeoMapped = bind(lookup, geoClass, "mapped", boolean.class, int.class, int.class);

            mhTexSnapshot = lookup.findStatic(texClass, "snapshot", MethodType.methodType(snapClass))
                .asType(MethodType.methodType(Object.class));
            mhSnapGeneration = bind(lookup, snapClass, "generation", long.class);
            mhSnapResolve = bind(lookup, snapClass, "resolve", int[].class, String.class);

            // 默认血色配置属于可选增强，缺失时退回内置深血红色
            try {
                cfgClass = Class.forName(Const.CONFIG_CLASS, false, loader);
                valuesClass = Class.forName(Const.CONFIG_VALUES_CLASS, false, loader);
                styleClass = Class.forName(Const.STYLE_CLASS, false, loader);
                mhDefaultValues = lookup.findStatic(cfgClass, "getDefaultValues", MethodType.methodType(valuesClass))
                    .asType(MethodType.methodType(Object.class));
                mhValuesRgb = bind(lookup, valuesClass, "rgb", int.class);
                mhValuesStyle = lookup.findVirtual(valuesClass, "style", MethodType.methodType(styleClass))
                    .asType(MethodType.methodType(Object.class, Object.class));
                mhStyleIsSlimy = bind(lookup, styleClass, "isSlimy", boolean.class);
            } catch (ReflectiveOperationException | LinkageError ignored) {
                mhDefaultValues = null;
            }
            // 仅在当前 Forge 提供双参资源路径工厂时启用图集快照读取，避免触发第三方静态初始化链接失败
            try {
                lookup.findStatic(
                    ResourceLocation.class,
                    "fromNamespaceAndPath",
                    MethodType.methodType(ResourceLocation.class, String.class, String.class)
                );
                atlasSupported = true;
            } catch (NoSuchMethodException | IllegalAccessException ignored) {
                atlasSupported = false;
            }
            available = true;
            DirtyShoeClient.LOG.info("Extra Gore 5.4 compatibility bridge enabled");
        } catch (ReflectiveOperationException | LinkageError | RuntimeException ex) {
            available = false;
            DirtyShoeClient.LOG.info("Extra Gore compatibility disabled: {}", ex.toString());
        }
    }

    // 绑定目标类的实例方法并适配首参数为 Object 以便 invokeExact 零装箱调用
    private static MethodHandle bind(
        MethodHandles.Lookup lookup,
        Class<?> owner,
        String name,
        Class<?> returnType,
        Class<?>... params
    ) throws NoSuchMethodException, IllegalAccessException {
        return lookup.findVirtual(owner, name, MethodType.methodType(returnType, params))
            .asType(MethodType.methodType(returnType, Object.class, params));
    }

    // 判断当前客户端是否成功绑定兼容版本的 Extra Gore
    public static boolean isAvailable() {
        return available;
    }

    // 运行期发生意外链接或反射异常时静默停用并仅警告一次
    private static void disable(Throwable ex) {
        DirtyShoeEngine engine = DirtyShoeClient.engine();

        available = false;
        cachedSim = null;
        cachedGeo = null;
        cachedSnapshot = null;
        cachedPopulated = false;
        SPRITE_CACHE.clear();
        // 血渍采样晚于常规会话更新，停用时立即收敛已声明能力与本地授权
        if (engine != null) engine.session.sendClientFeaturesIfNeeded();
        if (!runtimeWarned) {
            runtimeWarned = true;
            DirtyShoeClient.LOG.warn("Extra Gore compatibility bridge disabled due to runtime error: {}", ex.toString());
        }
    }

    // 资源重载或世界卸载时清空精灵像素缓存与模拟实例引用
    public static void invalidateAtlasCache() {
        SPRITE_CACHE.clear();
        cachedAtlasGen = Long.MIN_VALUE;
        cachedSim = null;
        cachedGeo = null;
        cachedSnapshot = null;
        cachedPopulated = false;
        cachedResetGen = Long.MIN_VALUE;
        cachedTickIndex = Long.MIN_VALUE;
    }

    // 读取并校准 Extra Gore 默认血色，未安装或读取失败时返回内置深血红
    public static int defaultBloodRgb() {
        int rgb;
        boolean viscous;
        Object values;
        Object style;

        if (!available || mhDefaultValues == null) return Const.DEFAULT_BLOOD_RGB;
        try {
            values = mhDefaultValues.invokeExact();
            if (values == null) return Const.DEFAULT_BLOOD_RGB;
            rgb = (int) mhValuesRgb.invokeExact(values);
            style = mhValuesStyle.invokeExact(values);
            viscous = style != null && (boolean) mhStyleIsSlimy.invokeExact(style);
            // 按默认贴图平均灰度与双层着色系数折算缺省深血色
            return scaleRgb(rgb, Const.DEFAULT_AVG_BRIGHTNESS * (viscous ? Const.VISCOUS_TINT_FACTOR : Const.NORMAL_TINT_FACTOR));
        } catch (Throwable ex) {
            return Const.DEFAULT_BLOOD_RGB;
        }
    }

    // 每 tick 最多扫描一次粒子池并建立复用数组二维空间索引
    public static boolean prepareTick() {
        int size;
        int minCx;
        int maxCx;
        int minCz;
        int maxCz;
        long resetGen;
        long tickIdx;
        long atlasGen;
        float half;
        float alpha;
        double px;
        double pz;
        double reach;
        Object sim;
        Object geo;
        Object snap;

        if (!available) return false;
        try {
            sim = mhSimulation.invokeExact();
            if (sim == null) {
                cachedSim = null;
                cachedGeo = null;
                cachedSnapshot = null;
                cachedPopulated = false;
                return false;
            }
            size = (int) mhSize.invokeExact(sim);
            if (size <= 0) {
                cachedSim = sim;
                cachedGeo = null;
                cachedSnapshot = null;
                cachedPopulated = false;
                return false;
            }
            resetGen = (long) mhResetGeneration.invokeExact(sim);
            tickIdx = (long) mhTickIndex.invokeExact(sim);
            if (cachedSim == sim && cachedResetGen == resetGen && cachedTickIndex == tickIdx) {
                return cachedPopulated;
            }
            cachedSim = sim;
            cachedResetGen = resetGen;
            cachedTickIndex = tickIdx;
            cachedPopulated = false;
            geo = mhSurfaceGeometry.invokeExact(sim);
            if (geo == null) return false;
            cachedGeo = geo;
            if (atlasSupported) {
                try {
                    snap = mhTexSnapshot.invokeExact();
                } catch (LinkageError ex) {
                    atlasSupported = false;
                    snap = null;
                }
            } else {
                snap = null;
            }
            cachedSnapshot = snap;
            if (snap != null) {
                atlasGen = (long) mhSnapGeneration.invokeExact(snap);
                if (atlasGen != cachedAtlasGen) {
                    SPRITE_CACHE.clear();
                    cachedAtlasGen = atlasGen;
                }
            }
            if (size > queryStamps.length) {
                // 按粒子容量扩展查询时间戳数组并预留增长余量
                queryStamps = new int[Math.max(size, queryStamps.length * 2)];
            }
            beginGrid();
            for (int i = 0; i < size; i++) {
                // 仅收录已落地且非重血、非魔法、非流体、非沸腾或退场中的地面血渍
                if (!(boolean) mhSettled.invokeExact(sim, i)
                        || (boolean) mhWall.invokeExact(sim, i)
                        || (boolean) mhCeiling.invokeExact(sim, i)
                        || (byte) mhFluid.invokeExact(sim, i) != 0
                        || (boolean) mhFluidSurface.invokeExact(sim, i)
                        || (boolean) mhHeavy.invokeExact(sim, i)
                        || (boolean) mhMagic.invokeExact(sim, i)
                        || (boolean) mhMagicOrigin.invokeExact(sim, i)
                        || (boolean) mhBoiling.invokeExact(sim, i)
                        || (boolean) mhHotGround.invokeExact(sim, i)
                        || (boolean) mhBlockUpdateFading.invokeExact(sim, i)
                        || (boolean) mhBlockUpdateDropping.invokeExact(sim, i)
                        || (boolean) mhRetiring.invokeExact(sim, i)
                        || (boolean) mhAmalgamConsuming.invokeExact(sim, i)) {
                    continue;
                }
                half = (float) mhHalfSize.invokeExact(sim, i);
                if (!Float.isFinite(half) || half <= Const.MIN_HALF_SIZE) continue;
                if ((int) mhGeoCount.invokeExact(geo, i) <= 0) continue;
                // 合并寿命、外观倍率与上限退场透明度以剔除不可见血渍
                alpha = (float) mhLifeAlpha.invokeExact(sim, i, (float) (int) mhAge.invokeExact(sim, i))
                    * (float) mhOpacityMultiplier.invokeExact(sim, i)
                    * (float) mhLimitAlpha.invokeExact(sim, i, 0.0f);
                if (!Float.isFinite(alpha) || alpha <= Const.MIN_EFFECTIVE_ALPHA) continue;
                px = (double) mhX.invokeExact(sim, i);
                pz = (double) mhZ.invokeExact(sim, i);
                if (!Double.isFinite(px) || !Double.isFinite(pz)) continue;
                // 按旋转方形外接半径写入受限整数方格空间桶
                reach = Math.min(Const.MAX_BUCKET_RADIUS, half * Const.SQRT2);
                // 拒绝越过整数坐标边界的粒子，避免桶遍历计数器溢出回绕死循环
                if (!withinBucketBounds(px, pz, reach)) continue;
                // 将粒子外接范围映射为需要写入的整数空间桶区间
                minCx = floor(px - reach);
                maxCx = floor(px + reach);
                minCz = floor(pz - reach);
                maxCz = floor(pz + reach);
                for (int cz = minCz; cz <= maxCz; cz++) {
                    for (int cx = minCx; cx <= maxCx; cx++) {
                        insertNode(cx, cz, i);
                    }
                }
                cachedPopulated = true;
            }
            return cachedPopulated;
        } catch (Throwable ex) {
            disable(ex);
            return false;
        }
    }

    // 通过递增代际印记清空空间桶以实现零堆分配复位
    private static void beginGrid() {
        gridStamp++;
        if (gridStamp == 0) {
            gridStamp = 1;
            Arrays.fill(bucketStamps, 0);
        }
        usedBuckets = 0;
        nodeCount = 0;
    }

    // 向整数方格桶插入粒子索引节点并在高负载时倍增哈希桶容量
    private static void insertNode(int cx, int cz, int particleId) {
        int slot;
        int node;
        long key;

        if (nodeCount >= nodeParticle.length) {
            if (nodeParticle.length >= Const.MAX_NODES) return;
            // 成对扩展粒子索引与链表节点数组并受节点上限约束
            nodeParticle = Arrays.copyOf(nodeParticle, Math.min(Const.MAX_NODES, nodeParticle.length * 2));
            nodeNext = Arrays.copyOf(nodeNext, nodeParticle.length);
        }
        // 达到负载阈值时触发扩容以控制桶探测长度
        if (usedBuckets * 2 >= bucketKeys.length) rehashBuckets();
        // 将二维整数格坐标打包为长整型桶键
        key = packCell(cx, cz);
        // 将混合后的坐标键映射到当前哈希桶范围
        slot = mixKey(key) & bucketMask;
        while (bucketStamps[slot] == gridStamp && bucketKeys[slot] != key) {
            // 线性探测下一桶位并通过掩码回绕
            slot = (slot + 1) & bucketMask;
        }
        if (bucketStamps[slot] != gridStamp) {
            bucketStamps[slot] = gridStamp;
            bucketKeys[slot] = key;
            bucketHeads[slot] = -1;
            usedBuckets++;
        }
        node = nodeCount++;
        nodeParticle[node] = particleId;
        nodeNext[node] = bucketHeads[slot];
        bucketHeads[slot] = node;
    }

    // 扩容并重建当前代际的空间桶哈希表
    private static void rehashBuckets() {
        // 倍增空间桶容量并计算新表掩码
        int newSize = bucketKeys.length * 2;
        int newMask = newSize - 1;
        int dst;
        long key;
        long[] nextKeys = new long[newSize];
        int[] nextStamps = new int[newSize];
        int[] nextHeads = new int[newSize];

        for (int i = 0; i < bucketKeys.length; i++) {
            if (bucketStamps[i] != gridStamp) continue;
            key = bucketKeys[i];
            // 将原有坐标键重新映射到扩容后的哈希桶范围
            dst = mixKey(key) & newMask;
            // 在新表中线性探测空闲桶位并通过掩码回绕
            while (nextStamps[dst] == gridStamp) dst = (dst + 1) & newMask;
            nextStamps[dst] = gridStamp;
            nextKeys[dst] = key;
            nextHeads[dst] = bucketHeads[i];
        }
        bucketKeys = nextKeys;
        bucketStamps = nextStamps;
        bucketHeads = nextHeads;
        bucketMask = newMask;
    }

    // 查找指定整数方格桶头节点索引，无命中返回负一
    private static int findBucketHead(int cx, int cz) {
        int slot;
        long key = packCell(cx, cz);

        // 将混合后的坐标键映射到当前哈希桶范围
        slot = mixKey(key) & bucketMask;
        while (bucketStamps[slot] == gridStamp) {
            if (bucketKeys[slot] == key) return bucketHeads[slot];
            // 线性探测下一桶位并通过掩码回绕
            slot = (slot + 1) & bucketMask;
        }
        return -1;
    }

    // 按粗筛、几何补丁精筛与旋转 UV 图集像素三级判定脚底是否踩中地面血渍
    public static void sampleGround(double px, double footY, double pz, SampleResult out) {
        int node;
        int id;
        int patchCount;
        int spriteOffset;
        int displayRgb;
        int sampleRgb;
        byte kind;
        float half;
        float rot;
        float alpha;
        float maxAlpha = 0.0f;
        float weightSum = 0.0f;
        float rSum = 0.0f;
        float gSum = 0.0f;
        float bSum = 0.0f;
        double particleX;
        double particleZ;
        double dx;
        double dz;
        double reach;
        double offset;
        double u;
        double v;
        double patchY;
        boolean matched;
        boolean viscous;
        Object sim = cachedSim;
        Object geo = cachedGeo;

        out.clear();
        if (!available || !cachedPopulated || sim == null || geo == null
                || !Double.isFinite(px) || !Double.isFinite(footY) || !Double.isFinite(pz)) return;
        node = findBucketHead(floor(px), floor(pz));
        if (node < 0) return;
        queryStamp++;
        if (queryStamp == 0) {
            queryStamp = 1;
            Arrays.fill(queryStamps, 0);
        }
        try {
            while (node >= 0) {
                id = nodeParticle[node];
                node = nodeNext[node];
                if (id < queryStamps.length) {
                    if (queryStamps[id] == queryStamp) continue;
                    queryStamps[id] = queryStamp;
                }
                half = (float) mhHalfSize.invokeExact(sim, id);
                if (!Float.isFinite(half) || half <= Const.MIN_HALF_SIZE) continue;
                particleX = (double) mhX.invokeExact(sim, id);
                particleZ = (double) mhZ.invokeExact(sim, id);
                // 将脚底坐标转换为相对粒子中心的水平位移
                dx = px - particleX;
                dz = pz - particleZ;
                // 先以旋转外接界进行粗筛，跳过远处候选粒子
                reach = half * Const.COARSE_FACTOR;
                if (!(Math.abs(dx) <= reach && Math.abs(dz) <= reach)) continue;
                offset = (double) mhSurfaceOffset.invokeExact(sim, id);
                patchCount = (int) mhGeoCount.invokeExact(geo, id);
                matched = false;
                spriteOffset = 0;
                for (int patch = 0; patch < patchCount; patch++) {
                    kind = (byte) mhGeoKind.invokeExact(geo, id, patch);

                    if (kind == Const.KIND_TOP) {
                        // 扣除渲染偏移，恢复接触面高度
                        patchY = (double) mhGeoPlane.invokeExact(geo, id, patch) - offset;
                        if (!(Math.abs(patchY - footY) <= Const.Y_TOLERANCE)) continue;
                        if (!containsFinite(px, (double) mhGeoMinT.invokeExact(geo, id, patch), (double) mhGeoMaxT.invokeExact(geo, id, patch))
                                || !containsFinite(pz, (double) mhGeoMinS.invokeExact(geo, id, patch), (double) mhGeoMaxS.invokeExact(geo, id, patch))) {
                            continue;
                        }
                        matched = true;
                        spriteOffset = (int) mhGeoSpriteOffset.invokeExact(geo, id, patch);
                        break;
                    }
                    if (kind == Const.KIND_MODEL_TRI_UP && !(boolean) mhGeoMapped.invokeExact(geo, id, patch)) {
                        // 对朝上三角形插值采样点的表面高度
                        patchY = triangleHitY(
                            px, pz,
                            (double) mhGeoTriCoord.invokeExact(geo, id, patch, 0, 0),
                            (double) mhGeoTriCoord.invokeExact(geo, id, patch, 0, 1),
                            (double) mhGeoTriCoord.invokeExact(geo, id, patch, 0, 2),
                            (double) mhGeoTriCoord.invokeExact(geo, id, patch, 1, 0),
                            (double) mhGeoTriCoord.invokeExact(geo, id, patch, 1, 1),
                            (double) mhGeoTriCoord.invokeExact(geo, id, patch, 1, 2),
                            (double) mhGeoTriCoord.invokeExact(geo, id, patch, 2, 0),
                            (double) mhGeoTriCoord.invokeExact(geo, id, patch, 2, 1),
                            (double) mhGeoTriCoord.invokeExact(geo, id, patch, 2, 2)
                        );
                        // 扣除表面渲染偏移后比较真实接触高度
                        if (Double.isFinite(patchY) && Math.abs((patchY - offset) - footY) <= Const.Y_TOLERANCE) {
                            matched = true;
                            spriteOffset = (int) mhGeoSpriteOffset.invokeExact(geo, id, patch);
                            break;
                        }
                    }
                }
                if (!matched) continue;
                rot = (float) mhSurfaceRotation.invokeExact(sim, id);
                // 始终使用未预扩半径执行逆旋转 UV 映射
                u = rotatedU(dx, dz, half, rot);
                v = rotatedV(dx, dz, half, rot);
                if (!(u >= 0.0 && u < 1.0 && v >= 0.0 && v < 1.0)) continue;
                viscous = (boolean) mhSlimy.invokeExact(sim, id) || (boolean) mhClotted.invokeExact(sim, id);
                displayRgb = (int) mhDisplayColor.invokeExact(sim, id);
                sampleRgb = sampleSpriteColor(sim, id, spriteOffset, u, v, displayRgb, viscous);
                if (sampleRgb < 0) continue;
                // 合并寿命、外观倍率与退场透明度
                alpha = (float) mhLifeAlpha.invokeExact(sim, id, (float) (int) mhAge.invokeExact(sim, id))
                    * (float) mhOpacityMultiplier.invokeExact(sim, id)
                    * (float) mhLimitAlpha.invokeExact(sim, id, 0.0f);
                if (!Float.isFinite(alpha) || alpha <= Const.MIN_EFFECTIVE_ALPHA) continue;
                // 按有效透明度加权合并重叠血渍颜色，强度只取最大单点值避免堆叠放大
                rSum += ((sampleRgb >> 16) & 255) * alpha;
                gSum += ((sampleRgb >> 8) & 255) * alpha;
                bSum += (sampleRgb & 255) * alpha;
                weightSum += alpha;
                if (alpha > maxAlpha) maxAlpha = alpha;
            }
            if (weightSum > 0.0f) {
                out.hit = true;
                // 归一化加权均值并重新打包为 RGB
                out.rgb = (Math.round(rSum / weightSum) << 16)
                    | (Math.round(gSum / weightSum) << 8)
                    | Math.round(bSum / weightSum);
                out.strength = Math.min(1.0f, maxAlpha);
            }
        } catch (Throwable ex) {
            out.clear();
            disable(ex);
        }
    }

    // 采样实时图集精灵像素透明度与校准颜色；图集未就绪时回退至默认中央不透明区判定
    private static int sampleSpriteColor(
        Object sim,
        int id,
        int spriteOffset,
        double u,
        double v,
        int displayRgb,
        boolean viscous
    ) throws Throwable {
        int variant;
        int atlasIdx;
        int px;
        int py;
        int abgr;
        int[] family;
        String group;
        SpritePixels sprite;

        if (cachedSnapshot == null) return fallbackSample(u, v, displayRgb, viscous);
        group = (String) mhAmalgamationGroup.invokeExact(sim, id);
        // 将精灵编号与补丁偏移折回变体范围
        variant = ((int) mhSprite.invokeExact(sim, id) + spriteOffset) & (Const.DEFAULT_VARIANTS - 1);
        family = (int[]) mhSnapResolve.invokeExact(cachedSnapshot, group);
        atlasIdx = (family != null && variant < family.length) ? family[variant] : variant;
        sprite = loadSprite(atlasIdx);
        if (sprite == SpritePixels.MISSING || sprite.abgr == null) return fallbackSample(u, v, displayRgb, viscous);
        // 将归一化局部 UV 映射到精灵离散像素坐标
        px = Math.min(sprite.width - 1, Math.max(0, (int) (u * sprite.width)));
        py = Math.min(sprite.height - 1, Math.max(0, (int) (v * sprite.height)));
        abgr = sprite.abgr[py * sprite.width + px];
        // 从图集像素提取透明度并排除不可见区域
        if (((abgr >>> 24) & 255) < Const.MIN_SPRITE_ALPHA) return -1;
        return calibratePixelRgb(abgr, displayRgb, viscous);
    }

    // 一次性拷贝图集精灵像素到纯 Java 数组，避免长期持有 NativeImage 引用
    private static SpritePixels loadSprite(int atlasIdx) {
        int width;
        int height;
        int[] abgr;
        String spriteName;
        Minecraft mc;
        AbstractTexture texture;
        TextureAtlasSprite sprite;
        SpritePixels cached = SPRITE_CACHE.get(atlasIdx);

        if (cached != null) return cached;
        mc = Minecraft.getInstance();
        if (mc == null) return SpritePixels.MISSING;
        texture = mc.getTextureManager().getTexture(Const.BLOOD_ATLAS, null);
        if (!(texture instanceof TextureAtlas atlas)) return SpritePixels.MISSING;
        spriteName = Const.SPRITE_PREFIX + (atlasIdx < Const.DEFAULT_VARIANTS ? "default_" + atlasIdx : "custom_" + (atlasIdx - Const.DEFAULT_VARIANTS));
        sprite = atlas.getSprite(new ResourceLocation(Const.MOD_ID, spriteName));
        if (sprite == null || MissingTextureAtlasSprite.getLocation().equals(sprite.contents().name())) {
            SPRITE_CACHE.put(atlasIdx, SpritePixels.MISSING);
            return SpritePixels.MISSING;
        }
        try {
            width = sprite.contents().width();
            height = sprite.contents().height();
            if (width <= 0 || height <= 0) {
                SPRITE_CACHE.put(atlasIdx, SpritePixels.MISSING);
                return SpritePixels.MISSING;
            }
            // 按精灵宽高分配连续像素缓冲区
            abgr = new int[width * height];
            for (int y = 0; y < height; y++) {
                // 按行优先将精灵二维像素映射到一维颜色数组
                for (int x = 0; x < width; x++) abgr[y * width + x] = sprite.getPixelRGBA(0, x, y);
            }
            cached = new SpritePixels(width, height, abgr);
        } catch (RuntimeException ex) {
            cached = SpritePixels.MISSING;
        }
        SPRITE_CACHE.put(atlasIdx, cached);
        return cached;
    }

    // 图集未就绪时要求落点位于默认贴图中央不透明区并按比例压暗血色
    public static int fallbackSample(double u, double v, int displayRgb, boolean viscous) {
        if (!(u >= Const.FALLBACK_UV_MIN && u <= Const.FALLBACK_UV_MAX
                && v >= Const.FALLBACK_UV_MIN && v <= Const.FALLBACK_UV_MAX)) {
            return -1;
        }
        return fallbackCalibratedRgb(displayRgb, viscous);
    }

    // 计算相对血渍中心逆旋转后的局部横向 UV 坐标
    public static double rotatedU(double dx, double dz, float halfSize, float rotation) {
        double cos = Math.cos(rotation);
        double sin = Math.sin(rotation);

        // 与 Extra Gore 片元着色器一致地按正交基投影到局部横轴
        return (dx * cos + dz * sin) / (2.0 * halfSize) + 0.5;
    }

    // 计算相对血渍中心逆旋转后的局部纵向 UV 坐标
    public static double rotatedV(double dx, double dz, float halfSize, float rotation) {
        double cos = Math.cos(rotation);
        double sin = Math.sin(rotation);

        // 与 Extra Gore 片元着色器一致地按正交基投影到局部纵轴
        return (dz * cos - dx * sin) / (2.0 * halfSize) + 0.5;
    }

    // 在 XZ 平面执行二维重心坐标判定并返回三角形内插值高度，未命中返回 NaN
    public static double triangleHitY(
        double px, double pz,
        double ax, double ay, double az,
        double bx, double by, double bz,
        double cx, double cy, double cz
    ) {
        // 将三角形边向量和采样点转换到同一局部坐标系
        double v0x = bx - ax;
        double v0z = bz - az;
        double v1x = cx - ax;
        double v1z = cz - az;
        double v2x = px - ax;
        double v2z = pz - az;
        double det;
        double invDet;
        double u;
        double v;
        double w;

        // 计算二维叉积行列式以过滤退化三角形
        det = v0x * v1z - v1x * v0z;
        if (Math.abs(det) <= Const.TRI_DET_EPSILON) return Double.NaN;
        // 预计算行列式倒数供重心坐标归一化复用
        invDet = 1.0 / det;
        // 求解重心坐标分量并允许微幅边界容差
        u = (v2x * v1z - v1x * v2z) * invDet;
        v = (v0x * v2z - v2x * v0z) * invDet;
        w = 1.0 - u - v;
        if (u < Const.BARY_EPSILON || v < Const.BARY_EPSILON || w < Const.BARY_EPSILON) return Double.NaN;
        // 使用重心权重插值三角形表面世界高度
        return w * ay + u * by + v * cy;
    }

    // 将 ABGR 贴图像素与显示色及双层着色系数逐通道相乘校准为 RGB
    public static int calibratePixelRgb(int abgr, int displayRgb, boolean viscous) {
        int r;
        int g;
        int b;
        float factor = viscous ? Const.VISCOUS_TINT_FACTOR : Const.NORMAL_TINT_FACTOR;

        // 从 ABGR 提取各通道并按像素亮度与双层系数共同缩放
        r = clampByte(Math.round(((displayRgb >> 16) & 255) * ((abgr & 255) / 255.0f) * factor));
        g = clampByte(Math.round(((displayRgb >> 8) & 255) * (((abgr >>> 8) & 255) / 255.0f) * factor));
        b = clampByte(Math.round((displayRgb & 255) * (((abgr >>> 16) & 255) / 255.0f) * factor));
        // 将校准后的三通道重新打包为 RGB 整数
        return (r << 16) | (g << 8) | b;
    }

    // 图集不可用时按经验系数校准显示 RGB 色调
    public static int fallbackCalibratedRgb(int displayRgb, boolean viscous) {
        return scaleRgb(displayRgb, viscous ? Const.FALLBACK_VISCOUS_SCALE : Const.FALLBACK_NORMAL_SCALE);
    }

    // 将 RGB 颜色按统一标量系数缩放并钳制到字节范围
    private static int scaleRgb(int rgb, float scale) {
        // 提取原色各通道并按统一比例缩放至有效字节区间
        int r = clampByte(Math.round(((rgb >> 16) & 255) * scale));
        int g = clampByte(Math.round(((rgb >> 8) & 255) * scale));
        int b = clampByte(Math.round((rgb & 255) * scale));

        // 将缩放后的三通道重新打包为 RGB 整数
        return (r << 16) | (g << 8) | b;
    }

    // 将整数颜色分量钳制在合法字节区间
    private static int clampByte(int value) {
        return Math.max(0, Math.min(255, value));
    }

    // 将二维整数方格坐标压缩为长整型桶键
    private static long packCell(int cx, int cz) {
        // 将横纵整数方格坐标分别写入桶键的高低半区
        return ((long) cx << 32) | (cz & 0xffffffffL);
    }

    // 混合长整型哈希位以减少空间桶聚集冲突
    private static int mixKey(long key) {
        // 混合桶键高低位以降低相邻坐标的哈希冲突
        key ^= key >>> 33;
        key *= 0xff51afd7ed558ccdL;
        key ^= key >>> 33;
        return (int) key;
    }

    // 判定粒子外接范围是否完全落在整数方格桶坐标边界内
    public static boolean withinBucketBounds(double px, double pz, double reach) {
        return Double.isFinite(px)
            && Double.isFinite(pz)
            && Double.isFinite(reach)
            && px - reach >= Integer.MIN_VALUE
            && px + reach < Integer.MAX_VALUE
            && pz - reach >= Integer.MIN_VALUE
            && pz + reach < Integer.MAX_VALUE;
    }

    // 判定采样点是否落在有限区间边界内，拒绝浮点压缩溢出的非有限值
    public static boolean containsFinite(double value, double low, double high) {
        return Double.isFinite(value)
            && Double.isFinite(low)
            && Double.isFinite(high)
            && value >= low
            && value <= high;
    }

    // 执行与原版一致的向下取整
    private static int floor(double value) {
        int i = (int) value;

        return value < i ? i - 1 : i;
    }
}
