package io.github.bingkkni.dirtyshoe.core.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiConsumer;
import java.util.function.Supplier;

// 双端共用的 dirtyshoe.json 配置文件读写与热重载模型
public final class DirtyShoeConfig {
    // 配置文件名与默认浑水生物群系常量
    public static final class Const {
        public static final String FILE_NAME = "dirtyshoe.json"; // 配置文件名
        public static final List<String> DEFAULT_DIRTY_BIOMES = List.of("minecraft:swamp", "minecraft:mangrove_swamp"); // 默认浑水群系列表

        public static final double MAX_WASH_STAIN = 1000.0; // 清洗与浸染倍率上限
        public static final double MAX_SHAKE = 200.0; // 浮尘抖落倍率上限
        public static final double MAX_DIRT = 100.0; // 移动沾灰倍率上限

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

    // 各动作相对基础速度或强度的倍率
    public static final class ActionSettings {
        public double waterWalkWash = 1.0;
        public double waterSwimWash = 1.0;
        public double cauldronWash = 1.0;
        public double lavaWash = 1.0;
        public double fireWash = 1.0;
        public double snowWash = 1.0;
        public double powderSnowWash = 1.0;
        public double dryJumpShake = 1.0;
        public double dirtyWaterIdleStain = 1.0;
        public double dirtyWaterWalkStain = 1.0;
        public double dirtyWaterSwimStain = 1.0;
        public double sprintDirt = 1.0;
        public double cleanWaterWalkDirt = 1.0;
        public double dryJumpDirt = 1.0;

        // 非有限值恢复默认倍率，各类动作分别限制上限
        public void sanitize() {
            waterWalkWash = limit(waterWalkWash, Const.MAX_WASH_STAIN, 1.0);
            waterSwimWash = limit(waterSwimWash, Const.MAX_WASH_STAIN, 1.0);
            cauldronWash = limit(cauldronWash, Const.MAX_WASH_STAIN, 1.0);
            lavaWash = limit(lavaWash, Const.MAX_WASH_STAIN, 1.0);
            fireWash = limit(fireWash, Const.MAX_WASH_STAIN, 1.0);
            snowWash = limit(snowWash, Const.MAX_WASH_STAIN, 1.0);
            powderSnowWash = limit(powderSnowWash, Const.MAX_WASH_STAIN, 1.0);
            dryJumpShake = limit(dryJumpShake, Const.MAX_SHAKE, 1.0);
            dirtyWaterIdleStain = limit(dirtyWaterIdleStain, Const.MAX_WASH_STAIN, 1.0);
            dirtyWaterWalkStain = limit(dirtyWaterWalkStain, Const.MAX_WASH_STAIN, 1.0);
            dirtyWaterSwimStain = limit(dirtyWaterSwimStain, Const.MAX_WASH_STAIN, 1.0);
            sprintDirt = limit(sprintDirt, Const.MAX_DIRT, 1.0);
            cleanWaterWalkDirt = limit(cleanWaterWalkDirt, Const.MAX_DIRT, 1.0);
            dryJumpDirt = limit(dryJumpDirt, Const.MAX_DIRT, 1.0);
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

    private transient long reloadRevision;
    private transient long nextEditSeq;
    public double dirtRateMultiplier = 1.0;
    public boolean armorCheck = true;
    public boolean showHudEffects = true;
    public boolean requireClientMod = false;
    private boolean replaceDefaultDimensions;
    private final transient Object ioLock = new Object();
    public BlockDefaults blockDefaults = new BlockDefaults();
    public Map<String, Double> blockTags = new LinkedHashMap<>();
    public Map<String, Double> blocks = new LinkedHashMap<>();
    public Map<String, DimensionClimate> dimensions = defaultDimensions();
    public ActionSettings actions = new ActionSettings();
    public RainSettings rain = new RainSettings();
    public String messageMode = MessageMode.FOLLOW_CLIENT;
    public String serverLocale = ServerI18n.Const.FALLBACK_LOCALE;
    public Set<String> dirtyWaterBiomes = new LinkedHashSet<>(Const.DEFAULT_DIRTY_BIOMES);

    private transient JsonObject committedValues;
    private transient JsonObject observedValues;
    private final transient Map<List<String>, Versioned> committedByField = new LinkedHashMap<>();
    private final transient Map<List<String>, Versioned> editorMirrors = new LinkedHashMap<>();
    private final transient PathVersions latestEdits = new PathVersions();
    private final transient PathVersions editorAppliedOnMain = new PathVersions();
    private final transient PathVersions diskAppliedSeq = new PathVersions();
    private transient CompletableFuture<Boolean> saveQueue = CompletableFuture.completedFuture(true);

    // 单个配置域的精确差异，空值表示删除
    private record Change(List<String> path, JsonElement before, JsonElement after) {}

    // 配置域最近一次成功提交或内存编辑的序号
    private record Versioned(Change change, long seq) {}

    // 用固定深度的前缀索引记录重叠配置域的最新序号
    static final class PathVersions {
        private final Map<List<String>, Long> exact = new HashMap<>();
        private final Map<List<String>, Long> subtree = new HashMap<>();

        // 同时推进精确路径与祖先子树的最大序号
        void record(List<String> path, long seq) {
            // 每个前缀保留其后代的最大序号，避免查询时扫描全部规则
            exact.merge(List.copyOf(path), seq, Math::max);
            for (int depth = 1; depth <= path.size(); depth++) {
                subtree.merge(List.copyOf(path.subList(0, depth)), seq, Math::max);
            }
        }

        // 合并本子树与祖先精确写入，查询次数只取决于路径深度
        long newest(List<String> path) {
            long seq = subtree.getOrDefault(path, 0L);

            for (int depth = 1; depth < path.size(); depth++) {
                // 祖先对象的替换同样覆盖当前叶子
                seq = Math.max(seq, exact.getOrDefault(path.subList(0, depth), 0L));
            }
            return seq;
        }

        // 冻结调用时刻的路径序号
        PathVersions copy() {
            PathVersions copy = new PathVersions();

            copy.exact.putAll(exact);
            copy.subtree.putAll(subtree);
            return copy;
        }

        // 重载后丢弃旧配置的全部版本索引
        void clear() {
            exact.clear();
            subtree.clear();
        }
    }

    // 加载并补齐旧配置，读取失败时保留磁盘原文件
    public static DirtyShoeConfig load(Path configDir, BiConsumer<String, Throwable> warning) {
        Path path = configDir.resolve(Const.FILE_NAME);
        DirtyShoeConfig rules;

        try {
            if (Files.exists(path)) return readConfig(path);
            rules = new DirtyShoeConfig();
            rules.save(configDir);
            return rules;
        } catch (IOException | RuntimeException ex) {
            warning.accept("Unable to read " + Const.FILE_NAME + "; using built-in surface rules", ex);
            return new DirtyShoeConfig();
        }
    }

    // 单次读取并严格解析原始配置文本
    private static JsoncDocument readDocument(Path path) throws IOException {
        JsoncDocument document = new JsoncDocument(Files.readString(path, StandardCharsets.UTF_8));

        validate(document.values(), GSON.toJsonTree(new DirtyShoeConfig()).getAsJsonObject(), "", 0);
        return document;
    }

    // 在反序列化前验证实际类型，禁止字符串和布尔隐式转换为数值
    private static void validate(JsonObject object, JsonObject schema, String parent, int depth) throws IOException {
        JsonElement expected;
        JsonElement value;

        for (var entry : object.entrySet()) {
            value = entry.getValue();
            expected = schema.get(entry.getKey());
            if (depth == 1 && (parent.equals("blocks") || parent.equals("blockTags"))) {
                if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) throw new IOException("Invalid factor type");
            } else if (depth == 1 && parent.equals("dimensions")) {
                if (!value.isJsonObject()) throw new IOException("Invalid dimension type");
                validate(value.getAsJsonObject(), GSON.toJsonTree(new DimensionClimate()).getAsJsonObject(), entry.getKey(), depth + 1);
            } else if (expected != null) {
                if (expected.isJsonObject()) {
                    if (!value.isJsonObject()) throw new IOException("Invalid object: " + entry.getKey());
                    validate(value.getAsJsonObject(), expected.getAsJsonObject(), entry.getKey(), depth + 1);
                } else if (expected.isJsonArray()) {
                    if (!value.isJsonArray()) throw new IOException("Invalid array: " + entry.getKey());
                    for (JsonElement item : value.getAsJsonArray()) {
                        if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) throw new IOException("Invalid biome type");
                    }
                } else if (!value.isJsonPrimitive()
                        || expected.getAsJsonPrimitive().isBoolean() && !value.getAsJsonPrimitive().isBoolean()
                        || expected.getAsJsonPrimitive().isNumber() && !value.getAsJsonPrimitive().isNumber()
                        || expected.getAsJsonPrimitive().isString() && !value.getAsJsonPrimitive().isString()) {
                    throw new IOException("Invalid field type: " + entry.getKey());
                }
            }
        }
    }

    // 标签规范键优先，迁移时移除同义旧键
    private static boolean normalizeTags(JsonObject original) {
        boolean changed = false;
        String normalized;
        JsonObject tags;

        if (!original.has("blockTags")) return false;
        tags = original.getAsJsonObject("blockTags");
        for (String key : List.copyOf(tags.keySet())) {
            normalized = normalizeTagKey(key);
            if (normalized.equals(key)) continue;
            if (!normalized.isEmpty() && !tags.has(normalized)) tags.add(normalized, tags.get(key));
            tags.remove(key);
            changed = true;
        }
        return changed;
    }

    // 校验配置并在原文上完成迁移和缺项补全
    private static DirtyShoeConfig readConfig(Path path) throws IOException {
        JsoncDocument document = readDocument(path);
        JsonObject original = document.values().deepCopy();
        DirtyShoeConfig rules;

        normalizeTags(original);
        rules = fromValues(original);
        fillMissing(original, rules.values());
        if (!original.equals(document.values())) {
            AtomicFiles.writeAtomic(path, document.update(original, DirtyShoeConfig::description).getBytes(StandardCharsets.UTF_8));
        }
        rules.committedValues = rules.values();
        rules.observedValues = rules.committedValues.deepCopy();
        return rules;
    }

    // 显式维度清单缺少内置项时保留用户删除语义
    private static DirtyShoeConfig fromValues(JsonObject values) throws IOException {
        DirtyShoeConfig rules = GSON.fromJson(values, DirtyShoeConfig.class);

        if (rules == null) throw new IOException("Empty configuration");
        if (values.has("dimensions") && values.get("dimensions").isJsonObject()
                && (!values.getAsJsonObject("dimensions").has("minecraft:the_nether")
                    || !values.getAsJsonObject("dimensions").has("minecraft:the_end"))) rules.replaceDefaultDimensions = true;
        rules.sanitize();
        return rules;
    }

    // 就地重读配置，仅在读取和迁移全部成功后提交内存
    public boolean reload(Path configDir, BiConsumer<String, Throwable> warning) {
        DirtyShoeConfig fresh;

        synchronized (ioLock) {
            try {
                fresh = readConfig(configDir.resolve(Const.FILE_NAME));
            } catch (IOException | RuntimeException ex) {
                warning.accept("Unable to reload " + Const.FILE_NAME, ex);
                return false;
            }
            synchronized (this) {
                apply(fresh);
                committedValues = fresh.committedValues.deepCopy();
                reloadRevision++;
                observedValues = committedValues.deepCopy();
                committedByField.clear();
                editorMirrors.clear();
                latestEdits.clear();
                editorAppliedOnMain.clear();
                diskAppliedSeq.clear();
            }
        }
        return true;
    }

    // 比较编辑前后的配置时不能触发就地校验
    String snapshotText() {
        return GSON.toJson(this);
    }

    // 通过配置序列化器深拷贝所有嵌套集合和参数
    DirtyShoeConfig copy() {
        DirtyShoeConfig copy = GSON.fromJson(GSON.toJsonTree(this), DirtyShoeConfig.class);

        copy.committedValues = committedValues == null ? null : committedValues.deepCopy();
        copy.reloadRevision = reloadRevision;
        return copy;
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
        this.actions = fresh.actions;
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
        result.put("minecraft:the_end", new DimensionClimate(0.0, 0.4));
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
            if (tags && !key.equals(entry.getKey()) && source.containsKey(key)) continue;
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
        if (actions == null) actions = new ActionSettings();
        actions.sanitize();
        if (!MessageMode.SERVER_ONLY.equals(messageMode)) messageMode = MessageMode.FOLLOW_CLIENT;
        serverLocale = ServerI18n.normalizeLocale(serverLocale);
        dirtyWaterBiomes = new LinkedHashSet<>(dirtyWaterBiomes == null ? Const.DEFAULT_DIRTY_BIOMES : dirtyWaterBiomes);
        dirtyWaterBiomes.removeIf(id -> id == null || id.isBlank());
        dirtRateMultiplier = limit(dirtRateMultiplier, SurfaceRules.Const.MAX_FACTOR, 1.0);
    }

    // 捕获内存配置，省略未启用的维度替换标志
    private JsonObject values() {
        JsonObject values = GSON.toJsonTree(this).getAsJsonObject();

        if (!replaceDefaultDimensions) values.remove("replaceDefaultDimensions");
        return values;
    }

    // 仅补齐缺失字段，保留未知字段和明确删除内置维度的语义
    private static boolean fillMissing(JsonObject target, JsonObject defaults) {
        return fillMissing(target, defaults, 0);
    }

    // 动态映射仅补缺失的根键，固定结构继续补齐子字段
    private static boolean fillMissing(JsonObject target, JsonObject defaults, int depth) {
        boolean changed = false;
        JsonElement existing;

        for (var entry : defaults.entrySet()) {
            existing = target.get(entry.getKey());
            if (existing == null) {
                target.add(entry.getKey(), depth > 0 ? entry.getValue().deepCopy() : switch (entry.getKey()) {
                    case "blocks", "blockTags" -> new JsonObject();
                    case "dimensions" -> GSON.toJsonTree(defaultDimensions());
                    case "dirtyWaterBiomes" -> GSON.toJsonTree(Const.DEFAULT_DIRTY_BIOMES);
                    default -> entry.getValue().deepCopy();
                });
                changed = true;
            } else if (existing.isJsonObject() && entry.getValue().isJsonObject()
                    && (depth > 0 || Set.of("blockDefaults", "rain", "actions").contains(entry.getKey()))) {
                changed |= fillMissing(existing.getAsJsonObject(), entry.getValue().getAsJsonObject(), depth + 1);
            }
        }
        return changed;
    }

    // 已校验的字符串数组转为有序集合
    private static Set<String> strings(JsonElement values) {
        Set<String> result = new LinkedHashSet<>();

        for (JsonElement value : values.getAsJsonArray()) result.add(value.getAsString());
        return result;
    }

    // 提供稳定顺序的配置说明，动态键按所属对象解释
    private static String[] description(String key, String parent, int depth) {
        if (depth == 1 && (parent.equals("blocks") || parent.equals("blockTags"))) return new String[]{"Custom dirt factor.", "自定义沾灰倍率。"};
        if (depth == 1 && parent.equals("dimensions")) return new String[]{"Dimension climate settings.", "此维度的常驻气候设置。"};
        return switch (key) {
            case "dirtRateMultiplier" -> new String[]{"Global dirt accumulation multiplier.", "全局沾灰速度倍率。"};
            case "armorCheck" -> new String[]{"Enable armor protection and dirt accumulation.", "启用护甲保护及护甲沾灰检测。"};
            case "showHudEffects" -> new String[]{"Show wet and dry status icons.", "显示潮湿与干燥状态图标。"};
            case "requireClientMod" -> new String[]{"Require the DirtyShoe client mod.", "要求玩家安装 DirtyShoe 客户端模组。"};
            case "replaceDefaultDimensions" -> new String[]{"Use only the explicitly listed dimension climates.", "仅使用明确列出的维度气候，允许删除内置维度。"};
            case "blockDefaults" -> new String[]{"Default dirt factors by block material.", "各类方块材质的默认沾灰倍率。"};
            case "blockTags" -> new String[]{"Block tag dirt factors; exact blocks take priority.", "方块标签沾灰倍率，精确方块配置优先。"};
            case "blocks" -> new String[]{"Exact block dirt factors.", "精确方块注册名对应的沾灰倍率。"};
            case "dimensions" -> new String[]{"Persistent dimension wet and dry intensity.", "维度常驻潮湿与干燥强度。"};
            case "wet" -> new String[]{"Persistent wet intensity.", "常驻潮湿强度。"};
            case "dry" -> new String[]{"Persistent dry intensity.", "常驻干燥强度。"};
            case "actions" -> new String[]{"Action multipliers relative to normal rates. Use 1.0 for normal and 0 to disable each action.", "动作倍率相对于基础速度或强度，1.0 为默认，0 关闭对应动作。"};
            case "waterWalkWash" -> new String[]{"Washing speed while walking in clean water.", "在清水中行走时的清洗速度。"};
            case "waterSwimWash" -> new String[]{"Washing speed while swimming in clean water.", "在清水中游泳时的清洗速度。"};
            case "cauldronWash" -> new String[]{"Washing speed while moving or jumping in a water cauldron.", "在装水炼药锅中移动或跳跃时的清洗速度。"};
            case "lavaWash" -> new String[]{"Washing speed while moving or swimming in lava.", "在岩浆中移动或游泳时的清洗速度。"};
            case "fireWash" -> new String[]{"Washing speed while moving through fire or a lit campfire.", "在火焰或点燃的营火中移动时的清洗速度。"};
            case "snowWash" -> new String[]{"Washing speed while moving through snow.", "在积雪中移动时的清洗速度。"};
            case "powderSnowWash" -> new String[]{"Washing speed while moving through powder snow.", "在细雪中移动时的清洗速度。"};
            case "dryJumpShake" -> new String[]{"Fraction of loose dust shaken off on landing after a dry jump.", "干燥跳跃落地时抖落浮尘的比例。"};
            case "dirtyWaterIdleStain" -> new String[]{"Staining over time while soaking in dirty water.", "浸泡在浑水中随时间增加的污渍量。"};
            case "dirtyWaterWalkStain" -> new String[]{"Extra staining while walking in dirty water.", "在浑水中行走时额外增加的污渍量。"};
            case "dirtyWaterSwimStain" -> new String[]{"Extra staining while swimming in dirty water.", "在浑水中游泳时额外增加的污渍量。"};
            case "sprintDirt" -> new String[]{"Ground dust picked up while sprinting.", "疾跑时的地面沾灰量。"};
            case "cleanWaterWalkDirt" -> new String[]{"Ground dust picked up while wading in clean water.", "浅涉清水时的地面沾灰量。"};
            case "dryJumpDirt" -> new String[]{"Ground dust picked up on dry landings, independent of shake-off.", "干燥跳跃落地时的地面沾灰量，与抖落独立。"};
            case "rain" -> new String[]{"Weather wet gain, decay, caps and extra dirt multipliers.", "降雨与雷暴每步潮湿增减、潮湿上限及额外沾灰倍率。"};
            case "rainWetGain" -> new String[]{"Wet gain per rain step.", "降雨每步潮湿增量。"};
            case "thunderWetGain" -> new String[]{"Wet gain per thunderstorm step.", "雷暴每步潮湿增量。"};
            case "rainWetCap" -> new String[]{"Rain wet intensity cap.", "降雨潮湿强度上限。"};
            case "thunderWetCap" -> new String[]{"Thunderstorm wet intensity cap.", "雷暴潮湿强度上限。"};
            case "rainWetDecay" -> new String[]{"Wet decay per step after rain.", "离开降雨后每步潮湿衰减量。"};
            case "rainDirtMultiplier" -> new String[]{"Extra dirt multiplier during rain.", "降雨额外沾灰倍率。"};
            case "thunderDirtMultiplier" -> new String[]{"Extra dirt multiplier during thunderstorms.", "雷暴额外沾灰倍率。"};
            case "messageMode" -> new String[]{"Use follow_client or server_only for message language.", "消息语言模式：follow_client 跟随玩家，server_only 固定服务器语言。"};
            case "serverLocale" -> new String[]{"Server message locale.", "服务器消息语言。"};
            case "dirtyWaterBiomes" -> new String[]{"Biomes where water adds dirt instead of washing it away.", "水体会增加脏污的浑水生物群系。"};
            default -> switch (parent) {
                case "blockDefaults" -> new String[]{"Dirt factor for " + key + ".", "此材质的沾灰倍率。"};
                case "blocks", "blockTags" -> new String[]{"Custom dirt factor.", "自定义沾灰倍率。"};
                case "dimensions" -> new String[]{"Dimension climate settings.", "此维度的常驻气候设置。"};
                default -> new String[]{"Custom configuration value.", "自定义配置值。"};
            };
        };
    }

    // 递归输出双语说明，各键顺序沿用配置模型与用户扩展顺序
    private static void appendObject(StringBuilder output, JsonObject object, int depth, String parent) {
        int index = 0;
        String indent = "  ".repeat(depth + 1);
        String[] description;

        output.append("{\n");
        for (var entry : object.entrySet()) {
            description = description(entry.getKey(), parent, depth);
            output.append(indent).append("// ").append(description[0]).append('\n');
            output.append(indent).append("// ").append(description[1]).append('\n');
            output.append(indent).append(GSON.toJson(entry.getKey())).append(": ");
            if (entry.getValue().isJsonObject()) {
                appendObject(output, entry.getValue().getAsJsonObject(), depth + 1, entry.getKey());
            } else {
                output.append(GSON.toJson(entry.getValue()).replace("\n", "\n" + indent));
            }
            if (++index < object.size()) output.append(',');
            output.append('\n');
        }
        output.append("  ".repeat(depth)).append('}');
    }

    // 编码完整 JSONC 并保留所有双语说明
    private static byte[] encode(JsonObject values) {
        StringBuilder output = new StringBuilder();

        appendObject(output, values, 0, "");
        return output.append('\n').toString().getBytes(StandardCharsets.UTF_8);
    }

    // 单次读取磁盘并在原文上应用本次三方合并结果
    private static JsonObject writeConfig(Path configDir, JsonObject current, List<Change> delta, boolean complete) throws IOException {
        Path path = configDir.resolve(Const.FILE_NAME);
        JsoncDocument document = Files.exists(path) ? readDocument(path) : null;
        JsonObject disk = document == null ? current.deepCopy() : document.values().deepCopy();

        if (complete) {
            normalizeTags(disk);
            if (document != null) fillMissing(disk, new DirtyShoeConfig().values());
        }
        applyChanges(disk, delta);
        if (delta.isEmpty() && document != null && disk.equals(document.values())) return disk;
        AtomicFiles.writeAtomic(path, document == null ? encode(disk)
            : document.update(disk, DirtyShoeConfig::description).getBytes(StandardCharsets.UTF_8));
        return disk;
    }

    // 捕获受控的编辑基线，修订号与快照始终来自同一时刻
    synchronized long revision() {
        return reloadRevision;
    }

    // 将对象差异拆分到稳定路径，动态键不会与根字段混淆
    private static List<Change> changes(JsonObject baseline, JsonObject target, List<String> parent) {
        Set<String> keys = new LinkedHashSet<>(baseline.keySet());
        Set<String> previous;
        Set<String> desired;
        List<Change> result = new ArrayList<>();
        List<String> path;
        JsonElement before;
        JsonElement after;

        keys.addAll(target.keySet());
        for (String key : keys) {
            before = baseline.get(key);
            after = target.get(key);
            if (Objects.equals(before, after)) continue;
            path = new ArrayList<>(parent);
            path.add(key);
            if (parent.isEmpty() && key.equals("dirtyWaterBiomes") && before instanceof JsonArray && after instanceof JsonArray) {
                previous = strings(before);
                desired = strings(after);
                for (String id : previous) if (!desired.contains(id)) {
                    result.add(new Change(List.of(key, id), new JsonPrimitive(id), null));
                }
                for (String id : desired) if (!previous.contains(id)) {
                    result.add(new Change(List.of(key, id), null, new JsonPrimitive(id)));
                }
            } else if (before != null && before.isJsonObject() && after != null && after.isJsonObject()) {
                result.addAll(changes(before.getAsJsonObject(), after.getAsJsonObject(), path));
            } else result.add(new Change(List.copyOf(path), before, after));
        }
        return result;
    }

    // 群系成员统一通过有序集合合并，缺项只补内置默认群系
    private static void applyChanges(JsonObject target, Collection<Change> changes) {
        JsonArray biomes;
        Set<String> members = null;

        for (Change change : changes) {
            if (change.path.size() != 2 || !"dirtyWaterBiomes".equals(change.path.get(0))) {
                setValue(target, change);
                continue;
            }
            if (members == null) {
                members = target.has("dirtyWaterBiomes") ? strings(target.get("dirtyWaterBiomes"))
                    : new LinkedHashSet<>(Const.DEFAULT_DIRTY_BIOMES);
            }
            if (change.after == null) members.remove(change.path.get(1));
            else members.add(change.path.get(1));
        }
        if (members != null) {
            biomes = new JsonArray();
            for (String member : members) biomes.add(member);
            target.add("dirtyWaterBiomes", biomes);
        }
    }

    // 设置单个对象路径，缺失父对象只在确有写入时创建
    private static void setValue(JsonObject target, Change change) {
        JsonObject object = target;
        String key;

        for (int index = 0; index < change.path.size() - 1; index++) {
            key = change.path.get(index);
            if (!object.has(key) || !object.get(key).isJsonObject()) {
                if (change.after == null) return;
                object.add(key, new JsonObject());
            }
            object = object.getAsJsonObject(key);
        }
        key = change.path.get(change.path.size() - 1);
        if (change.after == null) object.remove(key);
        else object.add(key, change.after.deepCopy());
    }

    // 提取对象叶子或群系成员，缺失路径表示删除
    private static JsonElement valueAt(JsonObject target, List<String> path, Set<String> biomes) {
        JsonElement value = target;

        if (path.size() == 2 && "dirtyWaterBiomes".equals(path.get(0))) {
            return biomes.contains(path.get(1)) ? new JsonPrimitive(path.get(1)) : null;
        }
        for (String key : path) {
            if (!(value instanceof JsonObject object)) return null;
            value = object.get(key);
        }
        return value;
    }

    // 入队时记录调用方真正改变的内存域，旧快照不再回写内存
    private void observe(JsonObject target, long seq) {
        if (observedValues == null) observedValues = committedValues == null ? new DirtyShoeConfig().values() : committedValues.deepCopy();
        for (Change change : changes(observedValues, target, List.of())) latestEdits.record(change.path, seq);
        observedValues = target.deepCopy();
    }

    // 仅串行磁盘任务，主线程回调不参与队列完成条件
    private CompletableFuture<Boolean> submit(Path directory, JsonObject target, JsonObject explicitBaseline,
            Map<List<String>, Versioned> mirror, long expectedRevision, long seq, boolean complete,
            boolean editor, Executor mainThread, BiConsumer<String, Throwable> warning,
            PathVersions fieldEditSeqs, boolean inline) {
        CompletableFuture<Boolean> io;
        Supplier<Boolean> write;

        write = () -> {
            JsonObject baseline;
            JsonObject effective;
            List<Change> delta;
            List<Versioned> fields;
            Set<String> baselineBiomes;
            Set<String> targetBiomes;
            Set<List<String>> included = new LinkedHashSet<>();

            synchronized (ioLock) {
                synchronized (this) {
                    if (reloadRevision != expectedRevision) return false;
                    baseline = explicitBaseline == null
                        ? committedValues == null ? new DirtyShoeConfig().values() : committedValues.deepCopy()
                        : explicitBaseline.deepCopy();
                    if (explicitBaseline == null) {
                        fields = new ArrayList<>(committedByField.values());
                        fields.addAll(mirror.values());
                        fields.sort(Comparator.comparingLong(Versioned::seq));
                        applyChanges(baseline, fields.stream().map(Versioned::change).toList());
                    }
                    delta = changes(baseline, target, List.of());
                    if (explicitBaseline == null) {
                        baselineBiomes = Set.of();
                        targetBiomes = Set.of();
                        if (fieldEditSeqs.exact.keySet().stream().anyMatch(path ->
                                path.size() == 2 && "dirtyWaterBiomes".equals(path.get(0)))) {
                            baselineBiomes = new HashSet<>();
                            targetBiomes = new HashSet<>();
                            for (JsonElement biome : baseline.getAsJsonArray("dirtyWaterBiomes")) baselineBiomes.add(biome.getAsString());
                            for (JsonElement biome : target.getAsJsonArray("dirtyWaterBiomes")) targetBiomes.add(biome.getAsString());
                        }
                        for (Change change : delta) included.add(change.path);
                        for (var entry : fieldEditSeqs.exact.entrySet()) {
                            if (entry.getValue() > diskAppliedSeq.newest(entry.getKey()) && included.add(entry.getKey())) {
                                delta.add(new Change(entry.getKey(), valueAt(baseline, entry.getKey(), baselineBiomes),
                                    valueAt(target, entry.getKey(), targetBiomes)));
                            }
                        }
                    }
                    delta.removeIf(change -> {
                        long edited = explicitBaseline == null ? fieldEditSeqs.exact.getOrDefault(change.path, seq) : seq;

                        return edited < diskAppliedSeq.newest(change.path);
                    });
                    effective = baseline.deepCopy();
                    applyChanges(effective, delta);
                }
                try {
                    writeConfig(directory, effective, delta, complete);
                    synchronized (this) {
                        for (Change change : delta) diskAppliedSeq.record(change.path, seq);
                        if (!editor) {
                            if (committedValues == null) committedValues = new DirtyShoeConfig().values();
                            applyChanges(committedValues, delta);
                            for (Change change : delta) committedByField.put(change.path, new Versioned(change, seq));
                        }
                    }
                    return true;
                } catch (IOException | RuntimeException ex) {
                    warning.accept("Cannot save " + Const.FILE_NAME, ex);
                    return false;
                }
            }
        };
        io = inline ? CompletableFuture.completedFuture(write.get())
            : saveQueue.handle((saved, failure) -> true).thenCompose(ignored -> AtomicFiles.runIoAsync(write));
        saveQueue = io;
        if (!editor) return io;
        return io.thenApplyAsync(saved -> {
            JsonObject current;
            List<Change> applied = new ArrayList<>();

            synchronized (this) {
                if (!saved || reloadRevision != expectedRevision) return false;
                current = values();
                if (observedValues == null) observedValues = current.deepCopy();
                for (Change change : changes(explicitBaseline, target, List.of())) {
                    if (latestEdits.newest(change.path) > seq || editorAppliedOnMain.newest(change.path) > seq) continue;
                    applied.add(change);
                }
                applyChanges(current, applied);
                try {
                    apply(fromValues(current));
                    for (Change change : applied) {
                        editorMirrors.put(change.path, new Versioned(change, seq));
                        editorAppliedOnMain.record(change.path, seq);
                    }
                    applyChanges(observedValues, applied);
                    return true;
                } catch (IOException | RuntimeException ex) {
                    warning.accept("Cannot apply " + Const.FILE_NAME, ex);
                    return false;
                }
            }
        }, mainThread);
    }

    // 冻结目标和已应用编辑器镜像，基线在轮到本次写盘时确定
    public synchronized CompletableFuture<Boolean> saveAsync(Path configDir, BiConsumer<String, Throwable> warning) {
        return prepareSave(configDir, warning, false);
    }

    // 同步重入与异步保存共用快照及提交逻辑
    private synchronized CompletableFuture<Boolean> prepareSave(Path configDir, BiConsumer<String, Throwable> warning, boolean inline) {
        long seq = ++nextEditSeq;
        JsonObject target;

        updateDimensions();
        sanitize();
        target = values();
        observe(target, seq);
        return submit(configDir, target, null, new LinkedHashMap<>(editorMirrors), reloadRevision, seq,
            true, false, Runnable::run, warning, latestEdits.copy(), inline);
    }

    // 同步保存只等待磁盘队列，调用线程无需处理编辑器回调
    public void save(Path configDir) throws IOException {
        CompletableFuture<Boolean> saved;

        if (AtomicFiles.isIoThread()) {
            // 重入时沿用重载的锁顺序，避免持有内存锁再等待文件锁
            synchronized (ioLock) {
                saved = prepareSave(configDir, (message, failure) -> {}, true);
            }
        } else saved = saveAsync(configDir, (message, failure) -> {});
        if (!saved.join()) throw new IOException("Cannot save " + Const.FILE_NAME);
    }

    // 编辑器差异独立落盘，成功后由主线程按序应用内存
    synchronized CompletableFuture<Boolean> saveDraft(Path directory, DirtyShoeConfig draft, DirtyShoeConfig baseline,
            long expectedRevision, Executor mainThread) {
        long seq = ++nextEditSeq;

        draft.updateDimensions();
        draft.sanitize();
        return submit(directory, draft.values(), baseline.values(), Map.of(), expectedRevision, seq,
            true, true, mainThread, (message, failure) -> {}, latestEdits.copy(), false);
    }

    // 局部保存只推进护甲域，磁盘上的外部字段不会进入基线
    public synchronized CompletableFuture<Boolean> saveArmorCheckAsync(Path configDir, boolean enabled, BiConsumer<String, Throwable> warning) {
        return prepareArmorSave(configDir, enabled, warning, false);
    }

    // 显式护甲保存即使与内存相同也推进版本
    private synchronized CompletableFuture<Boolean> prepareArmorSave(Path configDir, boolean enabled,
            BiConsumer<String, Throwable> warning, boolean inline) {
        long seq = ++nextEditSeq;
        JsonObject baseline = new JsonObject();
        JsonObject target = new JsonObject();

        armorCheck = enabled;
        observe(values(), seq);
        latestEdits.record(List.of("armorCheck"), seq);
        observedValues.addProperty("armorCheck", enabled);
        target.addProperty("armorCheck", enabled);
        baseline.addProperty("armorCheck", !enabled);
        return submit(configDir, target, baseline, Map.of(), reloadRevision, seq, false, false, Runnable::run, warning,
            latestEdits.copy(), inline);
    }

    // 局部同步保存保留原文件中所有无关配置和注释
    public void saveArmorCheck(Path configDir, boolean enabled) throws IOException {
        CompletableFuture<Boolean> saved;

        if (AtomicFiles.isIoThread()) {
            // 局部重入同样先取得文件锁，再冻结内存快照
            synchronized (ioLock) {
                saved = prepareArmorSave(configDir, enabled, (message, failure) -> {}, true);
            }
        } else saved = saveArmorCheckAsync(configDir, enabled, (message, failure) -> {});
        if (!saved.join()) throw new IOException("Cannot save armorCheck");
    }
}
