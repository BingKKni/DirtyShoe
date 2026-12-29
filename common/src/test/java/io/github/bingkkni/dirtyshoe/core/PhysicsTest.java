package io.github.bingkkni.dirtyshoe.core;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.RainSettings;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 验证沾染、清洗、气候与地表规则
class PhysicsTest {
    // 常驻强度在网络和扩展存档中无损往返，反序列化拒绝越界及非有限值
    @Test
    void dimensionStrengthRoundTripAndBounds() throws IOException {
        byte[] encoded;
        Climate climate = new Climate();
        Climate.Snapshot snapshot;
        DirtyShoeProtocol.SelfState state;
        DirtyShoeCodec.PlayerPersistenceData saved;
        ByteArrayOutputStream raw = new ByteArrayOutputStream();

        climate.tick(0.1, false, false, false, 0, 0.1, 0.2, true, 0, new RainSettings());
        snapshot = climate.snapshot();
        assertEquals(0.1, snapshot.dimensionWetValue());
        assertEquals(0.2, snapshot.dimensionDryValue());
        state = (DirtyShoeProtocol.SelfState) DirtyShoeProtocol.decodeServer(DirtyShoeProtocol.encode(
            new DirtyShoeProtocol.SelfState(snapshot, 1, 1, 1, true)));
        assertEquals(snapshot, state.climate());
        saved = DirtyShoeCodec.PlayerPersistenceData.capture(new SoilState(0), climate);
        assertEquals(snapshot, DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.encodePlayerData(saved)).climate());
        try (var out = new DataOutputStream(raw)) {
            DirtyShoeCodec.writeClimate(out, snapshot);
        }
        for (double invalid : List.of(-0.1, Climate.Const.MAX_WET + 1, Double.NaN, Double.POSITIVE_INFINITY)) {
            encoded = raw.toByteArray();
            // 从扩展气候尾部定位维度潮湿强度
            ByteBuffer.wrap(encoded).putDouble(encoded.length - 2 * Double.BYTES - 2 - Double.BYTES, invalid);
            try (var in = new DataInputStream(new ByteArrayInputStream(encoded))) {
                assertThrows(IOException.class, () -> DirtyShoeCodec.readClimate(in));
            }
        }
        for (double invalid : List.of(-0.1, 1.1, Double.NaN, Double.NEGATIVE_INFINITY)) {
            encoded = raw.toByteArray();
            // 从扩展气候尾部定位维度干燥强度
            ByteBuffer.wrap(encoded).putDouble(encoded.length - Double.BYTES - 2 - Double.BYTES, invalid);
            try (var in = new DataInputStream(new ByteArrayInputStream(encoded))) {
                assertThrows(IOException.class, () -> DirtyShoeCodec.readClimate(in));
            }
        }
    }
    // 较弱维度潮湿不能把离水后的有限手动效果误显示为永久
    @Test
    void weakDimensionWetRetainsManualCountdownAfterWater() {
        Climate climate = new Climate();
        RainSettings settings = new RainSettings();

        climate.tick(0.25, true, false, false, 0, 0.1, 0, true, 0, settings);
        climate.wetCommand.set(3, 30, false);
        climate.tick(0.1, false, false, false, 0, 0.1, 0, true, 0, settings);
        assertEquals(29.9, climate.remaining(true), 1e-8);
        climate.tick(0.1, false, false, false, 0, 0.1, 0, true, 0, settings);
        assertEquals(29.8, climate.remaining(true), 1e-8);
    }

    // 离浆残留与较弱维度干燥叠加时显示手动倒计时，常驻无手动仍为永久
    @Test
    void weakDimensionDryRetainsManualCountdownAfterLava() {
        Climate climate = new Climate();
        RainSettings settings = new RainSettings();

        climate.tick(10, false, true, false, 0, 0, 0.1, true, 0, settings);
        climate.dryCommand.set(4, 30, false);
        for (int tick = 1; tick <= 5; tick++) {
            climate.tick(0.1, false, false, false, 0, 0, 0.1, true, 0, settings);
            // 手动效果按真实经过时间扣减
            assertEquals(30 - tick * 0.1, climate.remaining(false), 1e-8);
        }
        for (double dimension : List.of(0.6, 0.8)) {
            climate.clear();
            climate.tick(10, false, true, false, 0, 0, dimension, true, 0, settings);
            climate.tick(0.1, false, false, false, 0, 0, dimension, true, 0, settings);
            assertEquals(Climate.Const.PERMANENT, climate.remaining(false));
        }
    }
    // 岩浆防护饱和时无法通过合成强度区分常驻干燥维度
    @Test
    void saturatedLavaPreservesDimensionDryAcrossSnapshots() throws IOException {
        Climate climate = new Climate();
        Climate restored = new Climate();
        RainSettings settings = new RainSettings();
        Climate.Snapshot snapshot;
        DirtyShoeProtocol.SelfState state;
        DirtyShoeCodec.PlayerPersistenceData data;

        climate.tick(20, false, true, false, 0, 0, 0.5, false, 0, settings);
        climate.tick(0.01, false, false, false, 0, 0, 0.5, false, 0, settings);
        snapshot = climate.snapshot();
        assertFalse(snapshot.wasLava());
        assertTrue(snapshot.dimensionDry());
        assertEquals(1.0, snapshot.lavaProtection());
        restored.restore(snapshot);
        assertEquals(Climate.Const.PERMANENT, restored.remaining(false));
        state = (DirtyShoeProtocol.SelfState) DirtyShoeProtocol.decodeServer(DirtyShoeProtocol.encode(
            new DirtyShoeProtocol.SelfState(snapshot, 1, 1, 1, true)));
        assertEquals(snapshot, state.climate());
        restored.restore(state.climate());
        assertEquals(Climate.Const.PERMANENT, restored.remaining(false));
        data = DirtyShoeCodec.PlayerPersistenceData.capture(new SoilState(1), restored);
        assertEquals(snapshot, DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.encodePlayerData(data)).climate());
    }

    // 入水后的永久环境优先于同等级手动效果，仅更强效果展示倒计时
    @Test
    void permanentWaterBeatsEqualManualWet() {
        Climate climate = new Climate();
        RainSettings settings = new RainSettings();

        climate.wetCommand.set(3, 30, false);
        climate.tick(0.01, true, false, false, 0, 0, 0, false, 0, settings);
        assertEquals(Climate.Const.PERMANENT, climate.remaining(true));
        climate.wetCommand.set(4, 30, false);
        climate.refresh();
        assertEquals(30, climate.remaining(true));
    }

    // 汇总图层浓度用于比较清洗效果
    private static double totalDepth(SoilLayer layer) {
        double sum = 0.0;

        // 累加各像素残留的污渍浓度
        for (float depth : layer.depth) sum += depth;
        return sum;
    }

    // 关闭护甲检查时绕过装备并保留其原有污渍
    @Test
    void armorToggleBypassesEquipmentAndRestoresItsExistingSoil() {
        SoilState s = new SoilState(42L);
        boolean[] mask = new boolean[LegPixel.Const.COUNT];

        s.boots = new SoilLayer();
        s.leggings = new SoilLayer();
        Arrays.fill(s.outer.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
        s.boots.hit(0, 0, true);
        assertSame(s.boots, s.target(0));
        s.armorCheck = false;
        assertSame(s.outer, s.target(0));
        assertSame(s.outer, s.exposed(0));
        assertEquals(List.of(s.outer, s.inner), s.layers());
        s.walk(32000, 1);
        Arrays.fill(mask, true);
        s.stain(mask, 0.5, 0.8, 0x617b64);
        s.shake();
        new SoilState.WashSession(42L).wash(s.layers(), mask, 0.5, 0.05);
        assertEquals(0.3, s.boots.depth[0], 1e-6);
        assertEquals(0, s.leggings.concentration());
        assertTrue(s.outer.concentration() > 0);
        s.outer.clear();
        s.inner.clear();
        s.rightOuter = false;
        assertSame(s.inner, s.target(0));
        s.armorCheck = true;
        assertSame(s.boots, s.target(0));
        assertSame(s.boots, s.exposed(0));
        assertEquals(4, s.layers().size());
    }

    // 天气按共享时钟推进并在边界处限制增量
    @Test
    void weatherUsesFiveTickClockAcrossBoundariesAndCaps() {
        Climate c = new Climate();

        c.tick(0.20, false, false, false, 0.75, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0, c.wet);
        c.tick(0.05, false, false, false, 0.75, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.03, c.wet, 1e-8);
        c.tick(0.15, false, false, false, 0.75, 0.0, 0.0, true, 0.0, new RainSettings());
        c.tick(0.10, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.015, c.wet, 1e-8);
        c.tick(10.0, false, false, false, 0.75, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(1.0, c.wet, 1e-8);
        c.tick(2.0, false, false, false, 1.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(1.25, c.wet, 1e-8);
        c.tick(0.25, false, false, false, 0.75, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(1.235, c.wet, 1e-8);
        c.tick(5.0, false, false, false, 0.75, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(1.0, c.wet, 1e-8);
        c.tick(20.0, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.0, c.wet, 1e-8);
    }

    // 静止时降低天气变化和离水衰减速率
    @Test
    void stationaryRatesAreThirtyPercentIncludingWaterResidue() {
        Climate c = new Climate();
        Climate thunder = new Climate();

        c.tick(0.25, false, true, false, 0.75, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.009, c.wet, 1e-8);
        assertEquals(0.045, c.dry, 1e-8);
        c.tick(0.25, false, false, false, 0.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.0045, c.wet, 1e-8);
        assertEquals(0.036, c.dry, 1e-8);
        c.tick(0.25, true, false, false, 0.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.0, c.dry, 1e-8);
        c.tick(0.05, false, false, false, 0.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.75, c.wet, 1e-8);
        c.tick(10.0, false, false, false, 0.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.5, c.wet, 1e-8);
        thunder.tick(0.25, false, false, false, 1.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.012, thunder.wet, 1e-8);
    }

    // 潮湿加成与干燥减免应适配不同地面倍率
    @Test
    void wetGroundFormulaMatchesExamplesAndAllSurfaceTypes() {
        Climate c = new Climate();

        c.wetCommand.set(2, Climate.Const.PERMANENT, false);
        c.refresh();
        assertEquals(1.825, c.ordinaryMultiplier(1.1), 1e-8);
        assertEquals(1.75, c.ordinaryMultiplier(1.0), 1e-8);
        assertEquals(1.375, c.ordinaryMultiplier(0.5), 1e-8);
        c.wetCommand.set(5, Climate.Const.PERMANENT, false);
        c.refresh();
        assertEquals(4.09375, c.ordinaryMultiplier(1.1), 1e-8);
        c.dryCommand.set(2, Climate.Const.PERMANENT, false);
        c.refresh();
        assertEquals(4.09375 * 0.5, c.ordinaryMultiplier(1.1), 1e-8);
        c.wetCommand.set(0, 0, false);
        c.dryCommand.set(0, 0, false);
        c.refresh();
        assertEquals(1.1, c.ordinaryMultiplier(1.1), 1e-8);
        assertEquals(0.5, c.ordinaryMultiplier(0.5), 1e-8);
    }

    // 随机清洗分散淡化像素并保留浮尘占比
    @Test
    void randomCleaningFadesScatteredPixelsAndPreservesLooseProportion() {
        int changed = 0;
        long version;
        boolean late = false;
        SoilLayer layer = new SoilLayer();
        boolean[] mask = new boolean[LegPixel.Const.COUNT];
        SoilState.WashSession wash = new SoilState.WashSession(42L);

        for (int i = 0; i < 100; i++) {
            layer.hit(i, 0, true);
            mask[i] = true;
        }
        version = layer.version;
        assertEquals(0, wash.wash(List.of(layer), mask, 0.5, 0.05));
        assertEquals(28.5, totalDepth(layer), 1e-5);
        for (int i = 0; i < 100; i++) {
            if (layer.depth[i] < 0.29f) {
                changed++;
                late |= i >= 50;
            }
            assertTrue(layer.dirty(i));
            assertEquals(0.3, layer.loose[i] / layer.depth[i], 1e-6);
        }
        assertEquals(30, changed);
        assertTrue(late);
        assertTrue(layer.version > version);
    }

    // 按像素选择保护层，短距离移动应累计预算
    @Test
    void layerPriorityIsLocalAndSmallTravelAccumulates() {
        SoilLayer outer = new SoilLayer();
        SoilLayer inner = new SoilLayer();
        boolean[] mask = new boolean[LegPixel.Const.COUNT];
        SoilState.WashSession wash = new SoilState.WashSession(42L);

        outer.hit(0, 0, true);
        inner.hit(0, 0, true);
        inner.hit(1, 0, true);
        mask[0] = true;
        mask[1] = true;
        wash.wash(List.of(outer, inner), mask, 0.2, 0.05);
        assertEquals(0.3, outer.depth[0], 1e-6);
        wash.wash(List.of(outer, inner), mask, 0.3, 0.05);
        assertEquals(0.3, inner.depth[0], 1e-6);
        for (int n = 0; n < 3; n++) wash.wash(List.of(outer, inner), mask, 0.5, 0.05);
        assertTrue(outer.dirty(0));
        assertTrue(inner.depth[1] < 0.3f);
        assertEquals(0.3, inner.depth[0], 1e-6);
    }

    // 岩浆只清洗接触范围内的污渍
    @Test
    void lavaWashesTenPixelsInTwoBlocksWithoutTouchingDrySkin() {
        SoilLayer layer = new SoilLayer();
        boolean[] wet = new boolean[LegPixel.Const.COUNT];
        SoilState.WashSession wash = new SoilState.WashSession(1L);

        for (int i = 0; i < 11; i++) layer.hit(i, 0, true);
        Arrays.fill(wet, 0, 10, true);
        assertEquals(0, wash.wash(List.of(layer), wet, 0.0, 0.30));
        assertEquals(0, wash.wash(List.of(layer), wet, 0.5, 0.30));
        assertEquals(2.1, totalDepth(layer) - layer.depth[10], 1e-6);
        for (int i = 0; i < 3; i++) wash.wash(List.of(layer), wet, 0.5, 0.30);
        assertTrue(layer.dirty(10));
        assertEquals(0.0, layer.coverage(i -> wet[i]));
    }

    // 清水按固定基准累计小数预算，不逐步向上取整
    @Test
    void waterUsesFractionalFixedBudgetAndNeverRoundsEveryStepUp() {
        SoilLayer layer = new SoilLayer();
        boolean[] wet = new boolean[LegPixel.Const.COUNT];
        SoilState.WashSession wash = new SoilState.WashSession(2L);

        for (int i = 0; i < 10; i++) {
            layer.hit(i, 0, true);
            wet[i] = true;
        }
        assertEquals(0, wash.wash(List.of(layer), wet, 0.5, 0.05));
        assertEquals(0, wash.wash(List.of(layer), wet, 0.5, 0.05));
        assertEquals(2.7, totalDepth(layer), 1e-6);
        for (int n = 0; n < 18; n++) wash.wash(List.of(layer), wet, 0.5, 0.05);
        assertEquals(0.0, layer.concentration());
    }

    // 优先洗净外层再扣减被遮挡的内层污渍
    @Test
    void cleaningStartsOutsideAndPreservesCoveredInnerLayerUntilBudgetReachesIt() {
        SoilLayer outer = new SoilLayer();
        SoilLayer inner = new SoilLayer();
        boolean[] mask = new boolean[LegPixel.Const.COUNT];

        outer.hit(0, 0, true);
        inner.hit(0, 0, true);
        mask[0] = true;
        new SoilState.WashSession(3L).wash(List.of(outer, inner), mask, 0.5, 0.5);
        assertFalse(outer.dirty(0));
        assertTrue(inner.dirty(0));
    }

    // 降雨和残留湿度取最大值并连续衰减
    @Test
    void rainAndWetnessTakeMaximumAndDecayContinuously() {
        Climate c = new Climate();

        c.tick(0.05, true, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        c.tick(0.05, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.75, c.wet, 1e-8);
        c.tick(3.0, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.5, c.wet, 1e-8);
        c.tick(12.0, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.3, c.wet, 1e-8);
        c.tick(1.0, false, false, false, 1.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.3 - 0.3 / 45.0, c.wet, 1e-8);
        c.tick(7.0, false, false, false, 1.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(1.25, c.wet, 1e-8);
        assertEquals(3.8125, c.ordinaryMultiplier(1.0), 1e-8);
        assertEquals(0.35, Climate.decay(12.0, 0.75), 1e-8);
    }

    // 显示取整不能改变下界干燥和手动效果的强度比较
    @Test
    void displayRoundingDoesNotQuantizeTheNetherOrManualComparison() {
        Climate c = new Climate();

        c.tick(0.05, false, false, false, 0.0, 0.0, 0.65, true, 0.0, new RainSettings());
        assertEquals(3, Climate.level(c.dry));
        assertEquals(0.35, c.ordinaryMultiplier(1.0), 1e-8);
        c.dryCommand.set(3, Climate.Const.PERMANENT, false);
        c.refresh();
        assertEquals(0.25, c.ordinaryMultiplier(1.0), 1e-8);
        c.wetCommand.set(5, Climate.Const.PERMANENT, false);
        c.dryCommand.set(2, Climate.Const.PERMANENT, false);
        c.tick(0.05, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(1.90625, c.ordinaryMultiplier(1.0), 1e-8);
        c.dryCommand.set(255, Climate.Const.PERMANENT, false);
        c.refresh();
        assertEquals(0.0, c.ordinaryMultiplier(1.0));
    }

    // 被环境遮盖的手动效果独立计时并可重新显现
    @Test
    void hiddenManualEffectKeepsItsOwnCountdownAndReturnsAfterEnvironmentWeakens() {
        Climate c = new Climate();

        c.wetCommand.set(2, 120.0, false);
        c.tick(8.0, false, false, false, 1.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(1.25, c.wet);
        assertEquals(112.0, c.wetCommand.remaining);
        c.tick(0.05, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        c.tick(20.0, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.5, c.wet);
        assertEquals(2, c.wetCommand.level);
        c.tick(100.0, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0, c.wetCommand.level);
        assertEquals(0.0, c.wet);
    }

    // 岩浆逐步积累防护，入水后加快消退
    @Test
    void lavaBuildsGraduallyAndWaterQuenchesIt() {
        Climate c = new Climate();

        c.tick(0.20, false, true, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(1.0, c.ordinaryMultiplier(1.0));
        c.tick(0.05, false, true, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.85, c.ordinaryMultiplier(1.0), 1e-8);
        c.tick(1.5, false, true, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(1.0, c.dry, 1e-8);
        c.tick(0.25, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.97, c.dry, 1e-8);
        c.tick(0.25, true, false, true, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.845, c.dry, 1e-8);
        c.tick(1.75, true, false, true, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.0, c.dry, 1e-8);
    }

    // 逐次命中增浓递减，护甲达到保护阈值后才向内渗透
    @Test
    void hitsDarkenByThirtyTwentyTwentyThenFiveAndArmorProtectsUntilSeventy() {
        SoilState state = new SoilState(42L);

        state.boots = new SoilLayer();
        for (int n = 0; n < 2; n++) {
            assertSame(state.boots, state.target(0));
            state.target(0).hit(0, 0, true);
        }
        assertEquals(0.5, state.boots.depth[0], 1e-6);
        state.target(0).hit(0, 0, true);
        assertEquals(0.7, state.boots.depth[0], 1e-6);
        assertSame(state.inner, state.target(0));
        state.boots.hit(0, 0, true);
        assertEquals(0.75, state.boots.depth[0], 1e-6);
        for (int n = 0; n < 100; n++) state.boots.hit(0, 0, true);
        assertEquals(0.95, state.boots.depth[0], 1e-6);
    }

    // 跳跃不能抖落黏附灰尘与浑水沉积
    @Test
    void jumpingCannotRemoveAdheredDustOrSwampStains() {
        SoilLayer l = new SoilLayer();

        l.hit(0, 0, true);
        l.hit(1, 0x304c23, false);
        for (int n = 0; n < 10000; n++) l.shake();
        assertEquals(0.21, l.depth[0], 1e-5);
        assertEquals(0.3, l.depth[1], 1e-6);
    }

    // 浑水局部覆盖受限且不会洗掉更重的污渍
    @Test
    void swampCoverageIsCappedLocallyAndExistingHigherCoverageIsNotWashedAway() {
        SoilState s = new SoilState(1L);
        boolean[] mask = new boolean[LegPixel.Const.COUNT];

        Arrays.fill(mask, 0, 100, true);
        for (int n = 0; n < 100; n++) s.stain(mask, 0.08, 0.5, 0x617b64);
        assertEquals(0.5, s.inner.coverage(i -> mask[i]), 1e-8);
        assertEquals(0.0, s.inner.coverage(i -> !mask[i]));
        for (int n = 0; n < 100; n++) s.stain(mask, 0.08, 0.8, 0x617b64);
        assertEquals(0.8, s.inner.coverage(i -> mask[i]), 1e-8);
        for (int n = 0; n < 10; n++) s.stain(mask, 0.08, 0.5, 0x617b64);
        assertEquals(0.8, s.inner.coverage(i -> mask[i]), 1e-8);
    }

    // 指令独立调整覆盖范围与浓度
    @Test
    void commandsKeepCoverageAndConcentrationIndependent() {
        SoilState s = new SoilState(1L);

        s.setCoverage(0.5);
        assertEquals(0.5, s.inner.coverage(i -> true));
        assertEquals(0.3, s.inner.concentration(), 1e-6);
        assertTrue(s.setConcentration(0.9));
        assertEquals(0.5, s.inner.coverage(i -> true));
        assertEquals(0.9, s.inner.concentration(), 1e-6);
        s.setCoverage(0.0);
        assertFalse(s.setConcentration(0.3));
    }

    // 干净入水后新沾的灰尘仍应参与清洗
    @Test
    void waterCanWashDustThatArrivesAfterEnteringWithCleanSkin() {
        SoilLayer l = new SoilLayer();
        boolean[] mask = new boolean[LegPixel.Const.COUNT];
        SoilState.WashSession wash = new SoilState.WashSession(4L);

        mask[0] = true;
        wash.observe(List.of(l), mask);
        wash.wash(List.of(l), mask, 0.5, 0.05);
        l.hit(0, 0, true);
        for (int n = 0; n < 20; n++) wash.wash(List.of(l), mask, 0.5, 0.05);
        assertFalse(l.dirty(0));
    }

    // 原色影响附着率但不能重分类既有污渍
    @Test
    void sourceColorsControlAdhesionWithoutReclassifyingDirtyPixels() {
        assertEquals(1.08, SoilLayer.colorMultiplier(0xffffffff));
        assertEquals(1.08, SoilLayer.colorMultiplier(0xfff5f5dc));
        assertEquals(0.86, SoilLayer.colorMultiplier(0xff151515));
        assertEquals(0.86, SoilLayer.colorMultiplier(0xff6b4423));
        assertEquals(1.0, SoilLayer.colorMultiplier(0xffe8b98c));
    }

    // 积雪按活跃系数衰减，显示按标准步长折算
    @Test
    void snowAndPowderSnowWetnessDecayAlignsWithFiveTickClock() {
        Climate c = new Climate();
        Climate still = new Climate();

        c.tick(0.05, false, false, false, 0.0, 0.0, 0.0, true, 0.5, new RainSettings());
        assertEquals(0.5, c.wet, 1e-8);
        assertEquals(2, Climate.level(c.wet));
        assertEquals(Climate.Const.PERMANENT, c.remaining(true), 1e-8);
        c.tick(0.20, false, false, false, 0.0, 0.0, 0.0, true, 0.3, new RainSettings());
        assertEquals(0.475, c.wet, 1e-8);
        assertEquals(Climate.Const.PERMANENT, c.remaining(true), 1e-8);
        c.tick(2.0, false, false, false, 0.0, 0.0, 0.0, true, 0.3, new RainSettings());
        assertEquals(0.3, c.wet, 1e-8);
        assertEquals(Climate.Const.PERMANENT, c.remaining(true), 1e-8);
        c.tick(1.0, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.2, c.wet, 1e-8);
        assertEquals(2.0, c.remaining(true), 1e-8);
        c.tick(2.0, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.0, c.wet, 1e-8);
        still.tick(0.05, false, false, false, 0.0, 0.0, 0.0, false, 0.5, new RainSettings());
        assertEquals(0.5, still.wet, 1e-8);
        still.tick(0.20, false, false, false, 0.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.4925, still.wet, 1e-8);
        still.tick(0.75, false, false, false, 0.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.47, still.wet, 1e-8);
        assertEquals(4.75, still.remaining(true), 1e-8);
    }

    // 积雪和细雪按各自速率与接触掩码清洗
    @Test
    void snowWashingRespectsContactMaskAndConfiguredRates() {
        double beforePowder;
        double lowerBefore;
        double upperAfter = 0.0;
        double upperBefore = 0.0;
        SoilLayer layer = new SoilLayer();
        boolean[] lower = new boolean[LegPixel.Const.COUNT];
        boolean[] all = new boolean[LegPixel.Const.COUNT];

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            layer.hit(i, 0, true);
            lower[i] = LegPixel.ALL.get(i).height() <= 2.0;
        }
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            // 统计未接触积雪的初始污渍
            if (!lower[i]) upperBefore += layer.depth[i];
        }
        // 从总量扣除未接触区域以求得清洗基准
        lowerBefore = totalDepth(layer) - upperBefore;
        new SoilState.WashSession(7L).wash(List.of(layer), lower, 0.5, 0.02);
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            // 对比未接触区域的清洗后残量
            if (!lower[i]) upperAfter += layer.depth[i];
        }
        assertEquals(upperBefore, upperAfter, 1e-6);
        assertEquals(lowerBefore * 0.98, totalDepth(layer) - upperAfter, 1e-4);
        Arrays.fill(all, true);
        beforePowder = totalDepth(layer);
        new SoilState.WashSession(7L).wash(List.of(layer), all, 0.5, 0.05);
        assertEquals(beforePowder * 0.95, totalDepth(layer), 1e-4);
    }

    // 跨版本地面规则应保持匹配优先级
    @Test
    void surfaceRulesCoverAllVersionsAndRespectPrecedence() {
        assertEquals(0.02, SurfaceRules.factorByBlockName("minecraft:tinted_glass"));
        assertEquals(0.02, SurfaceRules.factorByBlockName("minecraft:brittle_ice"));
        assertEquals(0.02, SurfaceRules.factorByBlockName("minecraft:chiseled_packed_ice"));
        assertEquals(0.15, SurfaceRules.factorByBlockName("minecraft:packed_ice_bricks"));
        assertEquals(0.15, SurfaceRules.factorByBlockName("minecraft:packed_ice_brick_stairs"));
        assertEquals(0.2, SurfaceRules.factorByBlockName("minecraft:white_glazed_terracotta"));
        assertEquals(0.2, SurfaceRules.factorByBlockName("minecraft:amethyst_block"));
        assertEquals(0.2, SurfaceRules.factorByBlockName("minecraft:ice_crystal"));
        assertEquals(0.3, SurfaceRules.factorByBlockName("minecraft:snow"));
        assertEquals(0.3, SurfaceRules.factorByBlockName("minecraft:snow_block"));
        assertEquals(0.3, SurfaceRules.factorByBlockName("minecraft:snow_bricks"));
        assertEquals(1.0, SurfaceRules.factorByBlockName("minecraft:powder_snow"));
        assertEquals(0.4, SurfaceRules.factorByBlockName("minecraft:carpet"));
        assertEquals(0.4, SurfaceRules.factorByBlockName("minecraft:red_carpet"));
        assertEquals(0.4, SurfaceRules.factorByBlockName("minecraft:obsidian"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:polished_calcite_bricks"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:polished_sulfur"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:polished_cinnabar"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:concrete"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:white_concrete"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:white_concrete_stairs"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:blue_wool_slab"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:quartz_pillar"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:iron_block"));
        assertEquals(0.7, SurfaceRules.factorByBlockName("minecraft:cut_sandstone"));
        assertEquals(0.7, SurfaceRules.factorByBlockName("minecraft:waxed_cut_copper_slab"));
        assertEquals(1.0, SurfaceRules.factorByBlockName("minecraft:oxidized_cut_copper"));
        assertEquals(0.7, SurfaceRules.factorByBlockName("minecraft:calcite"));
        assertEquals(0.7, SurfaceRules.factorByBlockName("minecraft:calcite_pillar"));
        assertEquals(1.5, SurfaceRules.factorByBlockName("minecraft:concrete_powder"));
        assertEquals(1.5, SurfaceRules.factorByBlockName("minecraft:white_concrete_powder"));
        assertEquals(1.5, SurfaceRules.factorByBlockName("minecraft:coal_block"));
        assertEquals(1.5, SurfaceRules.factorByBlockName("minecraft:potent_sulfur"));
        assertEquals(1.4, SurfaceRules.factorByBlockName("minecraft:suspicious_sand"));
        assertEquals(1.4, SurfaceRules.factorByBlockName("minecraft:packed_mud"));
        assertEquals(1.4, SurfaceRules.factorByBlockName("minecraft:crimson_nylium"));
        assertEquals(1.3, SurfaceRules.factorByBlockName("minecraft:suspicious_gravel"));
        assertEquals(1.3, SurfaceRules.factorByBlockName("minecraft:leaf_litter"));
        assertEquals(1.3, SurfaceRules.factorByBlockName("minecraft:sculk"));
        assertEquals(1.3, SurfaceRules.factorByBlockName("minecraft:dripstone_block"));
        assertEquals(1.3, SurfaceRules.factorByBlockName("minecraft:sulfur"));
        assertEquals(1.2, SurfaceRules.factorByBlockName("minecraft:cobbled_deepslate_stairs"));
        assertEquals(1.2, SurfaceRules.factorByBlockName("minecraft:moss_carpet"));
        assertEquals(1.2, SurfaceRules.factorByBlockName("minecraft:pale_moss_block"));
        assertEquals(1.2, SurfaceRules.factorByBlockName("minecraft:blackstone"));
        assertEquals(1.2, SurfaceRules.factorByBlockName("minecraft:tuff"));
        assertEquals(1.2, SurfaceRules.factorByBlockName("minecraft:cinnabar"));
        assertEquals(1.2, SurfaceRules.factorByBlockName("minecraft:red_sandstone"));
        assertEquals(1.2, SurfaceRules.factorByBlockName("minecraft:terracotta"));
        assertEquals(1.2, SurfaceRules.factorByBlockName("minecraft:stained_hardened_clay"));
        assertEquals(1.2, SurfaceRules.factorByBlockName("minecraft:cracked_polished_blackstone_bricks"));
        assertEquals(1.2, SurfaceRules.factorByBlockName("minecraft:hay_block"));
        assertEquals(1.2, SurfaceRules.factorByBlockName("minecraft:raw_iron_block"));
        assertEquals(1.0, SurfaceRules.factorByBlockName("minecraft:stone"));
        assertEquals(1.0, SurfaceRules.factorByBlockName("minecraft:oak_planks"));
    }

    // 清洗阈值附近的脏像素计数须与编码条目一致
    @Test
    void washThresholdKeepsDirtyCountExactAndEncodable() throws Exception {
        SoilLayer layer = new SoilLayer();
        SoilLayer shaken = new SoilLayer();
        SoilState state = new SoilState(7L);
        SoilState reloaded = new SoilState(8L);
        boolean[] all = new boolean[LegPixel.Const.COUNT];
        SoilState.WashSession wash = new SoilState.WashSession(9L);
        DirtyShoeCodec.PlayerPersistenceData saved;
        DirtyShoeCodec.PlayerPersistenceData decoded;

        // 使用存档量化后的浓度构造清洗边界
        layer.restorePixel(0, 19661 / 65535f, 0, SoilLayer.Const.DEFAULT_TINT_RGB, 1);
        layer.restorePixel(1, 32768 / 65535f, 0, SoilLayer.Const.DEFAULT_TINT_RGB, 2);
        layer.restorePixel(2, 45875 / 65535f, 0, SoilLayer.Const.DEFAULT_TINT_RGB, 3);
        for (int n = 0; n < 6; n++) layer.wash(0, 0.05);
        for (int n = 0; n < 10; n++) layer.wash(1, 0.05);
        for (int n = 0; n < 14; n++) layer.wash(2, 0.05);
        assertEquals(0, layer.dirtyCount());
        assertTrue(layer.isEmpty());
        for (int i = 0; i < 3; i++) assertFalse(layer.dirty(i));

        Arrays.fill(state.outer.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
        state.walk(2000, 1.0);
        saved = DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.encodePlayerData(
            DirtyShoeCodec.PlayerPersistenceData.capture(state, new Climate())));
        Arrays.fill(reloaded.outer.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
        saved.applyTo(reloaded, new Climate());

        Arrays.fill(all, true);
        for (int step = 0; step < 300 && (!reloaded.inner.isEmpty() || !reloaded.outer.isEmpty()); step++) {
            wash.wash(reloaded.layers(), all, 0.5, 0.05);
            decoded = DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.encodePlayerData(
                DirtyShoeCodec.PlayerPersistenceData.capture(reloaded, new Climate())));
            assertEquals(reloaded.inner.dirtyCount(), decoded.inner().dirtyCount());
            assertEquals(reloaded.outer.dirtyCount(), decoded.outer().dirtyCount());
        }
        assertTrue(reloaded.inner.isEmpty());
        assertTrue(reloaded.outer.isEmpty());

        shaken.restorePixel(5, 0.00001002f, 0.00001002f, SoilLayer.Const.DEFAULT_TINT_RGB, 1);
        shaken.shake();
        assertEquals(0, shaken.dirtyCount());
        assertEquals(0.0f, shaken.depth[5]);
        assertEquals(0.0f, shaken.loose[5]);
    }

    // 拒绝非法指令参数并核对等级格式
    @Test
    void commandInputRejectsInvalidInputsAndFormatsLevels() {
        assertEquals(0.5, CommandInput.parsePercent("50%").orElseThrow(), 1e-8);
        assertEquals(1.0, CommandInput.parsePercent("100").orElseThrow(), 1e-8);
        assertTrue(CommandInput.parsePercent("-1%").isEmpty());
        assertTrue(CommandInput.parsePercent("101%").isEmpty());
        assertTrue(CommandInput.parsePercent("NaN").isEmpty());
        assertEquals(Climate.Const.PERMANENT, CommandInput.parseDuration("infinity").orElseThrow(), 1e-8);
        assertEquals(60.0, CommandInput.parseDuration("60").orElseThrow(), 1e-8);
        assertEquals(0.0, CommandInput.parseDuration("0").orElseThrow());
        assertTrue(CommandInput.parseDuration("-5").isEmpty());
        assertTrue(CommandInput.validRatio(0.5));
        assertFalse(CommandInput.validRatio(1.5));
        assertFalse(CommandInput.validRatio(Double.NaN));
        assertEquals("IV", CommandInput.formatLevel(4));
        assertEquals("11", CommandInput.formatLevel(11));
        assertTrue(CommandInput.isProgrammerArt(List.of("vanilla", "minecraft:programmer_art")));
        assertFalse(CommandInput.isProgrammerArt(List.of("vanilla")));
    }

    // 离水后走停交替，草地、玻璃和泥巴只影响沾灰而不能修改剩余时长
    @Test
    void wetCountdownIgnoresChangingSurfacesAndNeverJumps() {
        double remaining = Climate.Const.WATER_DECAY_SECONDS;
        double previous;
        boolean moving;
        Climate climate = new Climate();
        SoilState soil = new SoilState(7L);
        List<String> blocks = List.of("minecraft:grass_block", "minecraft:glass", "minecraft:mud");

        climate.tick(0.05, true, false, false, 0, 0.0, 0.0, true, 0, new RainSettings());
        climate.tick(0.05, false, false, false, 0, 0.0, 0.0, true, 0, new RainSettings());
        assertEquals(remaining, climate.remaining(true), 1e-9);
        for (int i = 0; i < 2000; i++) {
            previous = climate.remaining(true);
            moving = i % 2 == 0;
            climate.tick(0.05, false, false, false, 0, 0.0, 0.0, moving, 0, new RainSettings());
            // 相同位置的地面倍率只参与行走结算，残留按活动度独立衰减
            soil.walk(moving ? 0.2 : 0, climate.ordinaryMultiplier(SurfaceRules.factorByBlockName(blocks.get(i % blocks.size()))));
            remaining = Math.max(0, remaining - (moving ? 0.05 : 0.015));
            assertTrue(climate.remaining(true) <= previous);
            assertEquals(remaining, climate.remaining(true), 1e-8);
        }
        assertEquals(0, climate.remaining(true));
        assertFalse(soil.inner.isEmpty());
    }

    // 手动干燥在加成与减成地面上均按固定时钟倒计时，站定也不减速
    @Test
    void manualDryCountdownUsesRealSecondsOnEverySurface() {
        double ground;
        boolean moving;
        Climate climate = new Climate();
        SoilState soil = new SoilState(9L);

        for (String block : List.of("minecraft:glass", "minecraft:mud")) {
            ground = SurfaceRules.factorByBlockName(block);
            climate.dryCommand.set(2, 60, false);
            climate.refresh();
            for (int i = 0; i < 1200; i++) {
                assertEquals(2, Climate.level(climate.dry));
                // 用绝对帧号校验剩余时长，不累计浮点误差
                assertEquals(60 - i * 0.05, climate.remaining(false), 1e-8);
                assertEquals(ground * 0.5, climate.ordinaryMultiplier(ground), 1e-9);
                moving = i % 2 == 0;
                soil.walk(moving ? 0.2 : 0, climate.ordinaryMultiplier(ground));
                climate.tick(0.05, false, false, false, 0, 0.0, 0.0, moving, 0, new RainSettings());
            }
            assertEquals(0, climate.dryCommand.level);
            assertEquals(0, climate.remaining(false));
        }
    }

    // 下界和末地离浆时即使防护饱和也不能短暂显示有限时长
    @Test
    void saturatedLavaCannotHidePermanentDimensionDryness() {
        Climate climate = new Climate();

        for (double dimension : new double[]{0.35, 0.4}) {
            climate.clear();
            climate.tick(2, false, true, false, 0, 0.0, 1.0 - dimension, true, 0, new RainSettings());
            assertEquals(1, climate.dry);
            for (int i = 0; i < 200; i++) {
                climate.tick(0.05, false, false, false, 0, 0.0, 1.0 - dimension, true, 0, new RainSettings());
                assertEquals(Climate.Const.PERMANENT, climate.remaining(false));
            }
            assertEquals(1 - dimension, climate.dry, 1e-9);
            climate.tick(0.05, false, false, false, 0, 0.0, 0.0, true, 0, new RainSettings());
            assertEquals(0, climate.remaining(false));
        }
    }

    // 非法时长应忽略，极端有限时长应直接快进并保留时钟余量
    @Test
    @Timeout(10)
    void extremeClimateStepsPreserveClockPhase() {
        Climate climate = new Climate();
        Climate.Snapshot initial = climate.snapshot();

        climate.tick(Double.NaN, true, false, false, 1, 0.0, 0.0, true, 0, new RainSettings());
        climate.tick(Double.POSITIVE_INFINITY, true, false, false, 1, 0.0, 0.0, true, 0, new RainSettings());
        climate.tick(-1, true, false, false, 1, 0.0, 0.0, true, 0, new RainSettings());
        assertEquals(initial, climate.snapshot());
        assertTrue(CommandInput.parseDuration(Long.toString(Long.MAX_VALUE)).isEmpty());
        climate.tick(0.125, false, false, false, 0, 0.0, 0.0, true, 0, new RainSettings());
        climate.tick(Double.MAX_VALUE, false, true, false, 1, 0.0, 0.0, true, 1, new RainSettings());
        assertEquals(0.125, climate.snapshot().interval(), 1e-9);
        assertTrue(climate.snapshot().valid());
        assertEquals(Climate.Const.THUNDER_CAP, climate.wet);
        climate.tick(0.25, false, false, false, 0.75, 0.0, 0.0, true, 0, new RainSettings());
        assertEquals(Climate.Const.THUNDER_CAP - Climate.Const.RAIN_DECAY, climate.wet, 1e-9);
        climate.tick(Double.MAX_VALUE, false, false, false, 0, 0.0, 0.0, false, 0, new RainSettings());
        assertEquals(0, climate.wet);
        assertTrue(climate.snapshot().valid());
    }

    // 旧靴的基准和未走满的步距不能转移到新靴，隐藏裤腿不参与清洗和抖落
    @Test
    @Timeout(10)
    void washResetsOnReplacementAndRespectsVisibility() {
        float before;
        boolean[] mask = new boolean[LegPixel.Const.COUNT];
        SoilState state = new SoilState(7L);
        SoilState.WashSession wash = new SoilState.WashSession(9L);

        Arrays.fill(mask, true);
        state.boots = new SoilLayer();
        for (int i = 0; i < 50; i++) state.boots.hit(i, 0, true);
        wash.wash(state.layers(), mask, 0.4, 0.5);
        state.boots = new SoilLayer();
        state.boots.hit(0, 0, true);
        before = state.boots.depth[0];
        wash.wash(state.layers(), mask, 0.1, 0.5);
        assertEquals(before, state.boots.depth[0]);
        wash.wash(state.layers(), mask, 0.4, 0.5);
        // 新靴只扣除自身基准对应的清洗量
        assertEquals(before / 2.0, state.boots.depth[0], 1e-6);
        state.boots = null;
        state.outer.original[0] = SoilLayer.Const.DEFAULT_ORIGINAL_ARGB;
        state.outer.hit(0, 0, true);
        state.inner.hit(0, 0, true);
        before = state.outer.depth[0];
        state.leftOuter = state.rightOuter = false;
        state.shake();
        wash.wash(state.layers(), mask, 1, 1);
        assertEquals(before, state.outer.depth[0]);
        assertTrue(state.inner.isEmpty());
        state.leftOuter = state.rightOuter = true;
        wash.wash(state.layers(), mask, 1, 1);
        assertTrue(state.outer.isEmpty());
    }

    // 透明遮罩和积压预算不应被网络更新或极端物理输入污染
    @Test
    @Timeout(10)
    void sampledMaskAndBoundedBudgets() {
        boolean[] mask = new boolean[LegPixel.Const.COUNT];
        SoilState state = new SoilState(9L);
        SoilLayer source = new SoilLayer();

        source.hit(0, 0, false);
        source.setDepth(10);
        assertEquals(1.0f, source.depth[0]);
        state.outer.sampled = true;
        state.outer.copyVisualIfChanged(source);
        assertFalse(state.outer.exists(0));
        state.walk(Double.MAX_VALUE, 10);
        state.walk(Double.NaN, 10);
        Arrays.fill(mask, true);
        state.stain(mask, Double.MAX_VALUE, 0.5, 0);
        state.stain(mask, Double.MAX_VALUE, 1, 0);
        assertTrue(SoilState.validBudget(state.stainBudget(SoilState.Const.CHANNEL_LOW)));
        assertTrue(SoilState.validBudget(state.dustBudget()));
        assertTrue(SoilState.validBudget(state.stainBudget(SoilState.Const.CHANNEL_HIGH)));
    }

    // 验证纯数学双腿投影的站立、潜行、摆腿、体型缩放与炼药锅内腔采样
    @Test
    void legKinematicsProjectsPosesAndSamplesWaterCauldron() {
        int soleIndex = 0;
        double[] stand = new double[LegPixel.Const.COUNT * 3];
        double[] crouch = new double[LegPixel.Const.COUNT * 3];
        double[] swing = new double[LegPixel.Const.COUNT * 3];
        double[] scaled = new double[LegPixel.Const.COUNT * 3];
        double[] swim = new double[LegPixel.Const.COUNT * 3];
        MediumContact inside;
        MediumContact rim;

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (LegPixel.ALL.get(i).sole()) {
                soleIndex = i * 3;
                break;
            }
        }
        LegKinematics.project(new LegKinematics.Pose(0.5, 64.0, 0.5, 0.0f, 0.0f, 0.0f, false, false, 1.0f), stand);
        LegKinematics.project(new LegKinematics.Pose(0.5, 64.0, 0.5, 0.0f, 0.0f, 0.0f, true, false, 1.0f), crouch);
        LegKinematics.project(new LegKinematics.Pose(0.5, 64.0, 0.5, 0.0f, 0.0f, 1.0f, false, false, 1.0f), swing);
        LegKinematics.project(new LegKinematics.Pose(0.5, 64.0, 0.5, 0.0f, 0.0f, 0.0f, false, false, 2.0f), scaled);
        LegKinematics.project(new LegKinematics.Pose(0.5, 64.0, 0.5, 0.0f, 0.0f, 0.0f, false, true, 1.0f), swim);
        // 站立脚底贴近脚下高度，右腿位于玩家右侧负 X 方向，潜行与摆腿显着改变脚底前后位置
        assertTrue(stand[soleIndex] < 0.5);
        assertTrue(crouch[soleIndex + 2] < stand[soleIndex + 2]);
        assertTrue(Math.abs(swing[soleIndex + 2] - stand[soleIndex + 2]) > 0.2);
        assertTrue(Math.abs(scaled[soleIndex] - 0.5) > Math.abs(stand[soleIndex] - 0.5) * 1.9);
        assertTrue(swim[soleIndex + 2] < 0.5);

        // 装水炼药锅内腔判为清水接触，站在锅沿外不误判
        inside = LegKinematics.sample(
            new LegKinematics.Pose(0.5, 64.3, 0.5, 0.0f, 0.0f, 0.0f, false, false, 1.0f),
            false,
            false,
            true,
            (bx, by, bz, out) -> {
                if (bx == 0 && by == 64 && bz == 0) {
                    out.fluid = LegKinematics.Medium.WATER;
                    out.fluidBottom = 64.0 + LegKinematics.Const.CAULDRON_BOTTOM;
                    out.fluidTop = LegKinematics.cauldronTop(64, 3);
                    out.fluidInset = LegKinematics.Const.CAULDRON_INSET;
                }
            }
        );
        rim = LegKinematics.sample(
            new LegKinematics.Pose(-0.2, 64.3, -0.2, 0.0f, 0.0f, 0.0f, false, false, 1.0f),
            false,
            false,
            true,
            (bx, by, bz, out) -> {
                if (bx == 0 && by == 64 && bz == 0) {
                    out.fluid = LegKinematics.Medium.WATER;
                    out.fluidBottom = 64.0 + LegKinematics.Const.CAULDRON_BOTTOM;
                    out.fluidTop = LegKinematics.cauldronTop(64, 3);
                    out.fluidInset = LegKinematics.Const.CAULDRON_INSET;
                }
            }
        );
        assertTrue(inside.hasWater);
        assertFalse(inside.hasDirty);
        assertFalse(rim.hasWater);
    }

    // 验证皮肤遮罩往返编解码、倍率档位还原、非法字节拒绝与标准护甲遮罩
    @Test
    void skinMaskRoundTripsValidatesAndAppliesStandardArmorMasks() throws Exception {
        SoilState source = new SoilState(1L);
        SoilState target = new SoilState(2L);
        SkinMask mask;
        SkinMask decoded;
        byte[] bytes;
        byte[] badFlags;
        byte[] badTier;
        LegPixel p;
        SoilLayer boots = new SoilLayer();
        SoilLayer leggings = new SoilLayer();

        source.leftOuter = false;
        source.rightOuter = true;
        source.inner.original[0] = 0xff101010;
        source.inner.original[1] = SoilLayer.Const.DEFAULT_ORIGINAL_ARGB;
        source.inner.original[2] = 0xffffffff;
        source.outer.original[0] = 0;
        source.outer.original[1] = 0xff101010;
        source.outer.original[2] = 0xffffffff;
        mask = SkinMask.capture(source);
        bytes = mask.encode();
        assertEquals(SkinMask.Const.ENCODED_BYTES, bytes.length);
        decoded = SkinMask.decode(bytes);
        assertEquals(mask, decoded);
        decoded.applyTo(target);
        assertFalse(target.leftOuter);
        assertTrue(target.rightOuter);
        assertTrue(target.inner.sampled);
        assertTrue(target.outer.sampled);
        assertEquals(SoilLayer.Const.DARK_MULTIPLIER, SoilLayer.colorMultiplier(target.inner.original[0]));
        assertEquals(SoilLayer.Const.NORMAL_MULTIPLIER, SoilLayer.colorMultiplier(target.inner.original[1]));
        assertEquals(SoilLayer.Const.BRIGHT_MULTIPLIER, SoilLayer.colorMultiplier(target.inner.original[2]));
        assertFalse(target.outer.exists(0));
        assertEquals(SoilLayer.Const.DARK_MULTIPLIER, SoilLayer.colorMultiplier(target.outer.original[1]));
        assertEquals(SoilLayer.Const.BRIGHT_MULTIPLIER, SoilLayer.colorMultiplier(target.outer.original[2]));
        assertThrows(IOException.class, () -> SkinMask.decode(new byte[10]));
        badFlags = bytes.clone();
        badFlags[0] = (byte) 0x80;
        assertThrows(IOException.class, () -> SkinMask.decode(badFlags));
        badTier = bytes.clone();
        badTier[1] = (byte) 0x0c;
        assertThrows(IOException.class, () -> SkinMask.decode(badTier));

        SkinMask.applyStandardArmorMask(boots, true);
        SkinMask.applyStandardArmorMask(leggings, false);
        assertTrue(boots.sampled);
        assertTrue(leggings.sampled);
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            p = LegPixel.ALL.get(i);
            assertEquals(p.sole() || p.height() <= SkinMask.Const.BOOTS_MAX_HEIGHT, boots.exists(i));
            assertEquals(!p.sole() && p.height() >= SkinMask.Const.LEGGINGS_MIN_HEIGHT, leggings.exists(i));
        }
    }

    // 验证统一物理步进器的行走沾灰、全局倍率、跳跃抖落与清水炼药锅清洗
    @Test
    void playerSimulationHandlesWalkingJumpCauldronAndDirtRate() {
        SoilState soil = new SoilState(12L);
        Climate climate = new Climate();
        PlayerSimulation sim = new PlayerSimulation(soil, climate, 34L);
        MediumContact cauldron = new MediumContact();

        sim.step(new PlayerSimulation.StepInput(0.0, 64.0, 0.0, true, false, false, false, false, true, true, true, 1.0, 0.0, 0.0, 0.0, null, 0.0, MediumContact.Const.EMPTY));
        sim.step(new PlayerSimulation.StepInput(3.0, 64.0, 0.0, true, false, false, false, false, true, true, true, 1.0, 0.0, 0.0, 0.0, null, 0.0, MediumContact.Const.EMPTY));
        assertTrue(soil.inner.isEmpty());
        for (int i = 1; i <= 100; i++) {
            sim.step(new PlayerSimulation.StepInput(3.0 + i * 0.25, 64.0, 0.0, true, false, true, false, false, true, true, true, 1.5, 0.0, 0.0, 0.0, null, 2.0, MediumContact.Const.EMPTY));
        }
        assertFalse(soil.inner.isEmpty());
        assertEquals(0.35, PlayerSimulation.dimensionFactor("minecraft:the_nether"));
        assertEquals(0.4, PlayerSimulation.dimensionFactor("minecraft:the_end"));
        assertEquals(1.0, PlayerSimulation.dimensionFactor("minecraft:overworld"));
        cauldron.hasWater = true;
        Arrays.fill(cauldron.water, true);
        sim.step(new PlayerSimulation.StepInput(16.0, 64.0, 0.0, true, false, false, false, false, true, true, true, 1.0, 0.0, 0.0, 0.0, null, 1.0, cauldron));
        assertTrue(sim.inWater);
        sim.step(new PlayerSimulation.StepInput(16.0, 64.0, 0.0, true, false, false, false, false, true, true, true, 1.0, 0.0, 0.0, 0.0, null, 1.0, MediumContact.Const.EMPTY));
        assertTrue(climate.wet > 0.0);
    }
    // 清水与水下气泡柱保持潮湿，离水后沿原曲线衰减
    @Test
    void immersionKeepsWetUntilLeavingWater() {
        Climate climate = new Climate();
        RainSettings settings = new RainSettings();

        assertEquals(0.0, climate.wet);
        climate.tick(0.05, true, false, false, 0, 0, 0, false, 0, settings);
        assertEquals(0.75, climate.wet);
        assertEquals(3, Climate.level(climate.wet));
        assertEquals(Climate.Const.PERMANENT, climate.remaining(true));
        for (int i = 0; i < 2400; i++) {
            climate.tick(0.05, true, false, false, 0, 0, 0, false, 0, settings);
            assertEquals(0.75, climate.wet);
            assertEquals(0.0, climate.snapshot().waterAge());
            assertEquals(Climate.Const.PERMANENT, climate.remaining(true));
        }
        climate.tick(0.05, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(0.75, climate.wet);
        assertEquals(60.0, climate.remaining(true));
        climate.tick(3.0, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(0.5, climate.wet, 1e-9);
        climate.tick(12.0, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(0.3, climate.wet, 1e-9);
        climate.tick(45.0, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(0.0, climate.wet);
        assertEquals(0.0, climate.remaining(true));
    }


    // 手动效果离开同强度永久环境后立即继续显示自己的倒计时
    @Test
    void manualTimersStaySmoothAcrossEnvironmentExit() {
        Climate climate;
        RainSettings settings = new RainSettings();

        settings.rainWetGain = 0.0375;
        for (int level : new int[]{3, 4}) {
            climate = new Climate();
            climate.wetCommand.set(level, 30, false);
            climate.tick(0.05, true, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(level == 3 ? Climate.Const.PERMANENT : 29.95, climate.remaining(true), 1e-8);
            climate.tick(0.05, false, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(29.9, climate.remaining(true), 1e-8);
        }
        for (boolean snow : new boolean[]{true, false}) {
            climate = new Climate();
            climate.tick(5, false, false, false, snow ? 0 : 0.75, 0, 0, true, snow ? 0.75 : 0, settings);
            climate.wetCommand.set(Climate.level(climate.automaticWet), 30, false);
            assertEquals(Climate.Const.PERMANENT, climate.remaining(true));
            climate.tick(0.05, false, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(29.95, climate.remaining(true), 1e-8);
        }
        climate = new Climate();
        climate.tick(5, false, true, false, 0, 0, 0, true, 0, settings);
        climate.dryCommand.set(Climate.level(climate.automaticDry), 30, false);
        assertEquals(Climate.Const.PERMANENT, climate.remaining(false));
        climate.tick(0.05, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(29.95, climate.remaining(false), 1e-8);
    }
}
