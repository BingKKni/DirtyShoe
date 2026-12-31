package io.github.bingkkni.dirtyshoe.core.storage;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.BlockDefaults;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.DimensionClimate;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.MessageMode;
import java.math.BigDecimal;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.DoubleConsumer;
import java.util.regex.Pattern;

// 独立的配置草稿，只有写盘成功后才替换运行时参数
public final class ConfigEditorModel {
    // 表单输入与快照比较规则
    private static final class Const {
        static final Pattern ID = Pattern.compile("[a-z0-9_.-]+:[a-z0-9_./-]+"); // 完整注册名
        static final Pattern NUMBER = Pattern.compile("[+-]?(?:[0-9]+(?:[.][0-9]*)?|[.][0-9]+)(?:[Ee][+-]?[0-9]+)?"); // 十进制数值

        private Const() {}
    }

    // 已注册方块及按游戏顺序排列的标签
    public record BlockEntry(String id, List<String> tags) {}

    // 目录中的有效倍率和独立覆盖状态
    public record BlockRow(String id, double factor, boolean overridden, boolean tag) {}

    // 数值字段与草稿写入操作
    public record Field(String key, double value, double max, DoubleConsumer write) {}

    private long expectedRevision;
    private final DirtyShoeConfig live;
    private DirtyShoeConfig draft;
    private DirtyShoeConfig savedBaseline;
    private String baseline;

    // 冻结打开界面时的配置
    public ConfigEditorModel(DirtyShoeConfig live) {
        this.live = live;
        synchronized (live) {
            draft = live.copy();
            savedBaseline = live.copy();
            expectedRevision = live.revision();
            baseline = draft.snapshotText();
        }
    }

    // 仅供表单编辑，保存时再次独立校验
    public DirtyShoeConfig draft() {
        return draft;
    }

    // 非有限输入也视为未保存修改
    public boolean isDirty() {
        try {
            return !baseline.equals(draft.snapshotText());
        } catch (IllegalArgumentException ex) {
            return true;
        }
    }

    // 重建全部配置域
    public void reset() {
        draft = new DirtyShoeConfig();
    }

    // 仅还原材质档位
    public void resetMaterials() {
        draft.blockDefaults = new BlockDefaults();
    }

    // 要求带命名空间的注册名
    public static boolean validId(String id) {
        return id != null && Const.ID.matcher(id).matches();
    }

    // 校验语言码并允许地区分隔符归一化
    public static boolean validLocale(String locale) {
        return locale != null && !locale.isBlank() && locale.length() <= ServerI18n.Const.MAX_LOCALE_LENGTH
            && locale.toLowerCase(Locale.ROOT).replace('-', '_').equals(ServerI18n.normalizeLocale(locale));
    }

    // 表单拒绝越界、非有限数和非十进制文本
    public static boolean number(String text, double max, DoubleConsumer write) {
        double value;
        BigDecimal decimal;

        if (text == null || text.startsWith("-") || !Const.NUMBER.matcher(text).matches()) return false;
        try {
            decimal = new BigDecimal(text);
        } catch (NumberFormatException ex) {
            return false;
        }
        // 转换前检查精确上界，转换后拒绝非零倍率下溢
        if (decimal.signum() < 0 || decimal.compareTo(BigDecimal.valueOf(max)) > 0) return false;
        // 将通过十进制范围校验的倍率转换为运行时精度
        value = decimal.doubleValue();
        if (!Double.isFinite(value) || decimal.signum() > 0 && value == 0.0) return false;
        write.accept(value == 0.0 ? 0.0 : value);
        return true;
    }

    // 添加完整群系名并拒绝重复项
    public boolean addBiome(String id) {
        return validId(id) && draft.dirtyWaterBiomes.add(id);
    }

    // 用当前世界的注册名预填独立表单，避免单击时覆盖已有强度
    public DimensionClimate currentDimension(String id) {
        DimensionClimate climate;

        if (!validId(id)) throw new IllegalArgumentException("Invalid dimension ID");
        climate = draft.dimensionClimate(id);
        return new DimensionClimate(climate.wet, climate.dry);
    }

    // 手动输入与当前世界使用同一注册名校验
    public boolean putDimension(String id, double wet, double dry) {
        if (!validId(id) || !Double.isFinite(wet) || !Double.isFinite(dry)) return false;
        draft.dimensions.put(id, new DimensionClimate(wet, dry));
        draft.updateDimensions();
        return true;
    }

    // 删除内置规则也应在重载后生效
    public void removeDimension(String id) {
        draft.dimensions.remove(id);
        draft.updateDimensions();
    }

    // 按标记区分标签与单方块，统一保存井号
    public boolean putRule(String id, boolean tag, double factor) {
        String key = tag ? DirtyShoeConfig.normalizeTagKey(id) : id;

        if (!Double.isFinite(factor) || !validId(tag && !key.isEmpty() ? key.substring(1) : key)) return false;
        (tag ? draft.blockTags : draft.blocks).put(key, SurfaceRules.clampFactor(factor));
        return true;
    }

    // 撤销独立规则以恢复继承倍率
    public void removeRule(BlockRow row) {
        (row.tag() ? draft.blockTags : draft.blocks).remove(row.id());
    }

    // 复用物理结算的标签顺序和材质优先级
    public List<BlockRow> search(Iterable<BlockEntry> registry, String query, boolean onlyOverrides) {
        boolean overridden;
        String filter = query.strip().toLowerCase(Locale.ROOT);
        List<BlockRow> result = new ArrayList<>();

        for (BlockEntry block : registry) {
            overridden = draft.blocks.containsKey(block.id());
            if ((!onlyOverrides || overridden) && block.id().contains(filter)) {
                result.add(new BlockRow(block.id(), draft.blockFactor(block.id(), block.tags()), overridden, false));
            }
        }
        return result;
    }

    // 按界面顺序绑定各动作的倍率与校验上限
    public List<Field> actions() {
        var actions = draft.actions;

        return List.of(
            new Field("water_walk_wash", actions.waterWalkWash, DirtyShoeConfig.Const.MAX_WASH_STAIN, value -> actions.waterWalkWash = value),
            new Field("water_swim_wash", actions.waterSwimWash, DirtyShoeConfig.Const.MAX_WASH_STAIN, value -> actions.waterSwimWash = value),
            new Field("cauldron_wash", actions.cauldronWash, DirtyShoeConfig.Const.MAX_WASH_STAIN, value -> actions.cauldronWash = value),
            new Field("lava_wash", actions.lavaWash, DirtyShoeConfig.Const.MAX_WASH_STAIN, value -> actions.lavaWash = value),
            new Field("fire_wash", actions.fireWash, DirtyShoeConfig.Const.MAX_WASH_STAIN, value -> actions.fireWash = value),
            new Field("snow_wash", actions.snowWash, DirtyShoeConfig.Const.MAX_WASH_STAIN, value -> actions.snowWash = value),
            new Field("powder_snow_wash", actions.powderSnowWash, DirtyShoeConfig.Const.MAX_WASH_STAIN, value -> actions.powderSnowWash = value),
            new Field("dry_jump_shake", actions.dryJumpShake, DirtyShoeConfig.Const.MAX_SHAKE, value -> actions.dryJumpShake = value),
            new Field("dirty_water_idle_stain", actions.dirtyWaterIdleStain, DirtyShoeConfig.Const.MAX_WASH_STAIN, value -> actions.dirtyWaterIdleStain = value),
            new Field("dirty_water_walk_stain", actions.dirtyWaterWalkStain, DirtyShoeConfig.Const.MAX_WASH_STAIN, value -> actions.dirtyWaterWalkStain = value),
            new Field("dirty_water_swim_stain", actions.dirtyWaterSwimStain, DirtyShoeConfig.Const.MAX_WASH_STAIN, value -> actions.dirtyWaterSwimStain = value),
            new Field("sprint_dirt", actions.sprintDirt, DirtyShoeConfig.Const.MAX_DIRT, value -> actions.sprintDirt = value),
            new Field("clean_water_walk_dirt", actions.cleanWaterWalkDirt, DirtyShoeConfig.Const.MAX_DIRT, value -> actions.cleanWaterWalkDirt = value),
            new Field("dry_jump_dirt", actions.dryJumpDirt, DirtyShoeConfig.Const.MAX_DIRT, value -> actions.dryJumpDirt = value)
        );
    }

    // 降雨参数采用与配置读写相同的上限
    public List<Field> rain() {
        var rain = draft.rain;

        return List.of(
            new Field("rain_wet_gain", rain.rainWetGain, Climate.Const.MAX_WET, value -> rain.rainWetGain = value),
            new Field("thunder_wet_gain", rain.thunderWetGain, Climate.Const.MAX_WET, value -> rain.thunderWetGain = value),
            new Field("rain_wet_cap", rain.rainWetCap, Climate.Const.MAX_WET, value -> rain.rainWetCap = value),
            new Field("thunder_wet_cap", rain.thunderWetCap, Climate.Const.MAX_WET, value -> rain.thunderWetCap = value),
            new Field("rain_wet_decay", rain.rainWetDecay, Climate.Const.MAX_WET, value -> rain.rainWetDecay = value),
            new Field("rain_dirt_multiplier", rain.rainDirtMultiplier, SurfaceRules.Const.MAX_FACTOR, value -> rain.rainDirtMultiplier = value),
            new Field("thunder_dirt_multiplier", rain.thunderDirtMultiplier, SurfaceRules.Const.MAX_FACTOR, value -> rain.thunderDirtMultiplier = value)
        );
    }

    // 绑定全部材质档位
    public List<Field> materials() {
        BlockDefaults defaults = draft.blockDefaults;

        return List.of(
            new Field("default_factor", defaults.defaultFactor, SurfaceRules.Const.MAX_FACTOR, value -> defaults.defaultFactor = value),
            new Field("glass_ice", defaults.glassIce, SurfaceRules.Const.MAX_FACTOR, value -> defaults.glassIce = value),
            new Field("ice_brick", defaults.iceBrick, SurfaceRules.Const.MAX_FACTOR, value -> defaults.iceBrick = value),
            new Field("glazed", defaults.glazed, SurfaceRules.Const.MAX_FACTOR, value -> defaults.glazed = value),
            new Field("snow", defaults.snow, SurfaceRules.Const.MAX_FACTOR, value -> defaults.snow = value),
            new Field("carpet", defaults.carpet, SurfaceRules.Const.MAX_FACTOR, value -> defaults.carpet = value),
            new Field("smooth", defaults.smooth, SurfaceRules.Const.MAX_FACTOR, value -> defaults.smooth = value),
            new Field("cut", defaults.cut, SurfaceRules.Const.MAX_FACTOR, value -> defaults.cut = value),
            new Field("rough", defaults.rough, SurfaceRules.Const.MAX_FACTOR, value -> defaults.rough = value),
            new Field("gravel", defaults.gravel, SurfaceRules.Const.MAX_FACTOR, value -> defaults.gravel = value),
            new Field("sand", defaults.sand, SurfaceRules.Const.MAX_FACTOR, value -> defaults.sand = value),
            new Field("soil", defaults.soil, SurfaceRules.Const.MAX_FACTOR, value -> defaults.soil = value),
            new Field("mud", defaults.mud, SurfaceRules.Const.MAX_FACTOR, value -> defaults.mud = value)
        );
    }

    // 保存前检查结构与键名，有限数值由配置统一钳制
    public boolean valid() {
        if (draft.actions == null || draft.rain == null || draft.blockDefaults == null || draft.blocks == null || draft.blockTags == null
                || draft.dimensions == null || draft.dirtyWaterBiomes == null || !validLocale(draft.serverLocale)
                || !(MessageMode.SERVER_ONLY.equals(draft.messageMode) || MessageMode.FOLLOW_CLIENT.equals(draft.messageMode))
                || !Double.isFinite(draft.dirtRateMultiplier)) return false;
        for (Field field : actions()) if (!Double.isFinite(field.value()) || field.value() < 0 || field.value() > field.max()) return false;
        for (Field field : rain()) if (!Double.isFinite(field.value())) return false;
        for (Field field : materials()) if (!Double.isFinite(field.value())) return false;
        for (String id : draft.dirtyWaterBiomes) if (!validId(id)) return false;
        for (var entry : draft.dimensions.entrySet()) {
            if (!validId(entry.getKey()) || entry.getValue() == null
                    || !Double.isFinite(entry.getValue().wet) || !Double.isFinite(entry.getValue().dry)) return false;
        }
        for (var entry : draft.blocks.entrySet()) {
            if (!validId(entry.getKey()) || entry.getValue() == null || !Double.isFinite(entry.getValue())) return false;
        }
        for (var entry : draft.blockTags.entrySet()) {
            if (entry.getKey() == null || !entry.getKey().startsWith("#") || !validId(entry.getKey().substring(1))
                    || entry.getValue() == null || !Double.isFinite(entry.getValue())) return false;
        }
        return true;
    }

    // 使用打开界面时捕获的修订号和基线，保存成功后刷新独立草稿
    public CompletableFuture<Boolean> save(Path directory, Executor mainThread) {
        DirtyShoeConfig snapshot;

        if (!valid()) return CompletableFuture.completedFuture(false);
        snapshot = draft.copy();
        return live.saveDraft(directory, snapshot, savedBaseline, expectedRevision, mainThread).thenApplyAsync(saved -> {
            if (saved) {
                synchronized (live) {
                    draft = live.copy();
                    savedBaseline = live.copy();
                    expectedRevision = live.revision();
                    baseline = draft.snapshotText();
                }
            }
            return saved;
        }, mainThread);
    }
}
