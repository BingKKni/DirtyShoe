package io.github.bingkkni.dirtyshoe.core;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.ActionSettings;
import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.physics.WetParticleModel;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.core.storage.AtomicFiles;
import io.github.bingkkni.dirtyshoe.core.storage.ConfigEditorModel;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.DimensionClimate;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.RainSettings;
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
import static org.junit.jupiter.api.Assertions.assertTrue;

// 验证配置持久化、环境叠加及水花预算
class ClimateConfigTest {
    @TempDir
    Path dir;

    // 缺失默认节时普通异步保存先补内置值，后续完整保存不恢复已删维度
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void runtimeChangesPreserveMissingSectionDefaults(boolean reload) throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        Gson gson = new Gson();
        JsonObject expectedValues;
        JsonObject diskValues;
        DirtyShoeConfig config;
        DirtyShoeConfig expected;
        DirtyShoeConfig loaded;
        List<Consumer<DirtyShoeConfig>> edits = List.of(
            value -> value.dimensions.put("mod:sky", new DimensionClimate(0.25, 0.5)),
            value -> value.dimensions.remove("minecraft:the_end"),
            value -> value.dimensions.get("minecraft:the_nether").wet = 0.75,
            value -> value.dimensions.clear(),
            value -> value.blockDefaults.mud = 2.0,
            value -> value.rain.rainWetCap = 2.0
        );

        for (Consumer<DirtyShoeConfig> edit : edits) {
            Files.writeString(path, "{}");
            config = new DirtyShoeConfig();
            if (reload) assertTrue(config.reload(dir, (message, failure) -> { throw new AssertionError(failure); }));
            else config = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
            expected = new DirtyShoeConfig();
            edit.accept(expected);
            edit.accept(config);
            Files.writeString(path, "{\"armorCheck\":true}");
            assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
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

    // 显式删空映射后新增规则不会恢复旧成员或已删的默认维度
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void addingRulesPreservesExplicitDynamicDeletions(boolean useEditor) throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        ConfigEditorModel pending;
        DirtyShoeConfig config;
        DirtyShoeConfig loaded;

        for (String dimensions : List.of("{}", "{\"minecraft:the_nether\":{\"wet\":0,\"dry\":0.65}}")) {
            Files.writeString(path, "{}");
            config = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
            config.blocks.put("test:x", 2.0);
            config.blockTags.put("#test:x", 2.0);
            config.save(dir);
            Files.writeString(path, "{\"blocks\":{},\"blockTags\":{},\"dimensions\":" + dimensions + "}");
            if (useEditor) {
                pending = new ConfigEditorModel(config);
                pending.draft().blocks.put("test:y", 3.0);
                pending.draft().blockTags.put("#test:y", 3.0);
                assertTrue(pending.save(dir, Runnable::run).join());
            } else {
                config.blocks.put("test:y", 3.0);
                config.blockTags.put("#test:y", 3.0);
                assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
            }
            for (boolean closeHud : List.of(false, true)) {
                if (closeHud) {
                    config.showHudEffects = false;
                    assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
                }
                loaded = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
                assertEquals(Map.of("test:y", 3.0), loaded.blocks);
                assertEquals(Map.of("#test:y", 3.0), loaded.blockTags);
                assertEquals(JsonParser.parseString(dimensions), new Gson().toJsonTree(loaded.dimensions));
                if (closeHud) assertFalse(loaded.showHudEffects);
            }
        }
    }

    // 普通保存对缺失群系列表的成员增删仅以内置项作为起点
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void runtimeBiomeChangesSeedMissingDiskDefaults(boolean remove) throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        Set<String> expected = remove ? Set.of("minecraft:mangrove_swamp")
            : Set.of("minecraft:swamp", "minecraft:mangrove_swamp", "mod:c");
        DirtyShoeConfig config = new DirtyShoeConfig();
        DirtyShoeConfig disk;

        config.blocks.put("mod:historical", 3.0);
        config.dirtyWaterBiomes.add("mod:historical");
        config.save(dir);
        Files.writeString(path, "{\"armorCheck\":true}");
        if (remove) assertTrue(config.dirtyWaterBiomes.remove("minecraft:swamp"));
        else assertTrue(config.dirtyWaterBiomes.add("mod:c"));
        assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(expected, disk.dirtyWaterBiomes);
        assertTrue(disk.blocks.isEmpty());
        config.showHudEffects = false;
        assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(expected, disk.dirtyWaterBiomes);
        assertTrue(disk.blocks.isEmpty());
        assertFalse(disk.showHudEffects);
    }

    // 大批量普通群系保存的成员查找及增删均受线性处理时间约束
    @ParameterizedTest
    @ValueSource(ints = {8000, 32000})
    @Timeout(12)
    void bulkRuntimeBiomesRemainLinear(int count) throws IOException {
        DirtyShoeConfig config = new DirtyShoeConfig();
        DirtyShoeConfig disk;

        config.save(dir);
        for (int index = 0; index < count; index++) config.dirtyWaterBiomes.add("mod:biome_" + index);
        assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        // 目标数量由本次新增成员与保留的内置成员共同组成
        assertEquals(count + DirtyShoeConfig.Const.DEFAULT_DIRTY_BIOMES.size(), config.dirtyWaterBiomes.size());
        config.showHudEffects = false;
        assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(config.dirtyWaterBiomes, disk.dirtyWaterBiomes);
        assertFalse(disk.showHudEffects);
        for (int index = 0; index < count; index++) assertTrue(config.dirtyWaterBiomes.remove("mod:biome_" + index));
        assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(Set.copyOf(DirtyShoeConfig.Const.DEFAULT_DIRTY_BIOMES), config.dirtyWaterBiomes);
        assertEquals(config.dirtyWaterBiomes, disk.dirtyWaterBiomes);
    }

    // 主动撤销至原提交值仍须覆盖已落盘且回调滞留的编辑器值
    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void explicitRevertOverridesDelayedEditorInBothCallbackOrders(boolean callbackFirst) throws Exception {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        String healthy;
        List<Runnable> callbacks = new ArrayList<>();
        DirtyShoeConfig config = new DirtyShoeConfig();
        DirtyShoeConfig disk;
        ConfigEditorModel editor;
        CompletableFuture<Boolean> edited;
        CompletableFuture<Boolean> saved;
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        config.save(dir);
        healthy = Files.readString(path);
        config.dirtRateMultiplier = 2;
        Files.writeString(path, "{");
        assertFalse(config.saveAsync(dir, (message, failure) -> {}).join());
        Files.writeString(path, healthy);
        editor = new ConfigEditorModel(config);
        editor.draft().dirtRateMultiplier = 4;
        edited = editor.save(dir, callbacks::add);
        AtomicFiles.runIoAsync(() -> null).get(10, TimeUnit.SECONDS);
        assertFalse(edited.isDone());
        assertEquals(2, config.dirtRateMultiplier);
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(4, disk.dirtRateMultiplier);
        blockFileWorker(entered, release);
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            config.dirtRateMultiplier = 1;
            config.showHudEffects = false;
            saved = config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); });
            if (callbackFirst) while (!callbacks.isEmpty()) callbacks.remove(0).run();
        } finally {
            release.countDown();
        }
        assertTrue(saved.get(10, TimeUnit.SECONDS));
        if (!callbackFirst) while (!callbacks.isEmpty()) callbacks.remove(0).run();
        assertTrue(edited.join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(1, config.dirtRateMultiplier);
        assertEquals(1, disk.dirtRateMultiplier);
        assertFalse(config.showHudEffects);
        assertFalse(disk.showHudEffects);
        assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).get(10, TimeUnit.SECONDS));
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(1, config.dirtRateMultiplier);
        assertEquals(1, disk.dirtRateMultiplier);
        assertFalse(config.showHudEffects);
        assertFalse(disk.showHudEffects);
    }

    // 文件线程同步重入的新护甲提交阻止旧排队局部保存覆写
    @Test
    void synchronousArmorReentrySupersedesOlderQueuedSave() throws Exception {
        DirtyShoeConfig config = new DirtyShoeConfig();
        DirtyShoeConfig disk;
        CompletableFuture<Void> completed;
        CompletableFuture<Boolean> queued;
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        config.save(dir);
        blockFileWorker(entered, release);
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            completed = config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).thenAccept(saved -> {
                assertTrue(saved);
                assertEquals(AtomicFiles.Const.IO_THREAD_NAME, Thread.currentThread().getName());
                try {
                    config.saveArmorCheck(dir, true);
                } catch (IOException failure) {
                    throw new AssertionError(failure);
                }
                assertTrue(config.armorCheck);
                assertTrue(DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); }).armorCheck);
            });
            queued = config.saveArmorCheckAsync(dir, false, (message, failure) -> { throw new AssertionError(failure); });
        } finally {
            release.countDown();
        }
        completed.get(10, TimeUnit.SECONDS);
        assertTrue(queued.get(10, TimeUnit.SECONDS));
        assertTrue(AtomicFiles.runIoAsync(() -> true).get(10, TimeUnit.SECONDS));
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertTrue(config.armorCheck);
        assertTrue(disk.armorCheck);
        config.showHudEffects = false;
        assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).get(10, TimeUnit.SECONDS));
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertTrue(config.armorCheck);
        assertTrue(disk.armorCheck);
        assertFalse(config.showHudEffects);
        assertFalse(disk.showHudEffects);
    }

    // 保存失败后的旧倍率不能覆盖已落盘但尚未回调的编辑器倍率
    @Test
    void failedSaveWithDelayedEditorKeepsNewRateInBothCallbackOrders() throws Exception {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        String healthy;
        List<Runnable> callbacks = new ArrayList<>();
        DirtyShoeConfig config;
        DirtyShoeConfig disk;
        ConfigEditorModel editor;
        CompletableFuture<Boolean> edited;
        CompletableFuture<Boolean> saved;
        CountDownLatch entered;
        CountDownLatch release;

        for (boolean callbackFirst : List.of(false, true)) {
            Files.deleteIfExists(path);
            config = new DirtyShoeConfig();
            config.save(dir);
            healthy = Files.readString(path);
            config.dirtRateMultiplier = 2;
            Files.writeString(path, "{");
            assertFalse(config.saveAsync(dir, (message, failure) -> {}).join());
            Files.writeString(path, healthy);
            editor = new ConfigEditorModel(config);
            editor.draft().dirtRateMultiplier = 4;
            edited = editor.save(dir, callbacks::add);
            AtomicFiles.runIoAsync(() -> null).get(10, TimeUnit.SECONDS);
            assertEquals(2, config.dirtRateMultiplier);
            entered = new CountDownLatch(1);
            release = new CountDownLatch(1);
            blockFileWorker(entered, release);
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            try {
                config.showHudEffects = false;
                saved = config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); });
                if (callbackFirst) while (!callbacks.isEmpty()) callbacks.remove(0).run();
            } finally {
                release.countDown();
            }
            assertTrue(saved.get(10, TimeUnit.SECONDS));
            if (!callbackFirst) while (!callbacks.isEmpty()) callbacks.remove(0).run();
            assertTrue(edited.join());
            disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
            assertEquals(4, config.dirtRateMultiplier);
            assertEquals(4, disk.dirtRateMultiplier);
            assertFalse(config.showHudEffects);
            assertFalse(disk.showHudEffects);
        }
    }

    // 用可释放屏障精确控制文件任务与主线程回调顺序
    private static void blockFileWorker(CountDownLatch entered, CountDownLatch release) {
        AtomicFiles.runIoAsync(() -> {
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("File worker timeout");
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new AssertionError(failure);
            }
            return null;
        });
    }

    // 与当前内存相同的显式护甲保存也必须阻止旧回调
    @Test
    void explicitUnchangedArmorSaveSupersedesPendingEditor() throws Exception {
        List<Runnable> callbacks = new ArrayList<>();
        DirtyShoeConfig config = new DirtyShoeConfig();
        DirtyShoeConfig disk;
        ConfigEditorModel editor;
        CompletableFuture<Boolean> edited;

        config.save(dir);
        editor = new ConfigEditorModel(config);
        editor.draft().armorCheck = false;
        edited = editor.save(dir, callbacks::add);
        AtomicFiles.runIoAsync(() -> null).get(10, TimeUnit.SECONDS);
        assertTrue(config.armorCheck);
        assertTrue(config.saveArmorCheckAsync(dir, true, (message, failure) -> { throw new AssertionError(failure); }).join());
        while (!callbacks.isEmpty()) callbacks.remove(0).run();
        assertTrue(edited.join());
        config.showHudEffects = false;
        assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertTrue(config.armorCheck);
        assertTrue(disk.armorCheck);
        assertFalse(config.showHudEffects);
        assertFalse(disk.showHudEffects);
    }

    // 文件线程完成回调中同步完整与局部保存均可继续推进队列
    @Test
    void synchronousSavesInsideFileCompletionDoNotDeadlock() throws Exception {
        DirtyShoeConfig config = new DirtyShoeConfig();
        DirtyShoeConfig disk;
        CompletableFuture<Void> completed;
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);

        blockFileWorker(entered, release);
        assertTrue(entered.await(10, TimeUnit.SECONDS));
        try {
            completed = config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).thenRun(() -> {
                assertEquals(AtomicFiles.Const.IO_THREAD_NAME, Thread.currentThread().getName());
                try {
                    config.showHudEffects = false;
                    config.save(dir);
                    config.saveArmorCheck(dir, false);
                } catch (IOException failure) {
                    throw new AssertionError(failure);
                }
            });
        } finally {
            release.countDown();
        }
        completed.get(5, TimeUnit.SECONDS);
        assertTrue(AtomicFiles.runIoAsync(() -> true).get(5, TimeUnit.SECONDS));
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertFalse(config.showHudEffects);
        assertFalse(disk.showHudEffects);
        assertFalse(config.armorCheck);
        assertFalse(disk.armorCheck);
    }

    // 大型规则表同时修改、删除与追加时保留动态成员并生成可重读配置
    @Test
    void largeDynamicRulesUpdateWithoutRepeatedLinearLookup() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config = new DirtyShoeConfig();
        DirtyShoeConfig disk;

        for (int index = 0; index < 10000; index++) config.blocks.put("x:block_" + index, 2.0);
        config.save(dir);
        for (int index = 0; index < 10000; index++) {
            if (index % 2 == 0) config.blocks.remove("x:block_" + index);
            else config.blocks.put("x:block_" + index, 4.0);
        }
        config.blocks.put("x:added", 3.0);
        config.save(dir);
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(config.blocks, disk.blocks);
        assertTrue(Files.readString(path).contains("x:added"));
    }

    // 首次补齐旧配置后连续重载不再更改任何磁盘字节
    @Test
    void legacyMigrationIsByteStable() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        String migrated;
        DirtyShoeConfig config;

        Files.writeString(path, "{\"dirtRateMultiplier\":1,\"armorCheck\":true}");
        config = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        migrated = Files.readString(path);
        assertFalse(migrated.contains("replaceDefaultDimensions"));
        for (int repeat = 0; repeat < 2; repeat++) {
            assertTrue(config.reload(dir, (message, failure) -> { throw new AssertionError(failure); }));
            assertEquals(migrated, Files.readString(path));
        }
    }

    // 数组新增和删除均保留原有元素附近的块注释与行注释
    @Test
    void biomeArrayCommentsSurviveSyncAndAsyncSaves() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        String saved;
        DirtyShoeConfig config;

        for (boolean async : List.of(false, true)) {
            Files.writeString(path, "{\"dirtyWaterBiomes\":[/* KEEP-A */ \"x:a\", // KEEP-B\n\"x:b\" // 保留行尾\n]}");
            config = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
            config.dirtyWaterBiomes.add("x:c");
            if (async) assertTrue(config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); }).join());
            else config.save(dir);
            saved = Files.readString(path);
            assertTrue(saved.contains("/* KEEP-A */"));
            assertTrue(saved.contains("// KEEP-B\n"));
            assertTrue(saved.contains("// 保留行尾"));
            assertEquals(config.dirtyWaterBiomes, DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); }).dirtyWaterBiomes);
            config.dirtyWaterBiomes.remove("x:b");
            config.save(dir);
            assertEquals(config.dirtyWaterBiomes, DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); }).dirtyWaterBiomes);
            assertTrue(Files.readString(path).contains("KEEP-A"));
        }
    }

    // 动态映射允许与根字段重名，嵌套维度名称不改变对象校验路径
    @Test
    void dynamicNamesDoNotUseRootFieldSemantics() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config;
        DirtyShoeConfig disk;

        Files.writeString(path, "{\"blocks\":{\"dirtyWaterBiomes\":2},\"dimensions\":{\"dimensions\":{\"wet\":0.1,\"dry\":0.2}}}");
        config = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        config.blocks.put("dirtyWaterBiomes", 4.0);
        config.dimensions.get("dimensions").wet = 0.3;
        config.save(dir);
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(4.0, disk.blocks.get("dirtyWaterBiomes"));
        assertEquals(0.3, disk.dimensions.get("dimensions").wet);
        assertEquals(0.2, disk.dimensions.get("dimensions").dry);
        assertTrue(config.reload(dir, (message, failure) -> { throw new AssertionError(failure); }));
    }

    // 前序写盘失败后使用真正落盘的基线，后续合法快照携带未保存修改
    @Test
    void failedQueuedSaveDoesNotLoseRuntimeChanges() throws IOException {
        failedQueuedSave(false);
    }

    // 中间成功的局部护甲保存不能掩盖完整快照尚未落盘的修改
    @Test
    void partialSuccessDoesNotHideEarlierRuntimeSaveFailure() throws IOException {
        failedQueuedSave(true);
    }

    // 在损坏与恢复之间阻塞队列，分别覆盖直接重试及穿插局部保存
    private void failedQueuedSave(boolean partial) throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        String healthy;
        DirtyShoeConfig config = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        DirtyShoeConfig disk;
        CompletableFuture<Void> releaseFirst = new CompletableFuture<>();
        CompletableFuture<Void> releaseSecond = new CompletableFuture<>();
        CompletableFuture<Boolean> first;
        CompletableFuture<Boolean> armor = CompletableFuture.completedFuture(true);
        CompletableFuture<Boolean> second;

        healthy = Files.readString(path);
        AtomicFiles.runIoAsync(() -> { releaseFirst.join(); return null; });
        try {
            config.dirtRateMultiplier = 2;
            first = config.saveAsync(dir, (message, failure) -> {});
            AtomicFiles.runIoAsync(() -> { releaseSecond.join(); return null; });
            if (partial) armor = config.saveArmorCheckAsync(dir, false, (message, failure) -> { throw new AssertionError(failure); });
            config.showHudEffects = false;
            second = config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); });
            Files.writeString(path, "{");
            releaseFirst.complete(null);
            assertFalse(first.join());
            Files.writeString(path, healthy);
        } finally {
            releaseFirst.complete(null);
            releaseSecond.complete(null);
        }
        assertTrue(armor.join());
        assertTrue(second.join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(2, config.dirtRateMultiplier);
        assertEquals(2, disk.dirtRateMultiplier);
        assertFalse(config.showHudEffects);
        assertFalse(disk.showHudEffects);
        assertEquals(!partial, config.armorCheck);
        assertEquals(!partial, disk.armorCheck);
    }

    // 动态映射中的人工删除在完整保存和局部保存后仍然有效
    @Test
    void deletedDynamicEntriesStayDeleted() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config;

        Files.writeString(path, """
            {"blocks":{"test:block":2},"blockTags":{"#test:tag":3},"dimensions":{"test:world":{"wet":0.2,"dry":0}},"dirtyWaterBiomes":["test:biome"]}
            """);
        config = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        Files.writeString(path, "{\"blocks\":{},\"blockTags\":{},\"dimensions\":{},\"dirtyWaterBiomes\":[]}");
        config.showHudEffects = false;
        config.save(dir);
        config.saveArmorCheck(dir, false);
        config = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        assertTrue(config.blocks.isEmpty());
        assertTrue(config.blockTags.isEmpty());
        assertTrue(config.dimensions.isEmpty());
        assertTrue(config.dirtyWaterBiomes.isEmpty());
        assertFalse(Files.readString(path).contains("test:"));
    }

    // 动态映射顶层被删除时恢复内置默认项，不能恢复旧的用户条目
    @Test
    void missingDynamicMappingsUseBuiltins() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config = new DirtyShoeConfig();

        config.blocks.put("test:old", 2.0);
        config.blockTags.put("#test:old", 3.0);
        config.dimensions.put("test:old", new DimensionClimate(0.3, 0.2));
        config.dirtyWaterBiomes.add("test:old");
        config.save(dir);
        Files.writeString(path, "{\"armorCheck\":false}");
        config.save(dir);
        config = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        assertTrue(config.blocks.isEmpty());
        assertTrue(config.blockTags.isEmpty());
        assertFalse(config.dimensions.containsKey("test:old"));
        assertTrue(config.dimensions.containsKey("minecraft:the_nether"));
        assertFalse(config.dirtyWaterBiomes.contains("test:old"));
        assertTrue(config.dirtyWaterBiomes.containsAll(DirtyShoeConfig.Const.DEFAULT_DIRTY_BIOMES));
    }

    // 排队的旧保存不能覆盖已重载的新磁盘值
    @Test
    void queuedSaveCannotUndoReload() throws Exception {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config = new DirtyShoeConfig();
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        CompletableFuture<Boolean> save;
        CompletableFuture<Void> blocker;

        config.save(dir);
        blocker = AtomicFiles.runIoAsync(() -> {
            entered.countDown();
            try {
                if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Blocked queue timed out");
            } catch (InterruptedException error) {
                throw new AssertionError(error);
            }
            return null;
        });
        try {
            assertTrue(entered.await(10, TimeUnit.SECONDS));
            config.dirtRateMultiplier = 2.0;
            save = config.saveAsync(dir, (message, error) -> { throw new AssertionError(error); });
            Files.writeString(path, "{\"dirtRateMultiplier\":4.5}");
            assertTrue(config.reload(dir, (message, error) -> { throw new AssertionError(error); }));
        } finally {
            release.countDown();
        }
        blocker.join();
        assertFalse(save.join());
        assertEquals(4.5, config.dirtRateMultiplier);
        assertEquals(4.5, DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); }).dirtRateMultiplier);
    }

    // 非法类型和尾随文档回退默认配置，同时完整保留原文件
    @Test
    void invalidJsonTypesAndTrailingContentNeverRewriteDisk() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config;

        for (String text : List.of("{\"armorCheck\":false} {\"dirtRateMultiplier\":4.5}",
                "{\"armorCheck\":\"maybe\"}", "{\"dirtRateMultiplier\":\"2\"}", "{\"dirtRateMultiplier\":true}",
                "{\"blocks\":[]}", "{\"blockTags\":{\"test:tag\":false}}", "{\"dimensions\":{\"test:world\":[]}}",
                "{\"dirtyWaterBiomes\":{}}", "{\"rain\":false}", "{\"rain\":{\"rainWetCap\":\"2\"}}")) {
            Files.writeString(path, text);
            config = DirtyShoeConfig.load(dir, (message, error) -> {});
            assertTrue(config.armorCheck);
            assertEquals(1.0, config.dirtRateMultiplier);
            assertEquals(text, Files.readString(path));
        }
    }

    // 标签规范化去重后局部开关保存仍保留用户注释和排版
    @Test
    void canonicalTagsAndPartialSavePreserveComments() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config;
        String before;

        Files.writeString(path, "{\"blockTags\":{\"minecraft:wool\":2,\"#minecraft:wool\":3}}");
        config = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        assertEquals(Map.of("#minecraft:wool", 3.0), config.blockTags);
        assertFalse(Files.readString(path).contains("\"minecraft:wool\""));
        before = "// 用户手写说明\n{\n  \"armorCheck\": true, // 保留这段\n  \"dirtRateMultiplier\": 4.5,\n  \"custom\": \"armorCheck: true\"\n}\n";
        Files.writeString(path, before);
        config.saveArmorCheck(dir, false);
        assertEquals(before.replace("\"armorCheck\": true", "\"armorCheck\": false"), Files.readString(path));
    }

    // 验证单方块优先、标签规范化和独立材质档位
    @Test
    void configRoundTrip() throws IOException {
        DirtyShoeConfig config = new DirtyShoeConfig();

        config.blockDefaults.mud = 3.5;
        config.blockDefaults.sand = -1.0;
        config.blocks.put("biomesoplenty:mud", 2.0);
        config.blockTags.put("minecraft:dirt", 1.8);
        config.dimensions = Map.of("World A", new DimensionClimate(2.0, 2.0),
            "minecraft:the_end", new DimensionClimate(0.4, 0.1));
        config.rain.rainWetCap = 100.0;
        config.rain.thunderWetGain = 0.25;
        config.messageMode = "invalid";
        config.serverLocale = "ZH-CN";
        config.save(dir);
        config = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        assertEquals(3.5, config.blockFactor("minecraft:mud", List.of()));
        assertEquals(0.0, config.blockDefaults.sand);
        assertEquals(2.0, config.blockFactor("biomesoplenty:mud", List.of("minecraft:dirt")));
        assertEquals(1.8, config.blockFactor("minecraft:mud", List.of("#minecraft:dirt")));
        assertEquals(1.8, config.blockFactor("minecraft:mud", List.of("minecraft:dirt")));
        assertEquals(2.0, config.dimensionClimate("World A").wet);
        assertEquals(1.0, config.dimensionClimate("World A").dry);
        assertEquals(0.1, config.dimensionClimate("minecraft:the_end").dry);
        assertEquals(0.0, config.dimensionClimate("minecraft:the_nether").dry);
        assertEquals(0.0, config.dimensionClimate("unknown").wet);
        assertEquals(Climate.Const.MAX_WET, config.rain.rainWetCap);
        assertEquals(0.25, config.rain.thunderWetGain);
        assertEquals("follow_client", config.messageMode);
        assertEquals("zh_cn", config.serverLocale);
        config.messageMode = "server_only";
        assertTrue(config.saveAsync(dir, (message, error) -> { throw new AssertionError(error); }).join());
        config.messageMode = "";
        assertTrue(config.reload(dir, (message, error) -> { throw new AssertionError(error); }));
        assertEquals("server_only", config.messageMode);
    }

    // 未覆写的键保留玩家语言，缺失语言回退英文
    @Test
    void overridePriority() throws IOException {
        ServerI18n messages;

        Files.writeString(dir.resolve("dirtyshoe_messages.json"), """
            {"effect.dirtyshoe.wet":"custom", "effect.dirtyshoe.dry":"global"}
            """);
        Files.createDirectory(dir.resolve("dirtyshoe_messages"));
        Files.writeString(dir.resolve("dirtyshoe_messages/zh_cn.json"), """
            {"effect.dirtyshoe.wet":"自定义"}
            """);
        Files.createDirectory(dir.resolve("dirtyshoe_lang"));
        Files.writeString(dir.resolve("dirtyshoe_lang/zh_cn.json"), """
            {"dirtyshoe.command.reloaded":"已更新"}
            """);
        messages = ServerI18n.load(dir);
        assertEquals("已更新", messages.format("zh_cn", "dirtyshoe.command.reloaded"));
        assertEquals("自定义", messages.format("zh-CN", "effect.dirtyshoe.wet"));
        assertEquals("global", messages.format("zh_cn", "effect.dirtyshoe.dry"));
        assertEquals(ServerI18n.tr("zh_cn", "dirtyshoe.menu.current"), messages.format("zh_cn", "dirtyshoe.menu.current"));
        assertEquals("View current status", messages.format("unknown", "dirtyshoe.menu.current"));
    }

    // 岩浆压制常驻潮湿，手动效果到期恢复环境水花
    @Test
    void climateAndVisibility() {
        Climate climate = new Climate();
        RainSettings settings = new RainSettings();

        assertEquals(0.001, settings.rainWetDecay);
        settings.rainWetGain = 2.5;
        settings.rainWetCap = 2.0;
        settings.rainWetDecay = 0.5;
        climate.tick(0.25, false, true, false, false, false, 0.5, 3.0, 0.5, true, 0.0, settings);
        assertEquals(0, climate.automaticWet);
        assertEquals(0, climate.remaining(true));
        assertEquals(0.8, climate.automaticDry, 1e-8);
        climate.tick(0.25, false, false, false, false, false, 0.5, 3.0, 0.5, true, 0, settings);
        assertEquals(3.0, climate.automaticWet);
        assertEquals(0.4425, climate.snapshot().lavaProtection(), 1e-9);
        assertEquals(Climate.Const.PERMANENT, climate.remaining(true));
        assertEquals(2.0, climate.snapshot().rainBonus());
        assertTrue(climate.snapshot().valid());
        assertEquals(5, climate.wetParticleLevel());
        climate.wetCommand.set(1, 0.25, true);
        assertEquals(0, climate.wetParticleLevel());
        climate.tick(0.25, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, settings);
        assertFalse(climate.wetCommand.hideParticles);
        assertEquals(1.5, climate.automaticWet);
        assertEquals(0.75, climate.remaining(true));
        assertEquals(5, climate.wetParticleLevel());
    }

    // 天气沾灰倍率独立作用于行走结算
    @Test
    void weatherMultipliers() {
        PlayerSimulation simulation = new PlayerSimulation(new SoilState(0), new Climate(), 0);
        RainSettings settings = new RainSettings();

        settings.rainDirtMultiplier = 2.0;
        settings.thunderDirtMultiplier = 3.0;
        for (double rain : List.of(0.0, 0.5, 1.0)) {
            simulation.step(new PlayerSimulation.StepInput(0, 0, 0, true, false, false, false, false,
                true, true, true, 1.0, rain, 0.0, 0.0, settings, new ActionSettings(), 1.0, null, false, PlayerSimulation.RuntimeModifiers.Const.NONE));
            assertEquals(rain == 0.0 ? 1.0 : rain < 1.0 ? 2.0 : 3.0, simulation.currentMultiplier);
        }
    }

    // 按距离升档，松键后的惯性位移不延长水花
    @Test
    void walkingAndCoasting() {
        WetParticleModel model = new WetParticleModel();

        assertEquals(1, model.step(0.05, 0, 5, false, false, false, true));
        for (int i = 1; i <= 5; i++) {
            model.step(0.05, 0.2, 5, false, false, false, true);
            assertEquals(i, model.activity());
        }
        for (int i = 1; i <= 20; i++) {
            model.step(0.05, 1.0, 5, false, false, false, false);
            // 按空闲衰减步数计算当前预期档位
            assertEquals(5 - i / 4, model.activity());
        }
        assertEquals(0, model.step(0.05, 0.5, 5, false, false, false, false));
    }

    // 飞行悬停维持满额，入水或游泳立即清空
    @Test
    void hoveringAndSwimming() {
        WetParticleModel model = new WetParticleModel();

        for (int i = 1; i <= 6; i++) {
            model.step(0.05, 0.0, i, false, false, true, false);
            // 升档阶段的活跃度受模型上限约束
            assertEquals(Math.min(i, 5), model.activity());
        }
        assertEquals(0, model.step(0.05, 1, 5, true, false, true, true));
        assertEquals(0, model.activity());
        model.step(0.05, 1, 255, false, false, true, true);
        assertEquals(5, model.activity());
        assertEquals(0, model.step(0.05, 1, 5, false, true, true, true));
        assertEquals(0, model.activity());
    }

    // 内置标签先于名称，自定义标签和精确配置可以覆盖它
    @Test
    void surfaceTagPriority() {
        DirtyShoeConfig config = new DirtyShoeConfig();
        String id = "minecraft:mud";

        config.blockDefaults.glassIce = 0.07;
        for (String tag : List.of("dirtyshoe:transparent", "c:glass_blocks", "c:glass_panes", "forge:glass", "forge:glass_panes")) {
            assertEquals(0.07, config.blockFactor(id, List.of("dirtyshoe:rough", tag)));
        }
        assertEquals(config.blockDefaults.smooth, config.blockFactor(id, List.of("#dirtyshoe:smooth")));
        assertEquals(config.blockDefaults.mud, config.blockFactor("minecraft:glass", List.of("dirtyshoe:very_dirty")));
        assertEquals(config.blockDefaults.rough, config.blockFactor(id, List.of("dirtyshoe:rough")));
        assertEquals(config.blockDefaults.mud, config.blockFactor(id, List.of("other:tag")));
        config.blockTags.put("#custom:tag", 3.0);
        assertEquals(3, config.blockFactor(id, List.of("c:glass_blocks", "custom:tag")));
        config.blocks.put(id, 4.0);
        assertEquals(4, config.blockFactor(id, List.of("c:glass_blocks", "custom:tag")));
    }

    // 损坏配置不能部分覆盖现有对象
    @Test
    void brokenReloadPreservesConfig() throws IOException {
        DirtyShoeConfig config = new DirtyShoeConfig();
        RainSettings rain = config.rain;
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        boolean[] warned = {false};

        config.dirtRateMultiplier = 3;
        config.blocks.put("test:block", 2.0);
        Files.writeString(path, "{");
        assertFalse(config.reload(dir, (message, error) -> warned[0] = true));
        assertTrue(warned[0]);
        assertTrue(config.rain == rain);
        assertEquals(3, config.dirtRateMultiplier);
        assertEquals(2, config.blocks.get("test:block"));
        assertEquals("{", Files.readString(path));
    }

    // 随机缺失语言只能占用有限缓存，超长输入直接回退
    @Test
    void localeCacheBound() {
        int[] firstReads = {0};
        ServerI18n messages = new ServerI18n(path -> {
            if (path.endsWith("/random0.json")) firstReads[0]++;
            return null;
        });

        assertEquals("en_us", ServerI18n.normalizeLocale("a".repeat(ServerI18n.Const.MAX_LOCALE_LENGTH + 1)));
        for (int i = 0; i <= ServerI18n.Const.CACHE_LIMIT; i++) messages.format("random" + i, "key");
        messages.format("random0", "key");
        assertEquals(2, firstReads[0]);
    }

    // 短暂松键仍能用上一段的小数距离升档
    @Test
    void particleFractionSurvivesBriefIdle() {
        WetParticleModel model = new WetParticleModel();

        model.step(0.05, 0.39, 2, false, false, false, true);
        model.step(0.05, 0, 2, false, false, false, false);
        assertEquals(1, model.activity());
        model.step(0.05, 0.01, 2, false, false, false, true);
        assertEquals(2, model.activity());
    }

    // 空闲降级立即收敛历史步距，未越界的零头仍可用于下一档
    @Test
    void lowerParticleLevelClampsIdleDistanceOnlyAboveLimit() {
        WetParticleModel model = new WetParticleModel();

        model.step(0.01, 5, 5, false, false, false, true);
        model.step(0.01, 0, 1, false, false, false, false);
        model.step(0.01, 0, 5, false, false, false, true);
        assertEquals(WetParticleModel.Const.PER_LEVEL, model.activity());
        model = new WetParticleModel();
        model.step(0.01, 0.35, 5, false, false, false, true);
        model.step(0.01, 0, 2, false, false, false, false);
        model.step(0.01, 0.05, 5, false, false, false, true);
        assertEquals(2, model.activity());
    }
    // 旧配置补全所有当前字段且保留用户值，后续保存保留双语说明和磁盘修改
    @Test
    void legacyConfigMigratesAndCommentedEditsSurviveSaves() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config;
        DirtyShoeConfig loaded;
        String text;

        Files.writeString(path, "{\n// Legacy settings\n\"armorCheck\":false,\"dirtRateMultiplier\":2.5,"
            + "\"blockDefaults\":{\"mud\":3.5},\"rain\":{\"rainWetGain\":0.1}}");
        config = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        assertFalse(config.armorCheck);
        assertEquals(2.5, config.dirtRateMultiplier);
        assertEquals(3.5, config.blockDefaults.mud);
        assertEquals(0.1, config.rain.rainWetGain);
        text = Files.readString(path);
        assertTrue(text.contains("// Legacy settings"));
        for (String key : List.of("showHudEffects", "requireClientMod", "blockTags", "blocks", "dimensions",
                "dirtyWaterBiomes", "messageMode", "serverLocale", "thunderWetGain", "glassIce")) {
            assertTrue(text.contains("\"" + key + "\""), key);
        }
        Files.writeString(path, text.replace("\"dirtRateMultiplier\":2.5", "\"dirtRateMultiplier\": 4.0"));
        config.showHudEffects = false;
        config.save(dir);
        config.saveArmorCheck(dir, true);
        loaded = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        assertEquals(4.0, loaded.dirtRateMultiplier);
        assertFalse(loaded.showHudEffects);
        assertTrue(loaded.armorCheck);
        assertEquals(3.5, loaded.blockDefaults.mud);
        assertTrue(Files.readString(path).contains("// Legacy settings"));
        Files.writeString(path, "// Hand edited\n" + Files.readString(path).replace("\"dirtRateMultiplier\": 4.0", "\"dirtRateMultiplier\": 5.0"));
        assertTrue(config.reload(dir, (message, error) -> { throw new AssertionError(error); }));
        assertEquals(5.0, config.dirtRateMultiplier);
    }

    // 粒子密度按等级降低，飞行满额预算不受升档过程干扰
    @Test
    void particleDensityMatchesReducedBudget() {
        int emitted;
        WetParticleModel model;

        for (int level : new int[]{1, 3, 5}) {
            emitted = 0;
            model = new WetParticleModel();
            // 累加整个采样窗口实际发出的粒子预算
            for (int tick = 0; tick < 1200; tick++) emitted += model.step(0.05, 0, level, false, false, true, false);
            // 按有效等级换算整个采样窗口的粒子预算
            assertEquals(level * 200, emitted, 1);
            assertEquals(0, model.step(0.05, 0, level, true, false, true, false));
            assertEquals(0, model.activity());
        }
    }


    // 连续异步保存捕获独立快照，写盘仍保留外部修改及双语说明
    @Test
    void asyncSavesKeepCommentsAndUnrelatedDiskValues() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        DirtyShoeConfig loaded;

        Files.writeString(path, Files.readString(path).replace("\"dirtRateMultiplier\": 1.0", "\"dirtRateMultiplier\": 6.0"));
        config.showHudEffects = false;
        assertTrue(config.saveAsync(dir, (message, error) -> { throw new AssertionError(error); }).join());
        config.showHudEffects = true;
        assertTrue(config.saveAsync(dir, (message, error) -> { throw new AssertionError(error); }).join());
        assertTrue(config.saveArmorCheckAsync(dir, false, (message, error) -> { throw new AssertionError(error); }).join());
        loaded = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        assertEquals(6.0, loaded.dirtRateMultiplier);
        assertTrue(loaded.showHudEffects);
        assertFalse(loaded.armorCheck);
        assertTrue(Files.readString(path).contains("// Show wet and dry status icons."));
        assertTrue(Files.readString(path).contains("// 显示潮湿与干燥状态图标。"));
    }

    // 排队保存必须以前一次目标为基线，回到原值也属于有效修改
    @Test
    void consecutiveQueuedSavesReturnToOriginalValue() throws IOException {
        DirtyShoeConfig config = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        CompletableFuture<Void> release = new CompletableFuture<>();
        CompletableFuture<Boolean> first;
        CompletableFuture<Boolean> second;

        AtomicFiles.runIoAsync(() -> { release.join(); return null; });
        try {
            config.dirtRateMultiplier = 2;
            first = config.saveAsync(dir, (message, error) -> { throw new AssertionError(error); });
            config.dirtRateMultiplier = 1;
            second = config.saveAsync(dir, (message, error) -> { throw new AssertionError(error); });
        } finally {
            release.complete(null);
        }
        assertTrue(first.join());
        assertTrue(second.join());
        assertEquals(1, config.dirtRateMultiplier);
        assertEquals(1, DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); }).dirtRateMultiplier);
    }

    // 局部保存同样不能越过重载修订边界
    @Test
    void queuedArmorSaveCannotUndoReload() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        CompletableFuture<Void> release = new CompletableFuture<>();
        CompletableFuture<Boolean> save;
        String reloaded;

        AtomicFiles.runIoAsync(() -> { release.join(); return null; });
        try {
            save = config.saveArmorCheckAsync(dir, false, (message, error) -> { throw new AssertionError(error); });
            Files.writeString(path, "{\"armorCheck\":true,\"dirtRateMultiplier\":4}");
            assertTrue(config.reload(dir, (message, error) -> { throw new AssertionError(error); }));
            reloaded = Files.readString(path);
        } finally {
            release.complete(null);
        }
        assertFalse(save.join());
        assertTrue(config.armorCheck);
        assertEquals(reloaded, Files.readString(path));
    }

    // 映射与集合只合并本次增删，不恢复磁盘已删除的旧成员
    @Test
    void perKeyAndBiomeDifferencesPreserveExternalDeletions() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config = new DirtyShoeConfig();
        DirtyShoeConfig loaded;

        config.blocks.put("test:old", 2.0);
        config.save(dir);
        Files.writeString(path, "{\"armorCheck\":true,\"dirtyWaterBiomes\":[\"test:external\"]}");
        config.blocks.put("test:new", 3.0);
        config.dirtyWaterBiomes.remove("minecraft:swamp");
        config.dirtyWaterBiomes.add("test:new");
        config.save(dir);
        loaded = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        assertEquals(Map.of("test:new", 3.0), loaded.blocks);
        assertEquals(List.of("test:external", "test:new"), List.copyOf(loaded.dirtyWaterBiomes));
        loaded.dimensions.clear();
        loaded.save(dir);
        assertTrue(DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); }).dimensions.isEmpty());
    }

    // 严格语法拒绝重复键及宽松扩展，所有失败路径完整保留原文
    @Test
    void strictJsoncNeverRewritesInvalidDocuments() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config;

        for (String text : List.of("{\"armorCheck\":\"maybe\",\"armorCheck\":true}",
                "{\"armorCheck\":false,\"armorCheck\":true}", "{#garbage\n\"armorCheck\":false}",
                "{'armorCheck':false}", "{armorCheck:false}", "{\"armorCheck\":false}#garbage",
                "{\"rain\":{\"rainWetGain\":1,\"rainWetGain\":2}}", "{\"dirtRateMultiplier\":1e999}",
                "{\"dirtRateMultiplier\":01}", "{\"armorCheck\":true,}", "{\"dirtyWaterBiomes\":[\"a\",]}")) {
            Files.writeString(path, text);
            config = DirtyShoeConfig.load(dir, (message, error) -> {});
            assertTrue(config.armorCheck, text);
            assertFalse(config.saveAsync(dir, (message, error) -> {}).join(), text);
            assertFalse(config.saveArmorCheckAsync(dir, false, (message, error) -> {}).join(), text);
            assertEquals(text, Files.readString(path));
        }
    }

    // 长字符串、嵌套同名键和注释中的伪键均不会干扰精确定位
    @Test
    void longStringsAndHandwrittenCommentsSurviveEveryWritePath() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        String manual = "// 用户开头\n{\n// 保留标签说明\n\"blockTags\":{\"test:tag\":2},\n"
            + "// 保留长字符串\n\"custom\":\"" + "x".repeat(30000) + "\",\n"
            + "\"nested\":{\"armorCheck\":false},\n// 保留倍率说明\n\"dirtRateMultiplier\":1 // 保留行尾\n}\n";
        String migrated;
        DirtyShoeConfig config;

        Files.writeString(path, manual);
        config = DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); });
        assertEquals(Map.of("#test:tag", 2.0), config.blockTags);
        config.dirtRateMultiplier = 2;
        config.save(dir);
        migrated = Files.readString(path);
        for (String note : List.of("// 用户开头", "// 保留标签说明", "// 保留长字符串", "// 保留倍率说明", "// 保留行尾")) {
            assertTrue(migrated.contains(note));
        }
        assertTrue(migrated.contains("x".repeat(30000)));
        assertTrue(migrated.contains("\"nested\":{\"armorCheck\":false}"));
        Files.writeString(path, manual);
        config.saveArmorCheck(dir, false);
        migrated = Files.readString(path);
        assertTrue(migrated.startsWith(manual.substring(0, manual.lastIndexOf('}'))));
        assertTrue(migrated.contains("// Enable armor protection and dirt accumulation."));
        assertTrue(migrated.contains("// 启用护甲保护及护甲沾灰检测。"));
        assertFalse(DirtyShoeConfig.load(dir, (message, error) -> { throw new AssertionError(error); }).armorCheck);
    }

    // 完成较旧写盘后内存仍保留较新目标，后续完整保存不会倒退
    @Test
    void completedOlderSaveNeverRestoresItsSnapshot() throws Exception {
        DirtyShoeConfig config = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        DirtyShoeConfig disk;
        CompletableFuture<Void> releaseFirst = new CompletableFuture<>();
        CompletableFuture<Void> releaseSecond = new CompletableFuture<>();
        CompletableFuture<Boolean> first;
        CompletableFuture<Boolean> second;
        CompletableFuture<Boolean> third;

        AtomicFiles.runIoAsync(releaseFirst::join);
        try {
            config.dirtRateMultiplier = 2;
            first = config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); });
            AtomicFiles.runIoAsync(releaseSecond::join);
            config.dirtRateMultiplier = 3;
            second = config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); });
            releaseFirst.complete(null);
            assertTrue(first.get(10, TimeUnit.SECONDS));
            assertEquals(3, config.dirtRateMultiplier);
            config.showHudEffects = false;
            third = config.saveAsync(dir, (message, failure) -> { throw new AssertionError(failure); });
        } finally {
            releaseFirst.complete(null);
            releaseSecond.complete(null);
        }
        assertTrue(second.join());
        assertTrue(third.join());
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(3, config.dirtRateMultiplier);
        assertEquals(3, disk.dirtRateMultiplier);
        assertFalse(config.showHudEffects);
        assertFalse(disk.showHudEffects);
    }

    // 失败不推进基线，后续保存分别尊重保留修改与主动撤销
    @Test
    void failedSaveRetriesOnlyCurrentIntent() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        String healthy;
        DirtyShoeConfig config;
        DirtyShoeConfig disk;

        for (boolean revert : List.of(false, true)) {
            Files.writeString(path, "{\"dirtRateMultiplier\":1,\"showHudEffects\":true}");
            config = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
            healthy = Files.readString(path);
            config.dirtRateMultiplier = 2;
            Files.writeString(path, "{");
            assertFalse(config.saveAsync(dir, (message, failure) -> {}).join());
            Files.writeString(path, healthy);
            if (revert) config.dirtRateMultiplier = 1;
            config.showHudEffects = false;
            config.save(dir);
            disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
            assertEquals(revert ? 1 : 2, config.dirtRateMultiplier);
            assertEquals(config.dirtRateMultiplier, disk.dirtRateMultiplier);
            assertFalse(config.showHudEffects);
            assertFalse(disk.showHudEffects);
        }
    }

    // 局部写盘仅推进护甲基线，随后完整保存保留外部倍率
    @Test
    void armorCommitCannotImportExternalRateIntoBaseline() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        DirtyShoeConfig config = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        DirtyShoeConfig disk;

        Files.writeString(path, Files.readString(path).replace("\"dirtRateMultiplier\": 1.0", "\"dirtRateMultiplier\": 6.0"));
        config.saveArmorCheck(dir, false);
        config.showHudEffects = false;
        config.save(dir);
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(1, config.dirtRateMultiplier);
        assertEquals(6, disk.dirtRateMultiplier);
        assertFalse(disk.armorCheck);
        assertFalse(disk.showHudEffects);
    }

    // 单行密集维度对象补项时按已记录的行位置处理，避免反向重复扫描
    @Test
    @Timeout(20)
    void denseSingleLineDimensionsRemainEditable() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        StringBuilder source = new StringBuilder("{\"dimensions\":{");
        DirtyShoeConfig config;
        DirtyShoeConfig disk;

        for (int index = 0; index < 20000; index++) {
            if (index > 0) source.append(',');
            source.append('"').append("x:dimension_").append(index).append("\":{\"wet\":0}");
        }
        Files.writeString(path, source.append("}}").toString());
        config = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        for (DimensionClimate climate : config.dimensions.values()) climate.dry = 0.5;
        config.save(dir);
        disk = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        assertEquals(20000, disk.dimensions.size());
        assertTrue(disk.dimensions.values().stream().allMatch(climate -> climate.dry == 0.5));
        assertTrue(Files.readString(path).contains("// Persistent dry intensity."));
    }

    // 自定义维度与根对象同名时仍按字段深度生成强度说明
    @Test
    void dimensionNamedDimensionsGetsClimateFieldDescriptions() throws IOException {
        Path path = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        String saved;
        DirtyShoeConfig config;

        Files.writeString(path, "{\"dimensions\":{\"dimensions\":{}}}");
        config = DirtyShoeConfig.load(dir, (message, failure) -> { throw new AssertionError(failure); });
        config.dimensions.get("dimensions").dry = 0.5;
        config.dimensions.get("dimensions").wet = 0.5;
        config.save(dir);
        saved = Files.readString(path);
        assertTrue(saved.contains("// Persistent dry intensity.\n"));
        assertTrue(saved.contains("// 常驻干燥强度。\n"));
        assertTrue(saved.contains("// Persistent wet intensity.\n"));
        assertTrue(saved.contains("// 常驻潮湿强度。\n"));
    }
}
