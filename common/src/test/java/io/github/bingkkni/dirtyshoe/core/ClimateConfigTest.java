package io.github.bingkkni.dirtyshoe.core;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.physics.WetParticleModel;
import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.DimensionClimate;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.RainSettings;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 验证配置持久化、环境叠加及水花预算
class ClimateConfigTest {
    @TempDir
    Path dir;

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
        assertEquals(0.65, config.dimensionClimate("minecraft:the_nether").dry);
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

    // 常驻潮湿与岩浆合成，手动效果到期恢复环境水花
    @Test
    void climateAndVisibility() {
        Climate climate = new Climate();
        RainSettings settings = new RainSettings();

        settings.rainWetGain = 2.5;
        settings.rainWetCap = 2.0;
        settings.rainWetDecay = 0.5;
        climate.tick(0.25, false, true, false, 0.5, 3.0, 0.5, true, 0.0, settings);
        assertEquals(3.0, climate.automaticWet);
        assertEquals(0.575, climate.automaticDry, 1e-8);
        assertEquals(Climate.Const.PERMANENT, climate.remaining(true));
        assertEquals(2.0, climate.snapshot().rainBonus());
        assertTrue(climate.snapshot().valid());
        assertEquals(5, climate.wetParticleLevel());
        climate.wetCommand.set(1, 0.25, true);
        assertEquals(0, climate.wetParticleLevel());
        climate.tick(0.25, false, false, false, 0.0, 0.0, 0.0, true, 0.0, settings);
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
                true, true, true, 1.0, rain, 0.0, 0.0, settings, 1.0, null));
            assertEquals(rain == 0.0 ? 1.0 : rain < 1.0 ? 2.0 : 3.0, simulation.currentMultiplier);
        }
    }

    // 按距离升档，松键后的惯性位移不延长水花
    @Test
    void walkingAndCoasting() {
        WetParticleModel model = new WetParticleModel();

        assertEquals(1, model.step(0.05, 0, 5, false, false, false, true));
        for (int i = 1; i <= 10; i++) {
            model.step(0.05, 0.2, 5, false, false, false, true);
            assertEquals(i, model.activity());
        }
        for (int i = 1; i <= 40; i++) {
            model.step(0.05, 1.0, 5, false, false, false, false);
            assertEquals(10 - i / 4, model.activity());
        }
        assertEquals(0, model.step(0.05, 0.5, 5, false, false, false, false));
    }

    // 飞行悬停维持满额，入水或游泳立即清空
    @Test
    void hoveringAndSwimming() {
        WetParticleModel model = new WetParticleModel();

        for (int i = 1; i <= 6; i++) {
            model.step(0.05, 0.0, i, false, false, true, false);
            assertEquals(Math.min(i, 5) * 2, model.activity());
        }
        assertEquals(0, model.step(0.05, 1, 5, true, false, true, true));
        assertEquals(0, model.activity());
        model.step(0.05, 1, 255, false, false, true, true);
        assertEquals(10, model.activity());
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

        model.step(0.05, 0.39, 1, false, false, false, true);
        model.step(0.05, 0, 1, false, false, false, false);
        assertEquals(1, model.activity());
        model.step(0.05, 0.01, 1, false, false, false, true);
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
        model.step(0.01, 0, 1, false, false, false, false);
        model.step(0.01, 0.05, 5, false, false, false, true);
        assertEquals(2, model.activity());
    }
}
