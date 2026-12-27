package io.github.bingkkni.dirtyshoe.core.storage;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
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

    public boolean armorCheck = true;
    public boolean showHudEffects = true;
    public double dirtRateMultiplier = 1.0;
    public boolean requireClientMod = false;
    public Map<String, Double> blocks = new LinkedHashMap<>();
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
    public DirtyShoeConfig reload(Path configDir, BiConsumer<String, Throwable> warning) {
        DirtyShoeConfig fresh = load(configDir, warning);

        this.armorCheck = fresh.armorCheck;
        this.showHudEffects = fresh.showHudEffects;
        this.dirtRateMultiplier = fresh.dirtRateMultiplier;
        this.requireClientMod = fresh.requireClientMod;
        this.blocks = fresh.blocks;
        this.dirtyWaterBiomes = fresh.dirtyWaterBiomes;
        return this;
    }

    // 规范化缺失集合与非法倍率，保证运行期字段始终合法
    private void sanitize() {
        if (blocks == null) blocks = new LinkedHashMap<>();
        if (dirtyWaterBiomes == null) dirtyWaterBiomes = new LinkedHashSet<>(Const.DEFAULT_DIRTY_BIOMES);
        // 非有限数值回退基准倍率，其余钳制在安全区间
        dirtRateMultiplier = Double.isFinite(dirtRateMultiplier)
            ? SurfaceRules.clampFactor(dirtRateMultiplier)
            : 1.0;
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
