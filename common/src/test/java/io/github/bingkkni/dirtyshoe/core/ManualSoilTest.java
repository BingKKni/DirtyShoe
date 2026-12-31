package io.github.bingkkni.dirtyshoe.core;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 手动面积和浓度与自然物理、显示及持久化之间的契约
class ManualSoilTest {
    // 脚底单列，腿侧与顶面按离地高度分段统计
    private static int band(int i) {
        return (int) Math.ceil(LegPixel.HEIGHTS[i] / 3.0);
    }

    // 以同等覆盖率的真实行走为参照，避免写死某组随机落点或分段概率
    @Test
    @Timeout(10)
    void coverageFollowsWalkingFromSoleToKnee() {
        int seeds = 24;
        int target;
        // 按单次沾灰预算反推步长，避免跨过目标覆盖面积
        double step = SoilState.Const.WALK_DIVISOR / SoilState.Const.COLOR_MAX_MULTIPLIER;
        double[] walked = new double[5];
        double[] manual = new double[5];
        SoilState walk;
        SoilState command;

        for (double ratio : new double[]{0.1, 0.25, 0.5, 0.75}) {
            // 以可表示的整数面积为停止条件，并为行走模拟保留固定步数上限
            target = (int) Math.round(LegPixel.Const.COUNT * ratio);
            Arrays.fill(walked, 0.0);
            Arrays.fill(manual, 0.0);
            for (int seed = 0; seed < seeds; seed++) {
                walk = new SoilState(seed);
                command = new SoilState(seed);
                for (int n = 0; n < 4096 && walk.inner.dirtyCount() < target; n++) walk.walk(step, 1.0);
                command.setCoverage(ratio);
                assertEquals(target, walk.inner.dirtyCount());
                assertEquals(target, command.inner.dirtyCount());
                assertEquals(0.3, command.inner.concentration(), 1e-6);
                for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                    // 汇总不同种子同一高度的覆盖量，避免少数随机点干扰趋势
                    if (walk.inner.dirty(i)) walked[band(i)]++;
                    if (command.inner.dirty(i)) manual[band(i)]++;
                }
            }
            for (int group = 0; group < manual.length; group++) {
                // 按每个分段的总像素数折算覆盖率误差
                assertEquals(walked[group], manual[group], seeds * bandSize(group) * 0.05,
                    "覆盖率 " + ratio + " 高度段 " + group);
            }
        }
    }

    // 统计单个高度段的有效网格大小
    private static int bandSize(int group) {
        int size = 0;

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (band(i) == group) size++;
        }
        return size;
    }

    // 相同高度下对调明暗底色，验证实际改变了命中概率而非只改变颜色
    @Test
    void materialAffectsLandingAtEqualHeight() {
        int bright = 0;
        int dark = 0;
        SoilState state;

        for (int seed = 0; seed < 512; seed++) {
            state = new SoilState(seed);
            Arrays.fill(state.inner.original, 0);
            state.inner.original[0] = SkinMask.Const.BRIGHT_ARGB;
            state.inner.original[1] = SkinMask.Const.DARK_ARGB;
            state.setCoverage(0.5);
            assertEquals(1, state.inner.dirtyCount());
            if (state.inner.dirty(0)) bright++;
            state.setCoverage(0);
            state.inner.original[0] = SkinMask.Const.DARK_ARGB;
            state.inner.original[1] = SkinMask.Const.BRIGHT_ARGB;
            state.setCoverage(0.5);
            if (state.inner.dirty(0)) dark++;
        }
        assertTrue(bright > dark);
    }

    // 同种子逐步扩张和从全覆盖缩小应有相同落点，不同种子的图案应不同
    @Test
    void coverageIsSeededNestedAndDoesNotConsumeWalkingRandomness() {
        long version;
        boolean different = false;
        SoilState grow = new SoilState(42L);
        SoilState shrink = new SoilState(42L);
        SoilState other = new SoilState(43L);
        SoilState walk = new SoilState(42L);

        grow.setCoverage(0.12);
        grow.setCoverage(0.5);
        shrink.setCoverage(1.0);
        assertEquals(LegPixel.Const.COUNT, shrink.inner.dirtyCount());
        assertEquals(0.3, shrink.inner.concentration(), 1e-6);
        for (float depth : shrink.inner.depth) assertTrue(depth <= SoilLayer.Const.MAX_DEPTH);
        shrink.setCoverage(0.5);
        other.setCoverage(0.5);
        version = grow.inner.version;
        grow.setCoverage(0.5);
        assertEquals(version, grow.inner.version);
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            assertEquals(grow.inner.dirty(i), shrink.inner.dirty(i));
            different |= grow.inner.dirty(i) != other.inner.dirty(i);
        }
        assertTrue(different);
        grow.setCoverage(0.0);
        assertTrue(grow.inner.isEmpty());
        grow.walk(4096.0, 1.0);
        walk.walk(4096.0, 1.0);
        assertTrue(DirtyShoeCodec.sameLayer(walk.inner, grow.inner, false));
        assertEquals(walk.contacts(), grow.contacts());
        assertEquals(walk.dustBudget(), grow.dustBudget());
    }

    // 扩张时保留原始浑水色调和固着程度，缩小时只删除落点
    @Test
    void coverageOnlyChangesTheDifferenceAndGrowthKeepsTheMean() {
        SoilState state = new SoilState(3L);
        SoilLayer before = new SoilLayer();

        state.inner.restorePixel(0, 0.83f, 0.0f, 0x304c23, 7);
        state.inner.restorePixel(1, 0.49f, 0.08f, 0x253130, 2);
        before.copyFrom(state.inner);
        state.setCoverage(0.25);
        assertEquals(0.25, state.inner.coverage(i -> true));
        assertEquals(0.66, state.inner.concentration(), 1e-6);
        assertRetained(before, state.inner);
        assertTrue(state.setConcentration(0.87));
        before.copyFrom(state.inner);
        state.setCoverage(0.75);
        assertEquals(0.87, state.inner.concentration(), 1e-6);
        assertRetained(before, state.inner);
        before.copyFrom(state.inner);
        state.setCoverage(0.25);
        assertEquals(0.25, state.inner.coverage(i -> true));
        assertRetained(state.inner, before);
    }

    // 较小集合的所有记录均应在较大集合中原样保留
    private static void assertRetained(SoilLayer subset, SoilLayer superset) {
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (!subset.dirty(i)) continue;
            assertEquals(subset.depth[i], superset.depth[i]);
            assertEquals(subset.loose[i], superset.loose[i]);
            assertEquals(subset.tint[i], superset.tint[i]);
            assertEquals(subset.hits(i), superset.hits(i));
        }
    }

    // 隐藏裤腿、透明像素及停用护甲不参与统计和修改，重新显示后仍有原始状态
    @Test
    void onlyVisiblePixelsParticipateInCommandsAndStatistics() {
        int hidden = LegPixel.Const.PER_LEG;
        long version;
        SoilState state = new SoilState(6L);

        state.boots = new SoilLayer();
        state.leggings = new SoilLayer();
        SkinMask.applyStandardArmorMask(state.boots, true);
        SkinMask.applyStandardArmorMask(state.leggings, false);
        Arrays.fill(state.outer.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
        state.outer.original[0] = 0;
        state.leftOuter = false;
        state.outer.hit(hidden, 0x304c23, false);
        state.outer.hit(0, 0, true);
        state.setCoverage(0.37);
        assertTrue(state.setConcentration(0.61));
        assertEquals(LegPixel.Const.PER_LEG - 1, state.outer.count(i -> true));
        for (SoilLayer layer : state.layers()) {
            // 分层检查舍入后的准确像素数，外层另有不可见脏像素
            assertEquals(Math.round(layer.count(i -> true) * 0.37), layer.count(layer::dirty));
            assertEquals(0.61, layer.concentration(), 1e-6);
            assertEquals("61%", SurfaceRules.pct(layer.concentration()));
        }
        state.armorCheck = false;
        version = state.boots.version;
        state.setCoverage(1.0);
        assertEquals(1.0, state.outer.coverage(i -> true));
        assertTrue(state.setConcentration(0.0));
        assertEquals(2, state.outer.dirtyCount());
        assertEquals(0.0, state.outer.coverage(i -> true));
        assertEquals(0.0, state.outer.concentration());
        assertEquals(version, state.boots.version);
        assertEquals(0.61, state.leggings.concentration(), 1e-6);
        version = state.outer.version;
        assertFalse(state.setConcentration(0.7));
        state.setCoverage(0.0);
        assertEquals(version, state.outer.version);
        state.leftOuter = true;
        assertEquals(0.3, state.outer.concentration(), 1e-6);
        assertEquals(0x304c23, state.outer.tint[hidden]);
        assertEquals(0, state.outer.loose[hidden]);
        assertEquals(0.3, state.outer.depth[0], 1e-6);
        assertEquals(1, state.outer.hits(0));
    }

    // 反复调浓调淡可还原已有深浅次序，浑水不被变成浮尘
    @Test
    void concentrationPreservesPositionToneContrastAndAdhesion() {
        long version;
        SoilState state = new SoilState(13L);
        SoilLayer original = new SoilLayer();

        state.inner.restorePixel(0, 0.01f, 0.0f, 0x304c23, 1);
        state.inner.restorePixel(1, 0.5f, 0.06f, 0x253130, 2);
        state.inner.restorePixel(2, 0.99f, 0.297f, 0x151111, 6);
        original.copyFrom(state.inner);
        for (double ratio : new double[]{0.999, 0.0001, 0.95, 0.2, 0.5}) {
            assertTrue(state.setConcentration(ratio));
            assertEquals(3, state.inner.dirtyCount());
            assertEquals(ratio, state.inner.concentration(), 1e-6);
            assertTrue(state.inner.depth[0] < state.inner.depth[1]);
            assertTrue(state.inner.depth[1] < state.inner.depth[2]);
            for (int i = 0; i < 3; i++) {
                assertTrue(state.inner.dirty(i));
                assertEquals(original.tint[i], state.inner.tint[i]);
                // 总量变化后可被抖落的比例仍应一致
                assertEquals(original.loose[i] / original.depth[i], state.inner.loose[i] / state.inner.depth[i], 1e-6);
            }
            version = state.inner.version;
            assertTrue(state.setConcentration(ratio));
            assertEquals(version, state.inner.version);
        }
        assertArrayEquals(original.depth, state.inner.depth, 1e-4f);
        state.shake(1.0);
        assertEquals(0.01, state.inner.depth[0], 1e-4);
        assertTrue(state.inner.depth[2] < 0.99f);
    }

    // 整片同色也能形成自然深浅，端点除外；极浅的非零浓度不能抹掉面积
    @Test
    void uniformDepthGainsVariationAndBoundariesStayEncodable() throws Exception {
        long version;
        boolean darkerSole = false;
        SoilState state = new SoilState(2L);
        SoilState restored = new SoilState(37L);

        state.setCoverage(0.5);
        assertTrue(state.setConcentration(1.0));
        assertEquals(1.0, state.inner.concentration());
        for (double value : new double[]{0.65, 0.999, 0.0001, Double.MIN_VALUE, 1.0}) {
            assertTrue(state.setConcentration(value));
            assertEquals(0.5, state.inner.coverage(i -> true));
            assertEquals(Math.max(SoilState.Const.MIN_MANUAL_DEPTH, value), state.inner.concentration(), 1e-6);
            if (value == 0.65) {
                for (int i = 0; i < LegPixel.Const.COUNT; i++) {
                    darkerSole |= LegPixel.ALL.get(i).sole() && state.inner.depth[i] > value;
                }
                assertTrue(darkerSole);
            }
            version = state.inner.version;
            assertTrue(state.setConcentration(value));
            assertEquals(version, state.inner.version);
            DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.encodePlayerData(
                DirtyShoeCodec.PlayerPersistenceData.capture(state, new Climate()))).applyTo(restored, new Climate());
            assertTrue(DirtyShoeCodec.sameLayer(state.inner, restored.inner, false));
            assertEquals(SurfaceRules.pct(value), SurfaceRules.pct(restored.inner.concentration()));
            version = restored.inner.version;
            restored.setCoverage(0.5);
            assertTrue(restored.setConcentration(value));
            assertEquals(version, restored.inner.version);
        }
        assertTrue(state.setConcentration(0.0));
        assertTrue(state.inner.isEmpty());
        assertFalse(state.setConcentration(0.0));
    }

    // 极窄反差接近满浓度时可能舍入成相同值，不应重复染色
    @Test
    void roundedUniformDepthDoesNotTriggerAnotherAdjustment() {
        long version;
        SoilState state = new SoilState(7L);

        state.inner.restorePixel(0, 0.50f, 0.0f, 0, 2);
        state.inner.restorePixel(1, 0.51f, 0.0f, 0, 2);
        assertTrue(state.setConcentration(0.999999));
        version = state.inner.version;
        assertTrue(state.setConcentration(0.999999));
        assertEquals(version, state.inner.version);
        assertEquals(2, state.inner.dirtyCount());
    }

    // 无效输入不应清空现有污渍，稀疏层按单个像素精确处理
    @Test
    void sparseLayerAndInvalidInputsDoNotCorruptCounts() {
        long version;
        SoilState state = new SoilState(11L);

        Arrays.fill(state.inner.original, 0);
        state.inner.original[3] = SkinMask.Const.NORMAL_ARGB;
        state.setCoverage(0.5);
        assertEquals(1, state.inner.dirtyCount());
        assertTrue(state.setConcentration(0.42));
        assertEquals(0.42f, state.inner.depth[3]);
        version = state.inner.version;
        for (double invalid : new double[]{-1.0, Double.NaN, Double.POSITIVE_INFINITY, 1.01}) {
            state.setCoverage(invalid);
            assertFalse(state.setConcentration(invalid));
            assertEquals(version, state.inner.version);
        }
        state.setCoverage(0.49);
        assertTrue(state.inner.isEmpty());
    }
}
