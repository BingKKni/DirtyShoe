package io.github.bingkkni.dirtyshoe.core.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiConsumer;

// 双端共用的 dirtyshoe.json 配置文件读写与热重载模型
public final class DirtyShoeConfig {
    // 配置文件名与默认浑水生物群系常量
    public static final class Const {
        public static final String FILE_NAME = "dirtyshoe.json"; // 配置文件名
        public static final List<String> DEFAULT_DIRTY_BIOMES = List.of("minecraft:swamp", "minecraft:mangrove_swamp"); // 默认浑水群系列表

        private Const() {}
    }

    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create(); // 配置文件序列化器

    // 消息语言选择模式
    public static final class MessageMode {
        public static final String FOLLOW_CLIENT = "follow_client"; // 跟随玩家语言
        public static final String SERVER_ONLY = "server_only"; // 固定服务器语言

        private MessageMode() {}
    }

    // 方块材质档位
    public static final class BlockDefaults {
        public double defaultFactor = SurfaceRules.Const.DEFAULT_FACTOR;
        public double glassIce = SurfaceRules.Const.FACTOR_GLASS_ICE;
        public double iceBrick = SurfaceRules.Const.FACTOR_ICE_BRICK;
        public double glazed = SurfaceRules.Const.FACTOR_GLAZED;
        public double snow = SurfaceRules.Const.FACTOR_SNOW;
        public double carpet = SurfaceRules.Const.FACTOR_CARPET;
        public double smooth = SurfaceRules.Const.FACTOR_SMOOTH;
        public double cut = SurfaceRules.Const.FACTOR_CUT;
        public double rough = SurfaceRules.Const.FACTOR_ROUGH;
        public double gravel = SurfaceRules.Const.FACTOR_GRAVEL;
        public double sand = SurfaceRules.Const.FACTOR_SAND;
        public double soil = SurfaceRules.Const.FACTOR_SOIL;
        public double mud = SurfaceRules.Const.FACTOR_MUD;

        // 非有限倍率还原对应材质默认值
        public void sanitize() {
            defaultFactor = limit(defaultFactor, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.DEFAULT_FACTOR);
            glassIce = limit(glassIce, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.FACTOR_GLASS_ICE);
            iceBrick = limit(iceBrick, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.FACTOR_ICE_BRICK);
            glazed = limit(glazed, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.FACTOR_GLAZED);
            snow = limit(snow, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.FACTOR_SNOW);
            carpet = limit(carpet, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.FACTOR_CARPET);
            smooth = limit(smooth, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.FACTOR_SMOOTH);
            cut = limit(cut, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.FACTOR_CUT);
            rough = limit(rough, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.FACTOR_ROUGH);
            gravel = limit(gravel, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.FACTOR_GRAVEL);
            sand = limit(sand, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.FACTOR_SAND);
            soil = limit(soil, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.FACTOR_SOIL);
            mud = limit(mud, SurfaceRules.Const.MAX_FACTOR, SurfaceRules.Const.FACTOR_MUD);
        }
    }

    // 维度常驻气候
    public static final class DimensionClimate {
        public double wet;
        public double dry;

        // 创建中性气候
        public DimensionClimate() {}

        // 设置维度环境强度
        public DimensionClimate(double wet, double dry) {
            this.wet = wet;
            this.dry = dry;
            sanitize();
        }

        // 将维度强度限制在快照允许范围
        public void sanitize() {
            wet = limit(wet, Climate.Const.MAX_WET, 0.0);
            dry = limit(dry, 1.0, 0.0);
        }
    }

    // 降雨与雷暴参数
    public static final class RainSettings {
        public double rainWetGain = Climate.Const.RAIN_GAIN;
        public double thunderWetGain = Climate.Const.THUNDER_GAIN;
        public double rainWetCap = Climate.Const.RAIN_CAP;
        public double thunderWetCap = Climate.Const.THUNDER_CAP;
        public double rainWetDecay = Climate.Const.RAIN_DECAY;
        public double rainDirtMultiplier = 1.0;
        public double thunderDirtMultiplier = 1.0;

        // 限制降雨强度与额外沾灰倍率
        public void sanitize() {
            rainWetGain = limit(rainWetGain, Climate.Const.MAX_WET, Climate.Const.RAIN_GAIN);
            thunderWetGain = limit(thunderWetGain, Climate.Const.MAX_WET, Climate.Const.THUNDER_GAIN);
            rainWetCap = limit(rainWetCap, Climate.Const.MAX_WET, Climate.Const.RAIN_CAP);
            thunderWetCap = limit(thunderWetCap, Climate.Const.MAX_WET, Climate.Const.THUNDER_CAP);
            rainWetDecay = limit(rainWetDecay, Climate.Const.MAX_WET, Climate.Const.RAIN_DECAY);
            rainDirtMultiplier = limit(rainDirtMultiplier, SurfaceRules.Const.MAX_FACTOR, 1.0);
            thunderDirtMultiplier = limit(thunderDirtMultiplier, SurfaceRules.Const.MAX_FACTOR, 1.0);
        }
    }

    public double dirtRateMultiplier = 1.0;
    public boolean armorCheck = true;
    public boolean showHudEffects = true;
    public boolean requireClientMod = false;
    private boolean replaceDefaultDimensions;
    public BlockDefaults blockDefaults = new BlockDefaults();
    public Map<String, Double> blockTags = new LinkedHashMap<>();
    public Map<String, Double> blocks = new LinkedHashMap<>();
    public Map<String, DimensionClimate> dimensions = defaultDimensions();
    public RainSettings rain = new RainSettings();
    public String messageMode = MessageMode.FOLLOW_CLIENT;
    public String serverLocale = ServerI18n.Const.FALLBACK_LOCALE;
    public Set<String> dirtyWaterBiomes = new LinkedHashSet<>(Const.DEFAULT_DIRTY_BIOMES);

    // 加载配置文件；不存在时生成默认文件，异常时回退内置默认值
    public static DirtyShoeConfig load(Path configDir, BiConsumer<String, Throwable> warning) {
        Path path = configDir.resolve(Const.FILE_NAME);
        DirtyShoeConfig rules;

        try {
            if (Files.exists(path)) {
                rules = GSON.fromJson(Files.readString(path), DirtyShoeConfig.class);
                if (rules != null) {
                    rules.sanitize();
                    return rules;
                }
            }
            rules = new DirtyShoeConfig();
            AtomicFiles.writeAtomic(path, GSON.toJson(rules).getBytes(StandardCharsets.UTF_8));
            return rules;
        } catch (Exception ex) {
            warning.accept("Unable to read " + Const.FILE_NAME + "; using built-in surface rules", ex);
            return new DirtyShoeConfig();
        }
    }

    // 就地重读配置文件，供资源重载或配置刷新时同步最新参数
    public synchronized boolean reload(Path configDir, BiConsumer<String, Throwable> warning) {
        DirtyShoeConfig fresh;

        try {
            fresh = GSON.fromJson(Files.readString(configDir.resolve(Const.FILE_NAME)), DirtyShoeConfig.class);
            if (fresh == null) throw new IOException("Empty configuration");
            fresh.sanitize();
        } catch (IOException | RuntimeException ex) {
            warning.accept("Unable to reload " + Const.FILE_NAME, ex);
            return false;
        }
        // 主线程只在完整校验通过后提交全部字段
        apply(fresh);
        return true;
    }

    // 比较编辑前后的配置时不能触发就地校验
    String snapshotText() {
        return GSON.toJson(this);
    }

    // 通过配置序列化器深拷贝所有嵌套集合和参数
    DirtyShoeConfig copy() {
        return GSON.fromJson(GSON.toJsonTree(this), DirtyShoeConfig.class);
    }

    // 接管已经校验且不再由调用方修改的独立快照
    synchronized void apply(DirtyShoeConfig fresh) {
        this.replaceDefaultDimensions = fresh.replaceDefaultDimensions;
        this.armorCheck = fresh.armorCheck;
        this.showHudEffects = fresh.showHudEffects;
        this.dirtRateMultiplier = fresh.dirtRateMultiplier;
        this.requireClientMod = fresh.requireClientMod;
        this.blocks = fresh.blocks;
        this.blockDefaults = fresh.blockDefaults;
        this.blockTags = fresh.blockTags;
        this.dimensions = fresh.dimensions;
        this.rain = fresh.rain;
        this.messageMode = fresh.messageMode;
        this.serverLocale = fresh.serverLocale;
        this.dirtyWaterBiomes = fresh.dirtyWaterBiomes;
    }

    // 非有限输入回退默认值，有限值钳制到非负区间
    private static double limit(double value, double max, double fallback) {
        return Double.isFinite(value) ? Math.max(0.0, Math.min(max, value)) : fallback;
    }

    // 只有内置条目缺失时才关闭默认规则合并
    void updateDimensions() {
        replaceDefaultDimensions = !dimensions.keySet().containsAll(defaultDimensions().keySet());
    }

    // 每份配置独立持有内置维度参数
    private static Map<String, DimensionClimate> defaultDimensions() {
        Map<String, DimensionClimate> result = new LinkedHashMap<>();

        result.put("minecraft:the_nether", new DimensionClimate(0.0, 0.65));
        result.put("minecraft:the_end", new DimensionClimate(0.0, 0.6));
        return result;
    }

    // 按维度注册名或世界名查询常驻气候
    public DimensionClimate dimensionClimate(String dimensionId) {
        DimensionClimate climate = dimensions.get(dimensionId);

        return climate == null ? new DimensionClimate() : climate;
    }

    // 标签内部统一使用带井号的键
    public static String normalizeTagKey(String key) {
        String name = key == null ? "" : key.strip();

        if (name.startsWith("#")) name = name.substring(1);
        return name.isBlank() || name.contains("#") ? "" : "#" + name;
    }

    // 单方块优先，其次按传入标签顺序查找，最后匹配材质
    public double blockFactor(String id, Iterable<String> tags) {
        int priority = Integer.MAX_VALUE;
        Double factor = blocks.get(id);
        String key;

        if (factor != null) return factor;
        for (String tag : tags) {
            key = normalizeTagKey(tag);
            factor = blockTags.get(key);
            // 先遍历完自定义标签，内置标签取固定优先级
            priority = Math.min(priority, SurfaceRules.tagPriority(key));
            if (factor != null) return factor;
        }
        return SurfaceRules.factorByPriority(priority, id, blockDefaults);
    }

    // 复制有效倍率并规范化标签前缀
    private static Map<String, Double> factors(Map<String, Double> source, boolean tags) {
        Map<String, Double> result = new LinkedHashMap<>();
        String key;

        if (source == null) return result;
        for (var entry : source.entrySet()) {
            key = tags ? normalizeTagKey(entry.getKey()) : entry.getKey();
            // 混入方块表的标签不能覆盖独立的标签配置
            if (!tags && key != null && key.contains("#")) continue;
            if (key != null && !key.isBlank() && entry.getValue() != null && Double.isFinite(entry.getValue())) {
                result.put(key, SurfaceRules.clampFactor(entry.getValue()));
            }
        }
        return result;
    }

    // 补齐缺失配置并过滤非法输入
    public void sanitize() {
        // 旧配置按增量合并，编辑器明确删除内置维度后按完整清单加载
        Map<String, DimensionClimate> climates = replaceDefaultDimensions ? new LinkedHashMap<>() : defaultDimensions();

        if (blockDefaults == null) blockDefaults = new BlockDefaults();
        blockDefaults.sanitize();
        blocks = factors(blocks, false);
        blockTags = factors(blockTags, true);
        if (dimensions != null) dimensions.forEach((key, value) -> {
            if (key == null || key.isBlank() || value == null) return;
            value.sanitize();
            climates.put(key, value);
        });
        dimensions = climates;
        if (rain == null) rain = new RainSettings();
        rain.sanitize();
        if (!MessageMode.SERVER_ONLY.equals(messageMode)) messageMode = MessageMode.FOLLOW_CLIENT;
        serverLocale = ServerI18n.normalizeLocale(serverLocale);
        dirtyWaterBiomes = new LinkedHashSet<>(dirtyWaterBiomes == null ? Const.DEFAULT_DIRTY_BIOMES : dirtyWaterBiomes);
        dirtyWaterBiomes.removeIf(id -> id == null || id.isBlank());
        dirtRateMultiplier = limit(dirtRateMultiplier, SurfaceRules.Const.MAX_FACTOR, 1.0);
    }

    // 在调用线程校验并冻结完整配置
    private byte[] encode() {
        sanitize();
        return GSON.toJson(this).getBytes(StandardCharsets.UTF_8);
    }

    // 原子保存完整配置
    public void save(Path configDir) throws IOException {
        AtomicFiles.writeAtomic(configDir.resolve(Const.FILE_NAME), encode());
    }

    // 后台顺序写入独立配置快照
    public CompletableFuture<Boolean> saveAsync(Path configDir, BiConsumer<String, Throwable> warning) {
        byte[] data = encode();

        return AtomicFiles.runIoAsync(() -> {
            try {
                AtomicFiles.writeAtomic(configDir.resolve(Const.FILE_NAME), data);
                return true;
            } catch (IOException | RuntimeException ex) {
                warning.accept("Cannot save " + Const.FILE_NAME, ex);
                return false;
            }
        });
    }

    // 仅局部更新磁盘配置中的护甲开关字段，保留用户手动修改过的其他配置项
    public void saveArmorCheck(Path configDir, boolean enabled) throws IOException {
        writeArmorCheck(configDir, enabled, GSON.toJsonTree(this).getAsJsonObject());
        armorCheck = enabled;
    }

    // 只写磁盘，不让排队中的旧任务回写内存开关
    private static void writeArmorCheck(Path configDir, boolean enabled, JsonObject defaults) throws IOException {
        Path path = configDir.resolve(Const.FILE_NAME);
        JsonObject config = Files.exists(path)
            ? JsonParser.parseString(Files.readString(path)).getAsJsonObject()
            : defaults;

        config.addProperty("armorCheck", enabled);
        AtomicFiles.writeAtomic(path, GSON.toJson(config).getBytes(StandardCharsets.UTF_8));
    }

    // 异步写盘更新护甲开关配置，避免阻塞客户端渲染线程
    public CompletableFuture<Boolean> saveArmorCheckAsync(Path configDir, boolean enabled, BiConsumer<String, Throwable> warning) {
        JsonObject defaults;

        armorCheck = enabled;
        // 在调用线程捕获配置副本，后台仅操作独立数据
        defaults = GSON.toJsonTree(this).getAsJsonObject();
        return AtomicFiles.runIoAsync(() -> {
            try {
                writeArmorCheck(configDir, enabled, defaults);
                return true;
            } catch (IOException | RuntimeException ex) {
                warning.accept("Cannot save armorCheck to " + configDir.resolve(Const.FILE_NAME), ex);
                return false;
            }
        });
    }
}
