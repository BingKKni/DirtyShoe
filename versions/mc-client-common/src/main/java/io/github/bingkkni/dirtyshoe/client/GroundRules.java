package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.storage.ConfigEditorModel;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.server.GroundFactors;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.world.level.block.state.BlockState;
import org.slf4j.Logger;

// 单边地表沾灰倍率解析器，按自定义配置、方块标签与内置材质名称依次查找并缓存结果
public final class GroundRules {
    private final Path configDir;
    final DirtyShoeConfig config;
    private final GroundFactors factorCache;
    private final Logger log;

    // 使用加载器指定的目录和日志，配置重读时保持引用稳定
    public GroundRules(Path configDir, Logger log) {
        this.configDir = configDir;
        this.log = log;
        config = DirtyShoeConfig.load(configDir, log::warn);
        factorCache = new GroundFactors(config);
    }

    // 获取配置中的护甲沾灰开关默认值
    public boolean armorCheck() {
        return config.armorCheck;
    }

    // 获取配置中的虚拟状态图标显示开关
    public boolean showHudEffects() {
        return config.showHudEffects;
    }

    // 获取配置中的全局脏污速率倍率
    public double dirtRateMultiplier() {
        return config.dirtRateMultiplier;
    }

    // 获取配置中视为浑水的生物群系 ID 集合
    public Set<String> dirtyWaterBiomes() {
        return config.dirtyWaterBiomes;
    }

    // 获取配置中的动作清洗与浸染倍率设置
    public DirtyShoeConfig.ActionSettings actions() {
        return config.actions;
    }

    // 为主菜单和世界内配置界面创建隔离草稿
    ConfigEditorModel editor() {
        return new ConfigEditorModel(config);
    }

    // 只有原子保存成功后才在客户端线程丢弃旧倍率
    CompletableFuture<Boolean> save(ConfigEditorModel editor, Executor mainThread) {
        return editor.save(configDir, mainThread).thenApplyAsync(saved -> {
            if (saved) invalidateCache();
            return saved;
        }, mainThread);
    }

    // 异步持久化护甲沾灰开关配置
    public CompletableFuture<Boolean> saveArmorCheckAsync(boolean enabled) {
        return config.saveArmorCheckAsync(configDir, enabled, log::warn);
    }

    // 重读配置文件并清空方块倍率缓存（供资源重载时调用）
    public void reload() {
        config.reload(configDir, log::warn);
        factorCache.clear();
    }

    // 清空方块倍率缓存（资源重载或重进服务器标签更新后调用）
    public void invalidateCache() {
        factorCache.clear();
    }

    // 与服务端使用完全相同的标签和配置解析路径
    public double factor(BlockState state) {
        return factorCache.factor(state);
    }
}
