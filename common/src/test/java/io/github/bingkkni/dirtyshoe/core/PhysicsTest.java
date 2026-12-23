package io.github.bingkkni.dirtyshoe.core;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PhysicsTest {
    private static double totalDepth(SoilLayer layer) {
        double sum = 0.0;

        for (float depth : layer.depth) sum += depth;
        return sum;
    }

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

    @Test
    void weatherUsesFiveTickClockAcrossBoundariesAndCaps() {
        Climate c = new Climate();

        c.tick(0.20, false, false, false, 0.75, 1.0, true, 0.0);
        assertEquals(0, c.wet);
        c.tick(0.05, false, false, false, 0.75, 1.0, true, 0.0);
        assertEquals(0.03, c.wet, 1e-8);
        c.tick(0.15, false, false, false, 0.75, 1.0, true, 0.0);
        c.tick(0.10, false, false, false, 0.0, 1.0, true, 0.0);
        assertEquals(0.015, c.wet, 1e-8);
        c.tick(10.0, false, false, false, 0.75, 1.0, true, 0.0);
        assertEquals(1.0, c.wet, 1e-8);
        c.tick(2.0, false, false, false, 1.0, 1.0, true, 0.0);
        assertEquals(1.25, c.wet, 1e-8);
        c.tick(0.25, false, false, false, 0.75, 1.0, true, 0.0);
        assertEquals(1.235, c.wet, 1e-8);
        c.tick(5.0, false, false, false, 0.75, 1.0, true, 0.0);
        assertEquals(1.0, c.wet, 1e-8);
        c.tick(20.0, false, false, false, 0.0, 1.0, true, 0.0);
        assertEquals(0.0, c.wet, 1e-8);
    }

    @Test
    void stationaryRatesAreThirtyPercentIncludingWaterResidue() {
        Climate c = new Climate();
        Climate thunder = new Climate();

        c.tick(0.25, false, true, false, 0.75, 1.0, false, 0.0);
        assertEquals(0.009, c.wet, 1e-8);
        assertEquals(0.045, c.dry, 1e-8);
        c.tick(0.25, false, false, false, 0.0, 1.0, false, 0.0);
        assertEquals(0.0045, c.wet, 1e-8);
        assertEquals(0.036, c.dry, 1e-8);
        c.tick(0.25, true, false, false, 0.0, 1.0, false, 0.0);
        assertEquals(0.0, c.dry, 1e-8);
        c.tick(0.05, false, false, false, 0.0, 1.0, false, 0.0);
        assertEquals(0.75, c.wet, 1e-8);
        c.tick(10.0, false, false, false, 0.0, 1.0, false, 0.0);
        assertEquals(0.5, c.wet, 1e-8);
        thunder.tick(0.25, false, false, false, 1.0, 1.0, false, 0.0);
        assertEquals(0.012, thunder.wet, 1e-8);
    }

    @Test
    void wetGroundFormulaMatchesExamplesAndAllSurfaceTypes() {
        Climate c = new Climate();

        c.wetCommand.set(2, -1);
        c.refresh();
        assertEquals(1.825, c.ordinaryMultiplier(1.1), 1e-8);
        assertEquals(1.75, c.ordinaryMultiplier(1.0), 1e-8);
        assertEquals(1.375, c.ordinaryMultiplier(0.5), 1e-8);
        c.wetCommand.set(5, -1);
        c.refresh();
        assertEquals(4.09375, c.ordinaryMultiplier(1.1), 1e-8);
        c.dryCommand.set(2, -1);
        c.refresh();
        assertEquals(4.09375 * 0.5, c.ordinaryMultiplier(1.1), 1e-8);
        c.wetCommand.set(0, 0);
        c.dryCommand.set(0, 0);
        c.refresh();
        assertEquals(1.1, c.ordinaryMultiplier(1.1), 1e-8);
        assertEquals(0.5, c.ordinaryMultiplier(0.5), 1e-8);
    }

    @Test
    void randomCleaningFadesScatteredPixelsAndPreservesLooseProportion() {
        SoilLayer layer = new SoilLayer();
        boolean[] mask = new boolean[LegPixel.Const.COUNT];
        SoilState.WashSession wash = new SoilState.WashSession(42L);
        long version;
        int changed = 0;
        boolean late = false;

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

    @Test
    void rainAndWetnessTakeMaximumAndDecayContinuously() {
        Climate c = new Climate();

        c.tick(0.05, true, false, false, 0.0, 1.0, true, 0.0);
        c.tick(0.05, false, false, false, 0.0, 1.0, true, 0.0);
        assertEquals(0.75, c.wet, 1e-8);
        c.tick(3.0, false, false, false, 0.0, 1.0, true, 0.0);
        assertEquals(0.5, c.wet, 1e-8);
        c.tick(12.0, false, false, false, 0.0, 1.0, true, 0.0);
        assertEquals(0.3, c.wet, 1e-8);
        c.tick(1.0, false, false, false, 1.0, 1.0, true, 0.0);
        assertEquals(0.3 - 0.3 / 45.0, c.wet, 1e-8);
        c.tick(7.0, false, false, false, 1.0, 1.0, true, 0.0);
        assertEquals(1.25, c.wet, 1e-8);
        assertEquals(3.8125, c.ordinaryMultiplier(1.0), 1e-8);
        assertEquals(0.35, Climate.decay(12.0, 0.75), 1e-8);
    }

    @Test
    void displayRoundingDoesNotQuantizeTheNetherOrManualComparison() {
        Climate c = new Climate();

        c.tick(0.05, false, false, false, 0.0, 0.35, true, 0.0);
        assertEquals(3, Climate.level(c.dry));
        assertEquals(0.35, c.ordinaryMultiplier(1.0), 1e-8);
        c.dryCommand.set(3, -1);
        c.refresh();
        assertEquals(0.25, c.ordinaryMultiplier(1.0), 1e-8);
        c.wetCommand.set(5, -1);
        c.dryCommand.set(2, -1);
        c.tick(0.05, false, false, false, 0.0, 1.0, true, 0.0);
        assertEquals(1.90625, c.ordinaryMultiplier(1.0), 1e-8);
        c.dryCommand.set(255, -1);
        c.refresh();
        assertEquals(0.0, c.ordinaryMultiplier(1.0));
    }

    @Test
    void hiddenManualEffectKeepsItsOwnCountdownAndReturnsAfterEnvironmentWeakens() {
        Climate c = new Climate();

        c.wetCommand.set(2, 120.0);
        c.tick(8.0, false, false, false, 1.0, 1.0, true, 0.0);
        assertEquals(1.25, c.wet);
        assertEquals(112.0, c.wetCommand.remaining);
        c.tick(0.05, false, false, false, 0.0, 1.0, true, 0.0);
        c.tick(20.0, false, false, false, 0.0, 1.0, true, 0.0);
        assertEquals(0.5, c.wet);
        assertEquals(2, c.wetCommand.level);
        c.tick(100.0, false, false, false, 0.0, 1.0, true, 0.0);
        assertEquals(0, c.wetCommand.level);
        assertEquals(0.0, c.wet);
    }

    @Test
    void lavaBuildsGraduallyAndWaterQuenchesIt() {
        Climate c = new Climate();

        c.tick(0.20, false, true, false, 0.0, 1.0, true, 0.0);
        assertEquals(1.0, c.ordinaryMultiplier(1.0));
        c.tick(0.05, false, true, false, 0.0, 1.0, true, 0.0);
        assertEquals(0.85, c.ordinaryMultiplier(1.0), 1e-8);
        c.tick(1.5, false, true, false, 0.0, 1.0, true, 0.0);
        assertEquals(1.0, c.dry, 1e-8);
        c.tick(0.25, false, false, false, 0.0, 1.0, true, 0.0);
        assertEquals(0.97, c.dry, 1e-8);
        c.tick(0.25, true, false, true, 0.0, 1.0, true, 0.0);
        assertEquals(0.845, c.dry, 1e-8);
        c.tick(1.75, true, false, true, 0.0, 1.0, true, 0.0);
        assertEquals(0.0, c.dry, 1e-8);
    }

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

    @Test
    void jumpingCannotRemoveAdheredDustOrSwampStains() {
        SoilLayer l = new SoilLayer();

        l.hit(0, 0, true);
        l.hit(1, 0x304c23, false);
        for (int n = 0; n < 10000; n++) l.shake();
        assertEquals(0.21, l.depth[0], 1e-5);
        assertEquals(0.3, l.depth[1], 1e-6);
    }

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

    @Test
    void sourceColorsControlAdhesionWithoutReclassifyingDirtyPixels() {
        assertEquals(1.08, SoilLayer.colorMultiplier(0xffffffff));
        assertEquals(1.08, SoilLayer.colorMultiplier(0xfff5f5dc));
        assertEquals(0.86, SoilLayer.colorMultiplier(0xff151515));
        assertEquals(0.86, SoilLayer.colorMultiplier(0xff6b4423));
        assertEquals(1.0, SoilLayer.colorMultiplier(0xffe8b98c));
    }

    @Test
    void snowAndPowderSnowWetnessDecayAlignsWithFiveTickClock() {
        Climate c = new Climate();
        Climate still = new Climate();

        c.tick(0.05, false, false, false, 0.0, 1.0, true, 0.5);
        assertEquals(0.5, c.wet, 1e-8);
        assertEquals(2, Climate.level(c.wet));
        assertEquals(-1.0, c.remaining(true), 1e-8);
        c.tick(0.20, false, false, false, 0.0, 1.0, true, 0.3);
        assertEquals(0.475, c.wet, 1e-8);
        assertEquals(-1.0, c.remaining(true), 1e-8);
        c.tick(2.0, false, false, false, 0.0, 1.0, true, 0.3);
        assertEquals(0.3, c.wet, 1e-8);
        assertEquals(-1.0, c.remaining(true), 1e-8);
        c.tick(1.0, false, false, false, 0.0, 1.0, true, 0.0);
        assertEquals(0.2, c.wet, 1e-8);
        assertEquals(2.0, c.remaining(true), 1e-8);
        c.tick(2.0, false, false, false, 0.0, 1.0, true, 0.0);
        assertEquals(0.0, c.wet, 1e-8);
        still.tick(0.05, false, false, false, 0.0, 1.0, false, 0.5);
        assertEquals(0.5, still.wet, 1e-8);
        still.tick(0.20, false, false, false, 0.0, 1.0, false, 0.0);
        assertEquals(0.4925, still.wet, 1e-8);
        still.tick(0.75, false, false, false, 0.0, 1.0, false, 0.0);
        assertEquals(0.47, still.wet, 1e-8);
        assertTrue(still.remaining(true) > 15.0);
    }

    @Test
    void snowWashingRespectsContactMaskAndConfiguredRates() {
        SoilLayer layer = new SoilLayer();
        boolean[] lower = new boolean[LegPixel.Const.COUNT];
        boolean[] all = new boolean[LegPixel.Const.COUNT];
        double upperBefore = 0.0;
        double upperAfter = 0.0;
        double lowerBefore;
        double beforePowder;

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            layer.hit(i, 0, true);
            lower[i] = LegPixel.ALL.get(i).height() <= 2.0;
        }
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (!lower[i]) upperBefore += layer.depth[i];
        }
        lowerBefore = totalDepth(layer) - upperBefore;
        new SoilState.WashSession(7L).wash(List.of(layer), lower, 0.5, 0.02);
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (!lower[i]) upperAfter += layer.depth[i];
        }
        assertEquals(upperBefore, upperAfter, 1e-6);
        assertEquals(lowerBefore * 0.98, totalDepth(layer) - upperAfter, 1e-4);
        Arrays.fill(all, true);
        beforePowder = totalDepth(layer);
        new SoilState.WashSession(7L).wash(List.of(layer), all, 0.5, 0.05);
        assertEquals(beforePowder * 0.95, totalDepth(layer), 1e-4);
    }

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

    @Test
    void washThresholdKeepsDirtyCountExactAndEncodable() throws Exception {
        SoilLayer layer = new SoilLayer();
        SoilState state = new SoilState(7L);
        SoilState reloaded = new SoilState(8L);
        boolean[] all = new boolean[LegPixel.Const.COUNT];
        SoilState.WashSession wash = new SoilState.WashSession(9L);
        SoilLayer shaken = new SoilLayer();
        DirtyShoeCodec.PlayerPersistenceData saved;
        DirtyShoeCodec.PlayerPersistenceData decoded;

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

    @Test
    void commandInputRejectsInvalidInputsAndFormatsLevels() {
        assertEquals(0.5, CommandInput.parsePercent("50%").orElseThrow(), 1e-8);
        assertEquals(1.0, CommandInput.parsePercent("100").orElseThrow(), 1e-8);
        assertTrue(CommandInput.parsePercent("-1%").isEmpty());
        assertTrue(CommandInput.parsePercent("101%").isEmpty());
        assertTrue(CommandInput.parsePercent("NaN").isEmpty());
        assertEquals(-1.0, CommandInput.parseDuration("infinity").orElseThrow(), 1e-8);
        assertEquals(60.0, CommandInput.parseDuration("60").orElseThrow(), 1e-8);
        assertTrue(CommandInput.parseDuration("0").isEmpty());
        assertTrue(CommandInput.parseDuration("-5").isEmpty());
        assertTrue(CommandInput.isValidAction(DirtyShoeProtocol.Action.SET_COVERAGE, 0.5, 0));
        assertFalse(CommandInput.isValidAction(DirtyShoeProtocol.Action.SET_COVERAGE, 1.5, 0));
        assertFalse(CommandInput.isValidAction(DirtyShoeProtocol.Action.EFFECT_WET, -5.0, 2));
        assertFalse(CommandInput.isValidAction(DirtyShoeProtocol.Action.EFFECT_DRY, 30.0, 256));
        assertEquals("IV", CommandInput.formatLevel(4));
        assertEquals("11", CommandInput.formatLevel(11));
        assertTrue(CommandInput.isProgrammerArt(List.of("vanilla", "minecraft:programmer_art")));
        assertFalse(CommandInput.isProgrammerArt(List.of("vanilla")));
    }
}
