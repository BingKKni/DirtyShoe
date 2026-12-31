package io.github.bingkkni.dirtyshoe.core.storage;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.storage.ConfigEditorModel.BlockEntry;
import io.github.bingkkni.dirtyshoe.core.storage.ConfigEditorModel.BlockRow;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.DimensionClimate;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.MessageMode;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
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

    // 各语言的动作提示必须使用编辑器可解析的默认小数格式
    @Test
    void actionHints() throws Exception {
        Path directory = Path.of(getClass().getResource(ServerI18n.Const.LANG_PREFIX).toURI());
        JsonObject translations;

        try (var files = Files.newDirectoryStream(directory, "*.json")) {
            for (Path file : files) {
                translations = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
                for (var field : editor.actions()) {
                    assertFalse(translations.get("dirtyshoe.config.tip." + field.key()).getAsString().contains("1,0"), file.toString());
                }
            }
        }
    }

    // 旧配置补齐动作并按字段合并外部修改，保留自定义注释
    @Test
    void actionsMigrateAndMerge() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        ConfigEditorModel draft;
        String migrated;
        String result;

        Files.writeString(path, "{\n  // 保留此处\n  \"actions\": {\"sprintDirt\": 2.0}\n}");
        assertTrue(live.reload(dir, (message, error) -> { throw new AssertionError(error); }));
        migrated = Files.readString(path);
        assertTrue(migrated.contains("// Washing speed while walking in clean water."));
        assertTrue(migrated.contains("// 在清水中行走时的清洗速度。"));
        draft = new ConfigEditorModel(live);
        assertEquals(14, draft.actions().size());
        assertEquals(2.0, draft.draft().actions.sprintDirt);
        draft.draft().actions.dryJumpShake = 200;
        Files.writeString(path, migrated.replace("\"sprintDirt\": 2.0", "\"sprintDirt\": 3.0"));
        assertTrue(draft.save(dir, Runnable::run).join());
        result = Files.readString(path);
        assertTrue(result.contains("// 保留此处"));
        assertTrue(result.contains("// 在清水中行走时的清洗速度。"));
        assertTrue(live.reload(dir, (message, error) -> { throw new AssertionError(error); }));
        assertEquals(3.0, live.actions.sprintDirt);
        assertEquals(200, live.actions.dryJumpShake);
        Files.writeString(path, "{\"actions\":{\"lavaWash\":\"2\"}}");
        assertFalse(live.reload(dir, (message, error) -> {}));
        assertEquals(3.0, live.actions.sprintDirt);
    }

    // 逐项校验倍率默认值、非法输入与归一化边界
    @Test
    void actionBounds() {
        for (var field : editor.actions()) {
            assertEquals(1.0, field.value());
            field.write().accept(Double.NaN);
            assertFalse(editor.valid());
            editor.draft().sanitize();
            assertTrue(editor.valid());
            // 构造超过当前字段上限的倍率
            field.write().accept(field.max() + 1);
            assertFalse(editor.valid());
            editor.draft().sanitize();
            assertEquals(field.max(), editor.actions().stream().filter(item -> item.key().equals(field.key())).findFirst().orElseThrow().value());
            field.write().accept(-1);
            editor.draft().sanitize();
            assertEquals(0, editor.actions().stream().filter(item -> item.key().equals(field.key())).findFirst().orElseThrow().value());
        }
    }

    // 缺失默认节时编辑器增删改保留默认子字段并跨完整保存保持一致
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void editorChangesPreserveMissingSectionDefaults(boolean reload) throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        Gson gson = new Gson();
        JsonObject expectedValues;
        JsonObject diskValues;
        ConfigEditorModel pending;
        DirtyShoeConfig config;
        DirtyShoeConfig expected;
        DirtyShoeConfig loaded;
        List<Consumer<DirtyShoeConfig>> edits = List.of(
            value -> value.dimensions.put("mod:sky", new DimensionClimate(0.25, 0.5)),
            value -> value.dimensions.remove("minecraft:the_end"),
            value -> value.dimensions.get("minecraft:the_nether").wet = 0.75,
            value -> value.dimensions.clear(),
            value -> value.blockDefaults.mud = 2.0,
            value -> value.actions.sprintDirt = 0.0,
            value -> value.rain.rainWetCap = 2.0
        );

        for (Consumer<DirtyShoeConfig> edit : edits) {
            Files.writeString(path, "{}");
            config = new DirtyShoeConfig();
            if (reload) assertTrue(config.reload(dir, (message, failure) -> { throw new AssertionError(failure); }));
            else config = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
            expected = new DirtyShoeConfig();
            edit.accept(expected);
            pending = new ConfigEditorModel(config);
            edit.accept(pending.draft());
            Files.writeString(path, "{\"armorCheck\":true}");
            assertTrue(pending.save(dir, Runnable::run).join());
            for (boolean closeHud : List.of(false, true)) {
                if (closeHud) {
                    config.showHudEffects = false;
                    expected.showHudEffects = false;
                    assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
                }
                expectedValues = gson.toJsonTree(expected).getAsJsonObject();
                expectedValues.remove("replaceDefaultDimensions");
                if (!expected.dimensions.keySet().containsAll(Set.of("minecraft:the_nether", "minecraft:the_end"))) {
                    expectedValues.addProperty("replaceDefaultDimensions", true);
                }
                diskValues = JsonParser.parseString(Files.readString(path)).getAsJsonObject();
                assertEquals(expectedValues, diskValues);
                loaded = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
                assertEquals(gson.toJsonTree(config), gson.toJsonTree(loaded));
                assertEquals(diskValues, JsonParser.parseString(Files.readString(path)));
            }
        }
    }

    // 加载或重载后的编辑器提交不会被后续保存误认成主动修改
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void editorCommitPreservesLaterExternalChanges(int initialization) throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        ConfigEditorModel pending;
        DirtyShoeConfig config = initializeEditorConfig(initialization);
        DirtyShoeConfig disk;

        pending = new ConfigEditorModel(config);
        pending.draft().dirtRateMultiplier = 4;
        pending.draft().blocks.put("mod:new", 3.0);
        assertTrue(pending.addBiome("mod:new"));
        assertTrue(pending.save(dir, Runnable::run).join());
        Files.writeString(path, "{\"dirtRateMultiplier\":6,\"blocks\":{\"mod:external\":7},"
            + "\"dirtyWaterBiomes\":[\"minecraft:swamp\",\"minecraft:mangrove_swamp\",\"mod:external\"]}");
        config.showHudEffects = false;
        assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(6, disk.dirtRateMultiplier);
        assertEquals(Map.of("mod:external", 7.0), disk.blocks);
        assertEquals(Set.of("minecraft:swamp", "minecraft:mangrove_swamp", "mod:external"), disk.dirtyWaterBiomes);
        assertFalse(disk.showHudEffects);
    }

    // 后续编辑器回调滞留期间关闭提示不会阻止新倍率最终写回内存
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    @Timeout(10)
    void initializedEditorCommitAllowsNewerDelayedCallback(int initialization) throws Exception {
        List<Runnable> callbacks = new ArrayList<>();
        ConfigEditorModel pending;
        DirtyShoeConfig config = initializeEditorConfig(initialization);
        DirtyShoeConfig disk;
        CompletableFuture<Boolean> edited;

        pending = new ConfigEditorModel(config);
        pending.draft().dirtRateMultiplier = 4;
        pending.draft().blocks.put("mod:new", 3.0);
        assertTrue(pending.addBiome("mod:new"));
        assertTrue(pending.save(dir, Runnable::run).join());
        pending = new ConfigEditorModel(config);
        pending.draft().dirtRateMultiplier = 5;
        edited = pending.save(dir, callbacks::add);
        AtomicFiles.runIoAsync(() -> null).get(5, TimeUnit.SECONDS);
        assertFalse(edited.isDone());
        assertEquals(4, config.dirtRateMultiplier);
        assertEquals(1, callbacks.size());
        config.showHudEffects = false;
        assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        while (!callbacks.isEmpty()) callbacks.remove(0).run();
        assertTrue(edited.get(5, TimeUnit.SECONDS));
        assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(5, config.dirtRateMultiplier);
        assertEquals(5, disk.dirtRateMultiplier);
        assertEquals(config.blocks, disk.blocks);
        assertEquals(config.dirtyWaterBiomes, disk.dirtyWaterBiomes);
        assertFalse(config.showHudEffects);
        assertFalse(disk.showHudEffects);
    }

    // 从已有文件分别构造加载、重载与尚无观察快照的编辑器模型
    private DirtyShoeConfig initializeEditorConfig(int initialization) throws IOException {
        Files.writeString(dir.resolve(DirtyShoeConfig.Const.FILE_NAME), "{\"armorCheck\":true}");
        return switch (initialization) {
            case 0 -> DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
            case 1 -> {
                assertTrue(live.reload(dir, (message, failure) -> { throw new AssertionError(failure); }));
                yield live;
            }
            default -> live;
        };
    }

    // 编辑器对缺失群系列表的成员增删先补内置项且不恢复历史动态规则
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void editorBiomeChangesSeedMissingDiskDefaults(boolean remove) throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        Set<String> expected = remove ? Set.of("minecraft:mangrove_swamp")
            : Set.of("minecraft:swamp", "minecraft:mangrove_swamp", "mod:c");
        ConfigEditorModel pending;
        DirtyShoeConfig disk;

        live.blocks.put("mod:historical", 3.0);
        live.dirtyWaterBiomes.add("mod:historical");
        live.save(dir);
        pending = new ConfigEditorModel(live);
        if (remove) assertTrue(pending.draft().dirtyWaterBiomes.remove("minecraft:swamp"));
        else assertTrue(pending.addBiome("mod:c"));
        Files.writeString(path, "{\"armorCheck\":true}");
        assertTrue(pending.save(dir, Runnable::run).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(expected, disk.dirtyWaterBiomes);
        assertTrue(disk.blocks.isEmpty());
        live.showHudEffects = false;
        assertTrue(live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(expected, disk.dirtyWaterBiomes);
        assertTrue(disk.blocks.isEmpty());
        assertFalse(disk.showHudEffects);
    }

    // 大批量编辑器群系新增、提示保存与删除均受线性处理时间约束
    @ParameterizedTest
    @ValueSource(ints = {8000, 32000})
    @Timeout(12)
    void bulkEditorBiomesRemainLinear(int count) throws IOException {
        ConfigEditorModel pending;
        DirtyShoeConfig disk;

        live.save(dir);
        pending = new ConfigEditorModel(live);
        for (int index = 0; index < count; index++) assertTrue(pending.addBiome("mod:biome_" + index));
        assertTrue(pending.save(dir, Runnable::run).join());
        // 目标数量由本次新增成员与保留的内置成员共同组成
        assertEquals(count + DirtyShoeConfig.Const.DEFAULT_DIRTY_BIOMES.size(), live.dirtyWaterBiomes.size());
        live.showHudEffects = false;
        assertTrue(live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(live.dirtyWaterBiomes, disk.dirtyWaterBiomes);
        assertFalse(disk.showHudEffects);
        pending = new ConfigEditorModel(live);
        for (int index = 0; index < count; index++) assertTrue(pending.draft().dirtyWaterBiomes.remove("mod:biome_" + index));
        assertTrue(pending.save(dir, Runnable::run).join());
        assertTrue(live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(Set.copyOf(DirtyShoeConfig.Const.DEFAULT_DIRTY_BIOMES), live.dirtyWaterBiomes);
        assertEquals(live.dirtyWaterBiomes, disk.dirtyWaterBiomes);
    }

    // 动态键增删只影响目标叶子，随后完整保存仍保留兄弟规则与维度删除
    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2, 3})
    void dynamicLeafChangesSurviveHudSave(int operation) throws IOException {
        ConfigEditorModel pending;
        DirtyShoeConfig disk;

        live.showHudEffects = true;
        live.blocks.clear();
        live.blocks.putAll(Map.of("mod:a", 2.0, "mod:b", 3.0));
        live.blockTags.clear();
        live.blockTags.putAll(Map.of("#mod:a", 2.0, "#mod:b", 3.0));
        live.dimensions.put("mod:existing", new DimensionClimate(0.5, 0.25));
        live.save(dir);
        pending = new ConfigEditorModel(live);
        switch (operation) {
            case 0 -> {
                assertTrue(pending.putRule("mod:c", false, 4));
                assertTrue(pending.putRule("mod:c", true, 4));
            }
            case 1 -> {
                pending.draft().blocks.remove("mod:a");
                pending.draft().blockTags.remove("#mod:a");
            }
            case 2 -> pending.removeDimension("minecraft:the_end");
            case 3 -> {
                assertTrue(pending.putDimension("mod:custom", 0.5, 0.25));
                pending.draft().dimensions.get("mod:existing").wet = 0.75;
            }
            default -> throw new AssertionError(operation);
        }
        assertTrue(pending.save(dir, Runnable::run).join());
        live.showHudEffects = false;
        assertTrue(live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        for (DirtyShoeConfig config : List.of(live, disk)) {
            assertEquals(3, config.blocks.get("mod:b"));
            assertEquals(3, config.blockTags.get("#mod:b"));
            assertEquals(operation != 1, config.blockTags.containsKey("#mod:a"));
            assertEquals(operation != 1, config.blocks.containsKey("mod:a"));
            if (operation != 1) assertEquals(2, config.blocks.get("mod:a"));
            if (operation == 0) {
                assertEquals(4, config.blocks.get("mod:c"));
                assertEquals(4, config.blockTags.get("#mod:c"));
            }
            assertEquals(operation == 3 ? 0.75 : 0.5, config.dimensions.get("mod:existing").wet);
            assertEquals(0.25, config.dimensions.get("mod:existing").dry);
            assertTrue(config.dimensions.containsKey("minecraft:the_nether"));
            assertEquals(operation != 2, config.dimensions.containsKey("minecraft:the_end"));
            if (operation == 3) {
                assertEquals(0.5, config.dimensions.get("mod:custom").wet);
                assertEquals(0.25, config.dimensions.get("mod:custom").dry);
            }
            assertFalse(config.showHudEffects);
        }
    }

    // 编辑器群系回调滞留时运行时成员保存不丢失双方增删
    @Test
    void delayedBiomeEditorMergesWithRuntimeSave() throws Exception {
        List<Runnable> callbacks = new ArrayList<>();
        Set<String> expected = Set.of("mod:keep", "mod:c", "mod:d");
        ConfigEditorModel pending;
        DirtyShoeConfig disk;
        CompletableFuture<Boolean> edited;

        live.dirtyWaterBiomes.clear();
        live.dirtyWaterBiomes.addAll(List.of("mod:a", "mod:b", "mod:keep"));
        live.save(dir);
        pending = new ConfigEditorModel(live);
        pending.draft().dirtyWaterBiomes.remove("mod:a");
        assertTrue(pending.addBiome("mod:c"));
        edited = pending.save(dir, callbacks::add);
        AtomicFiles.runIoAsync(() -> null).get(10, TimeUnit.SECONDS);
        assertFalse(edited.isDone());
        live.dirtyWaterBiomes.remove("mod:b");
        live.dirtyWaterBiomes.add("mod:d");
        assertTrue(live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).get(10, TimeUnit.SECONDS));
        while (!callbacks.isEmpty()) callbacks.remove(0).run();
        assertTrue(edited.join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(expected, live.dirtyWaterBiomes);
        assertEquals(expected, disk.dirtyWaterBiomes);
        live.showHudEffects = false;
        assertTrue(live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).get(10, TimeUnit.SECONDS));
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(expected, live.dirtyWaterBiomes);
        assertEquals(expected, disk.dirtyWaterBiomes);
        assertFalse(live.showHudEffects);
        assertFalse(disk.showHudEffects);
    }

    // 两个编辑器逆序回调时按群系成员保留彼此独立的增删
    @Test
    void biomeEditorsMergeInReverseCallbackOrder() throws Exception {
        List<Runnable> firstCallbacks = new ArrayList<>();
        List<Runnable> secondCallbacks = new ArrayList<>();
        Set<String> expected = Set.of("mod:keep", "mod:c", "mod:d");
        ConfigEditorModel first;
        ConfigEditorModel second;
        DirtyShoeConfig disk;
        CompletableFuture<Boolean> firstSave;
        CompletableFuture<Boolean> secondSave;
        CountDownLatch ready = new CountDownLatch(1);

        live.dirtyWaterBiomes.clear();
        live.dirtyWaterBiomes.addAll(List.of("mod:a", "mod:b", "mod:keep"));
        live.save(dir);
        first = new ConfigEditorModel(live);
        second = new ConfigEditorModel(live);
        first.draft().dirtyWaterBiomes.remove("mod:a");
        assertTrue(first.addBiome("mod:c"));
        second.draft().dirtyWaterBiomes.remove("mod:b");
        assertTrue(second.addBiome("mod:d"));
        firstSave = first.save(dir, firstCallbacks::add);
        secondSave = second.save(dir, task -> { secondCallbacks.add(task); ready.countDown(); });
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        assertFalse(firstSave.isDone());
        assertFalse(secondSave.isDone());
        while (!secondCallbacks.isEmpty()) secondCallbacks.remove(0).run();
        assertTrue(secondSave.get(10, TimeUnit.SECONDS));
        while (!firstCallbacks.isEmpty()) firstCallbacks.remove(0).run();
        assertTrue(firstSave.get(10, TimeUnit.SECONDS));
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(expected, live.dirtyWaterBiomes);
        assertEquals(expected, disk.dirtyWaterBiomes);
        live.showHudEffects = false;
        assertTrue(live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).get(10, TimeUnit.SECONDS));
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(expected, live.dirtyWaterBiomes);
        assertEquals(expected, disk.dirtyWaterBiomes);
        assertFalse(live.showHudEffects);
        assertFalse(disk.showHudEffects);
    }

    // 编辑器群系增删保留当前内存中与本次差异无关的集合变更
    @Test
    void biomeEditorDeltaPreservesUnrelatedRuntimeChanges() throws IOException {
        ConfigEditorModel pending;
        DirtyShoeConfig disk;

        live.dirtyWaterBiomes.addAll(List.of("mod:a", "mod:b"));
        live.save(dir);
        pending = new ConfigEditorModel(live);
        pending.draft().dirtyWaterBiomes.remove("mod:a");
        assertTrue(pending.addBiome("mod:c"));
        live.dirtyWaterBiomes.remove("mod:b");
        live.dirtyWaterBiomes.add("mod:d");
        assertTrue(pending.save(dir, Runnable::run).join());
        assertFalse(live.dirtyWaterBiomes.contains("mod:a"));
        assertFalse(live.dirtyWaterBiomes.contains("mod:b"));
        assertTrue(live.dirtyWaterBiomes.containsAll(List.of("mod:c", "mod:d")));
        live.showHudEffects = false;
        assertTrue(live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(live.dirtyWaterBiomes, disk.dirtyWaterBiomes);
        assertFalse(disk.showHudEffects);
    }

    // 前缀索引保留父子覆盖、兄弟隔离、快照与清空语义
    @Test
    @Timeout(5)
    void pathVersionsScaleWithRuleCount() {
        DirtyShoeConfig.PathVersions versions = new DirtyShoeConfig.PathVersions();
        DirtyShoeConfig.PathVersions snapshot;

        versions.record(List.of("dimensions"), 3);
        versions.record(List.of("dimensions", "mod:a", "wet"), 8);
        versions.record(List.of("dimensions", "mod:a", "dry"), 6);
        versions.record(List.of("dimensions", "mod:a", "wet"), 4);
        assertEquals(8, versions.newest(List.of("dimensions")));
        assertEquals(8, versions.newest(List.of("dimensions", "mod:a")));
        assertEquals(6, versions.newest(List.of("dimensions", "mod:a", "dry")));
        assertEquals(3, versions.newest(List.of("dimensions", "mod:b", "wet")));
        assertEquals(0, versions.newest(List.of("armorCheck")));
        snapshot = versions.copy();
        versions.clear();
        assertEquals(0, versions.newest(List.of("dimensions")));
        assertEquals(8, snapshot.newest(List.of("dimensions")));
        // 每条规则分配递增序号，批量查询应只取决于固定路径深度
        for (int index = 0; index < 100000; index++) versions.record(List.of("blocks", "mod:block_" + index), index + 1L);
        // 各叶子应返回自身序号，兄弟路径不参与最大值计算
        for (int index = 0; index < 100000; index++) assertEquals(index + 1L, versions.newest(List.of("blocks", "mod:block_" + index)));
        assertEquals(100000, versions.newest(List.of("blocks")));
    }

    // 批量编辑器回调保留未修改兄弟规则并完成后续完整保存
    @Test
    @Timeout(20)
    void bulkEditorRulesPreserveSibling() throws IOException {
        ConfigEditorModel pending;
        DirtyShoeConfig disk;

        live.blocks.put("mod:untouched", 3.0);
        live.save(dir);
        pending = new ConfigEditorModel(live);
        for (int index = 0; index < 4000; index++) assertTrue(pending.putRule("mod:block_" + index, false, 4));
        assertTrue(pending.save(dir, Runnable::run).join());
        assertEquals(4001, live.blocks.size());
        live.showHudEffects = false;
        assertTrue(live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(live.blocks, disk.blocks);
        assertEquals(3, disk.blocks.get("mod:untouched"));
        assertFalse(disk.showHudEffects);
    }

    // 失败后已经应用的编辑器差异保留，随后主动撤销仍能保存
    @Test
    void failedRuntimeSaveRebasesAcrossEditorCommit() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        String healthy;
        ConfigEditorModel pending;
        DirtyShoeConfig disk;

        for (boolean revert : List.of(false, true)) {
            live.dirtRateMultiplier = 1;
            live.showHudEffects = true;
            live.save(dir);
            healthy = Files.readString(path);
            live.dirtRateMultiplier = 2;
            Files.writeString(path, "{");
            assertFalse(live.saveAsync(dir, (message, failure) -> {}).join());
            Files.writeString(path, healthy);
            pending = new ConfigEditorModel(live);
            pending.draft().dirtRateMultiplier = 4;
            assertTrue(pending.save(dir, Runnable::run).join());
            if (revert) live.dirtRateMultiplier = 1;
            live.showHudEffects = false;
            assertTrue(live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
            disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
            assertEquals(revert ? 1 : 4, live.dirtRateMultiplier);
            assertEquals(live.dirtRateMultiplier, disk.dirtRateMultiplier);
            assertFalse(live.showHudEffects);
            assertFalse(disk.showHudEffects);
        }
    }

    // 编辑器已写盘但回调滞留时，完整保存不误认旧内存为主动撤销
    @Test
    void pendingEditorCallbackDoesNotPolluteFullSaveBaseline() throws Exception {
        List<Runnable> callbacks = new ArrayList<>();
        ConfigEditorModel pending;
        DirtyShoeConfig disk;
        CompletableFuture<Boolean> edited;

        live.save(dir);
        pending = new ConfigEditorModel(live);
        pending.draft().dirtRateMultiplier = 4;
        edited = pending.save(dir, callbacks::add);
        AtomicFiles.runIoAsync(() -> null).get(10, TimeUnit.SECONDS);
        assertEquals(1, live.dirtRateMultiplier);
        assertFalse(edited.isDone());
        live.showHudEffects = false;
        assertTrue(live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).get(10, TimeUnit.SECONDS));
        while (!callbacks.isEmpty()) callbacks.remove(0).run();
        assertTrue(edited.join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(4, live.dirtRateMultiplier);
        assertEquals(4, disk.dirtRateMultiplier);
        assertFalse(live.showHudEffects);
        assertFalse(disk.showHudEffects);
    }

    // 同步保存只等待写盘，不要求调用线程执行已滞留的编辑器回调
    @Test
    void synchronousSaveCompletesBeforeEditorMainCallback() throws Exception {
        List<Runnable> callbacks = new ArrayList<>();
        ConfigEditorModel pending;
        CompletableFuture<Boolean> edited;
        CompletableFuture<Void> saved;

        live.save(dir);
        pending = new ConfigEditorModel(live);
        pending.draft().dirtRateMultiplier = 4;
        edited = pending.save(dir, callbacks::add);
        AtomicFiles.runIoAsync(() -> null).get(10, TimeUnit.SECONDS);
        saved = CompletableFuture.runAsync(() -> {
            try {
                live.save(dir);
            } catch (IOException failure) {
                throw new AssertionError(failure);
            }
        });
        saved.get(10, TimeUnit.SECONDS);
        assertFalse(edited.isDone());
        while (!callbacks.isEmpty()) callbacks.remove(0).run();
        assertTrue(edited.join());
        assertEquals(4, live.dirtRateMultiplier);
        assertEquals(4, DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); }).dirtRateMultiplier);
    }

    // 已排队的新倍率和动态键修改优先于较旧编辑器回调
    @Test
    void newerRuntimeFieldsSurviveDelayedEditorCallback() throws Exception {
        List<Runnable> callbacks = new ArrayList<>();
        ConfigEditorModel pending;
        CompletableFuture<Boolean> edited;

        live.save(dir);
        pending = new ConfigEditorModel(live);
        pending.draft().dirtRateMultiplier = 4;
        pending.draft().blocks.put("x:soil", 4.0);
        edited = pending.save(dir, callbacks::add);
        AtomicFiles.runIoAsync(() -> null).get(10, TimeUnit.SECONDS);
        live.dirtRateMultiplier = 3;
        live.blocks.put("x:soil", 3.0);
        assertTrue(live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        while (!callbacks.isEmpty()) callbacks.remove(0).run();
        assertTrue(edited.join());
        assertEquals(3, live.dirtRateMultiplier);
        assertEquals(3, live.blocks.get("x:soil"));
        assertEquals(3, DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); }).dirtRateMultiplier);
    }

    // 编辑器局部保存不会把外部磁盘倍率混入完整保存基线
    @Test
    void armorEditorPreservesExternalRateAcrossFullSave() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        ConfigEditorModel pending;
        DirtyShoeConfig disk;

        live.save(dir);
        Files.writeString(path, Files.readString(path).replace("\"dirtRateMultiplier\": 1.0", "\"dirtRateMultiplier\": 6.0"));
        pending = new ConfigEditorModel(live);
        pending.draft().armorCheck = false;
        assertTrue(pending.save(dir, Runnable::run).join());
        live.showHudEffects = false;
        live.save(dir);
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(1, live.dirtRateMultiplier);
        assertEquals(6, disk.dirtRateMultiplier);
        assertFalse(disk.armorCheck);
        assertFalse(disk.showHudEffects);
    }

    // 编辑器不能恢复普通异步保存已经关闭的界面开关
    @Test
    void editorThenHudSaveKeepsBothChanges() throws IOException {
        interleavedSave(false, true);
    }

    // 编辑器先入队时局部护甲写入仍保留倍率草稿
    @Test
    void editorThenArmorSaveKeepsBothChanges() throws IOException {
        interleavedSave(false, false);
    }

    // 局部护甲先入队时编辑器仅提交自己的倍率差异
    @Test
    void armorThenEditorSaveKeepsBothChanges() throws IOException {
        interleavedSave(true, false);
    }

    // 冻结输入后阻塞串行写盘队列，验证不同入口的两项修改均落盘且生效
    private void interleavedSave(boolean armorFirst, boolean hud) throws IOException {
        DirtyShoeConfig disk;
        ConfigEditorModel pending;
        CompletableFuture<Void> release = new CompletableFuture<>();
        CompletableFuture<Boolean> first;
        CompletableFuture<Boolean> second;

        live.save(dir);
        pending = new ConfigEditorModel(live);
        pending.draft().dirtRateMultiplier = 4;
        AtomicFiles.runIoAsync(() -> { release.join(); return null; });
        try {
            if (armorFirst) {
                first = live.saveArmorCheckAsync(dir, false, (message, failure) -> { throw new AssertionError(failure); });
                second = pending.save(dir, Runnable::run);
            } else {
                first = pending.save(dir, Runnable::run);
                if (hud) {
                    live.showHudEffects = false;
                    second = live.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); });
                } else second = live.saveArmorCheckAsync(dir, false, (message, failure) -> { throw new AssertionError(failure); });
            }
        } finally {
            release.complete(null);
        }
        assertTrue(first.join());
        assertTrue(second.join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(4, live.dirtRateMultiplier);
        assertEquals(4, disk.dirtRateMultiplier);
        assertEquals(!hud, live.showHudEffects);
        assertEquals(!hud, disk.showHudEffects);
        assertEquals(hud, live.armorCheck);
        assertEquals(hud, disk.armorCheck);
    }

    // 编辑器新增数组项不替换旧元素前方的手写注释
    @Test
    void biomeArrayCommentsSurviveEditorSave() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        String saved;
        ConfigEditorModel pending;
        DirtyShoeConfig disk;

        Files.writeString(path, "{\"dirtyWaterBiomes\":[/* KEEP-A */ \"x:a\", // KEEP-B\n\"x:b\"]}");
        assertTrue(live.reload(dir, (message, failure) -> { throw new AssertionError(failure); }));
        pending = new ConfigEditorModel(live);
        assertTrue(pending.addBiome("x:c"));
        assertTrue(pending.save(dir, Runnable::run).join());
        saved = Files.readString(path);
        assertTrue(saved.contains("/* KEEP-A */"));
        assertTrue(saved.contains("// KEEP-B\n"));
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(List.of("x:a", "x:b", "x:c"), List.copyOf(disk.dirtyWaterBiomes));
        assertEquals(live.dirtyWaterBiomes, disk.dirtyWaterBiomes);
    }

    // 嵌套对象与集合都不能污染原配置
    @Test
    void independentDraft() {
        assertFalse(editor.isDirty());
        editor.draft().dimensionClimate("minecraft:the_end").dry = 0;
        assertEquals(0.4, live.dimensionClimate("minecraft:the_end").dry);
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
        for (String invalid : List.of("", "-", "1e999", "NaN", "0x2p0", "1f", "-1", "11",
                "-1e-500", "1e-500", "-0", "-0.0", "10.00000000000000001", "1e999999999999")) {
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
        ConfigEditorModel editor;

        Files.writeString(dir.resolve(DirtyShoeConfig.Const.FILE_NAME),
            "{\"blocks\":{\"#mod:soil\":9},\"blockTags\":{\"mod:soil\":2}}");
        assertTrue(live.reload(dir, (message, error) -> { throw new AssertionError(error); }));
        editor = new ConfigEditorModel(live);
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
    // 打开界面后重载会废弃原草稿，排队前后均不可覆盖新配置
    @Test
    void editorCannotSaveAcrossReload() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        ConfigEditorModel pending;
        CompletableFuture<Void> release = new CompletableFuture<>();
        CompletableFuture<Boolean> save;
        String reloaded;

        live.save(dir);
        pending = new ConfigEditorModel(live);
        pending.draft().dirtRateMultiplier = 2;
        AtomicFiles.runIoAsync(() -> { release.join(); return null; });
        try {
            save = pending.save(dir, Runnable::run);
            Files.writeString(path, "{\"dirtRateMultiplier\":4}");
            assertTrue(live.reload(dir, (message, error) -> { throw new AssertionError(error); }));
            reloaded = Files.readString(path);
        } finally {
            release.complete(null);
        }
        assertFalse(save.join());
        assertFalse(pending.save(dir, Runnable::run).join());
        assertEquals(4, live.dirtRateMultiplier);
        assertEquals(reloaded, Files.readString(path));
    }

    // 写盘后等待主线程期间发生重载，旧提交不能回写内存
    @Test
    void editorCommitCannotUndoReload() throws Exception {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        ConfigEditorModel pending;
        CountDownLatch ready = new CountDownLatch(1);
        List<Runnable> commits = new ArrayList<>();
        CompletableFuture<Boolean> save;
        String reloaded;

        live.save(dir);
        pending = new ConfigEditorModel(live);
        pending.draft().dirtRateMultiplier = 2;
        save = pending.save(dir, task -> { commits.add(task); ready.countDown(); });
        assertTrue(ready.await(10, TimeUnit.SECONDS));
        Files.writeString(path, "{\"dirtRateMultiplier\":4}");
        assertTrue(live.reload(dir, (message, error) -> { throw new AssertionError(error); }));
        reloaded = Files.readString(path);
        commits.remove(0).run();
        commits.remove(0).run();
        assertFalse(save.join());
        assertEquals(4, live.dirtRateMultiplier);
        assertEquals(reloaded, Files.readString(path));
    }
}
