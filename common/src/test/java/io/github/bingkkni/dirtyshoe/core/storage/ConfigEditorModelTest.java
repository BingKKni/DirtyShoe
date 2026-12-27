package io.github.bingkkni.dirtyshoe.core.storage;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.storage.ConfigEditorModel.BlockEntry;
import io.github.bingkkni.dirtyshoe.core.storage.ConfigEditorModel.BlockRow;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.MessageMode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 确保表单校验、物理优先级和磁盘配置一致
class ConfigEditorModelTest {
    @TempDir
    Path dir;
    private final DirtyShoeConfig live = new DirtyShoeConfig();
    private final ConfigEditorModel editor = new ConfigEditorModel(live);

    // 嵌套对象与集合都不能污染原配置
    @Test
    void independentDraft() {
        assertFalse(editor.isDirty());
        editor.draft().dimensionClimate("minecraft:the_end").dry = 0;
        assertEquals(0.6, live.dimensionClimate("minecraft:the_end").dry);
        assertTrue(editor.addBiome("mod:deep/bog"));
        assertFalse(editor.addBiome("mod:deep/bog"));
        assertFalse(editor.addBiome("bad biome"));
        assertFalse(live.dirtyWaterBiomes.contains("mod:deep/bog"));
        assertTrue(editor.isDirty());
        editor.reset();
        assertFalse(editor.isDirty());
    }

    // 表单拒绝不完整和越界文本，禁止无效草稿写盘
    @Test
    void validation() {
        for (String invalid : List.of("", "-", "1e999", "NaN", "0x2p0", "1f", "-1", "11")) {
            assertFalse(ConfigEditorModel.number(invalid, SurfaceRules.Const.MAX_FACTOR, v -> { throw new AssertionError(); }));
        }
        assertTrue(ConfigEditorModel.number("2.5", SurfaceRules.Const.MAX_FACTOR, v -> editor.draft().dirtRateMultiplier = v));
        assertEquals(2.5, editor.draft().dirtRateMultiplier);
        assertFalse(ConfigEditorModel.validLocale("../en_us"));
        assertFalse(editor.putRule("##mod:path", true, 1));
        assertFalse(editor.putRule("mod:Stone", false, 1));
        assertFalse(editor.putDimension(":empty", 1, 0));
        assertFalse(editor.putDimension("mod:sky", 1, Double.NaN));
        editor.draft().messageMode = "invalid";
        assertFalse(editor.valid());
        editor.reset();
        editor.draft().rain.rainWetGain = Double.NaN;
        assertFalse(editor.save(dir, Runnable::run).join());
        assertFalse(Files.exists(dir.resolve(DirtyShoeConfig.Const.FILE_NAME)));
    }

    // 单方块覆盖优先，移除后恢复标签倍率
    @Test
    void registry() {
        List<BlockEntry> entries = List.of(new BlockEntry("minecraft:stone", List.of()),
            new BlockEntry("testmod:slate", List.of("testmod:stone")));

        assertTrue(editor.putRule("testmod:stone", true, 2));
        assertEquals(2.0, editor.draft().blockTags.get("#testmod:stone"));
        assertTrue(editor.putRule("testmod:slate", false, 4));
        assertEquals(List.of(new BlockRow("testmod:slate", 4, true, false)), editor.search(entries, " TESTMOD ", false));
        assertEquals(1, editor.search(entries, "", true).size());
        editor.removeRule(editor.search(entries, "", true).get(0));
        assertTrue(editor.search(entries, "", true).isEmpty());
        assertEquals(2, editor.search(entries, "slate", false).get(0).factor());
    }

    // 错表中的同名键不能覆盖标签，未规范化的草稿也能按来源分别删除
    @Test
    void mixedRules() throws IOException {
        String id = "#mod:soil";

        Files.writeString(dir.resolve(DirtyShoeConfig.Const.FILE_NAME),
            "{\"blocks\":{\"#mod:soil\":9},\"blockTags\":{\"mod:soil\":2}}");
        assertTrue(live.reload(dir, (message, error) -> { throw new AssertionError(error); }));
        assertTrue(live.blocks.isEmpty());
        assertEquals(2, live.blockTags.get(id));
        assertFalse(editor.putRule(id, false, 9));
        assertTrue(editor.putRule(id, true, 2));
        editor.draft().blocks.put(id, 9.0);
        assertFalse(editor.valid());
        editor.removeRule(new BlockRow(id, 9, true, false));
        assertEquals(2, editor.draft().blockTags.get(id));
        assertTrue(editor.save(dir, Runnable::run).join());
        editor.removeRule(new BlockRow(id, 2, true, true));
        assertTrue(editor.draft().blockTags.isEmpty());
    }

    // 当前维度快捷填充不能提前添加条目或覆盖现有规则
    @Test
    void currentDimension() {
        var climate = editor.currentDimension("minecraft:the_nether");

        climate.dry = 0;
        assertEquals(0.65, editor.draft().dimensionClimate("minecraft:the_nether").dry);
        assertEquals(0, editor.currentDimension("mod:forest").wet);
        assertFalse(editor.isDirty());
    }

    // 所有档位都能独立写入并单独重置
    @Test
    void fields() {
        assertEquals(13, editor.materials().size());
        assertEquals(7, editor.rain().size());
        editor.materials().forEach(field -> field.write().accept(7));
        editor.rain().forEach(field -> field.write().accept(0.123));
        assertTrue(editor.materials().stream().allMatch(field -> field.value() == 7));
        editor.resetMaterials();
        assertEquals(live.blockDefaults.mud, editor.draft().blockDefaults.mud);
        assertTrue(editor.rain().stream().allMatch(field -> field.value() == 0.123));
        assertNotEquals(0.123, live.rain.rainWetGain);
    }

    // 集成服重读同一文件时必须保留删除操作与规范化后的值
    @Test
    void roundTrip() {
        DirtyShoeConfig loaded = new DirtyShoeConfig();
        DirtyShoeConfig draft = editor.draft();

        draft.armorCheck = false;
        draft.showHudEffects = false;
        draft.requireClientMod = true;
        draft.serverLocale = "ZH-CN";
        draft.messageMode = MessageMode.SERVER_ONLY;
        draft.dirtRateMultiplier = -1;
        draft.rain.thunderWetCap = Double.MAX_VALUE;
        editor.removeDimension("minecraft:the_end");
        editor.putDimension("twilightforest:twilight_forest", 1, 3);
        editor.putRule("#mod:soil", true, Double.MAX_VALUE);
        assertTrue(editor.save(dir, Runnable::run).join());
        assertFalse(editor.isDirty());
        assertFalse(live.showHudEffects);
        assertFalse(live.armorCheck);
        assertTrue(live.requireClientMod);
        assertTrue(loaded.reload(dir, (message, error) -> { throw new AssertionError(error); }));
        assertFalse(loaded.dimensions.containsKey("minecraft:the_end"));
        assertEquals(1, loaded.dimensionClimate("twilightforest:twilight_forest").dry);
        assertEquals(Climate.Const.MAX_WET, loaded.rain.thunderWetCap);
        assertEquals(SurfaceRules.Const.MAX_FACTOR, loaded.blockTags.get("#mod:soil"));
        assertEquals(0, loaded.dirtRateMultiplier);
        assertEquals("zh_cn", loaded.serverLocale);
        assertEquals(MessageMode.SERVER_ONLY, loaded.messageMode);
        editor.removeDimension("twilightforest:twilight_forest");
        assertTrue(live.dimensions.containsKey("twilightforest:twilight_forest"));
    }

    // 写入失败不能提前发布内存修改
    @Test
    void failedSave() throws IOException {
        editor.draft().armorCheck = false;
        assertFalse(editor.save(Files.createFile(dir.resolve("file")), Runnable::run).join());
        assertTrue(live.armorCheck);
        assertTrue(editor.isDirty());
    }
}
