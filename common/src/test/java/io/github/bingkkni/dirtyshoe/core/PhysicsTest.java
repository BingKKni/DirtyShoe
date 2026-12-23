package io.github.bingkkni.dirtyshoe.core;

import org.junit.jupiter.api.Test;
import java.util.Arrays;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;

class PhysicsTest {
    @Test void armorToggleBypassesEquipmentAndRestoresItsExistingSoil() {
        SoilState s = new SoilState(42);
        s.boots = new SoilLayer(); s.leggings = new SoilLayer();
        Arrays.fill(s.outer.original, 0xffb6a58d);
        s.boots.hit(0, 0, true);
        assertSame(s.boots, s.target(0));
        s.armorCheck = false;
        assertSame(s.outer, s.target(0)); assertSame(s.outer, s.exposed(0));
        assertEquals(List.of(s.outer, s.inner), s.layers());
        s.walk(32000, 1);
        boolean[] mask = new boolean[LegPixel.COUNT]; Arrays.fill(mask, true);
        s.stain(mask, .5, .8, 0x617b64);
        s.shake();
        new SoilState.WashSession(42).wash(s.layers(), mask, .5, .05);
        assertEquals(.3, s.boots.depth[0], 1e-6);
        assertEquals(0, s.leggings.concentration());
        assertTrue(s.outer.concentration() > 0);
        s.outer.clear(); s.inner.clear();
        s.rightOuter = false;
        assertSame(s.inner, s.target(0));
        s.armorCheck = true;
        assertSame(s.boots, s.target(0)); assertSame(s.boots, s.exposed(0));
        assertEquals(4, s.layers().size());
    }
    private static double totalDepth(SoilLayer layer) {
        double sum = 0;
        for (float depth : layer.depth) sum += depth;
        return sum;
    }
    @Test void weatherUsesFiveTickClockAcrossBoundariesAndCaps() {
        Climate c = new Climate();
        c.tick(.20, false, false, false, .75, 1);
        assertEquals(0, c.wet);
        c.tick(.05, false, false, false, .75, 1);
        assertEquals(.03, c.wet, 1e-8);
        c.tick(.15, false, false, false, .75, 1);
        c.tick(.10, false, false, false, 0, 1);
        assertEquals(.015, c.wet, 1e-8);
        c.tick(10, false, false, false, .75, 1);
        assertEquals(1, c.wet, 1e-8);
        c.tick(2, false, false, false, 1, 1);
        assertEquals(1.25, c.wet, 1e-8);
        c.tick(.25, false, false, false, .75, 1);
        assertEquals(1.235, c.wet, 1e-8);
        c.tick(5, false, false, false, .75, 1);
        assertEquals(1, c.wet, 1e-8);
        c.tick(20, false, false, false, 0, 1);
        assertEquals(0, c.wet, 1e-8);
    }
    @Test void stationaryRatesAreThirtyPercentIncludingWaterResidue() {
        Climate c = new Climate();
        c.tick(.25, false, true, false, .75, 1, false);
        assertEquals(.009, c.wet, 1e-8);
        assertEquals(.045, c.dry, 1e-8);
        c.tick(.25, false, false, false, 0, 1, false);
        assertEquals(.0045, c.wet, 1e-8);
        assertEquals(.036, c.dry, 1e-8);
        c.tick(.25, true, false, false, 0, 1, false);
        assertEquals(0, c.dry, 1e-8);
        c.tick(.05, false, false, false, 0, 1, false);
        assertEquals(.75, c.wet, 1e-8);
        c.tick(10, false, false, false, 0, 1, false);
        assertEquals(.5, c.wet, 1e-8);
        Climate thunder = new Climate();
        thunder.tick(.25, false, false, false, 1, 1, false);
        assertEquals(.012, thunder.wet, 1e-8);
    }
    @Test void wetGroundFormulaMatchesExamplesAndAllSurfaceTypes() {
        Climate c = new Climate();
        c.wetCommand.set(2, -1); c.refresh();
        assertEquals(1.825, c.ordinaryMultiplier(1.1), 1e-8);
        assertEquals(1.75, c.ordinaryMultiplier(1), 1e-8);
        assertEquals(1.375, c.ordinaryMultiplier(.5), 1e-8);
        c.wetCommand.set(5, -1); c.refresh();
        assertEquals(4.09375, c.ordinaryMultiplier(1.1), 1e-8);
        c.dryCommand.set(2, -1); c.refresh();
        assertEquals(4.09375 * .5, c.ordinaryMultiplier(1.1), 1e-8);
        c.wetCommand.set(0, 0); c.dryCommand.set(0, 0); c.refresh();
        assertEquals(1.1, c.ordinaryMultiplier(1.1), 1e-8);
        assertEquals(.5, c.ordinaryMultiplier(.5), 1e-8);
    }
    @Test void randomCleaningFadesScatteredPixelsAndPreservesLooseProportion() {
        SoilLayer layer = new SoilLayer(); boolean[] mask = new boolean[LegPixel.COUNT];
        for (int i = 0; i < 100; i++) { layer.hit(i, 0, true); mask[i] = true; }
        var wash = new SoilState.WashSession(42);
        long version = layer.version;
        assertEquals(0, wash.wash(List.of(layer), mask, .5, .05));
        assertEquals(28.5, totalDepth(layer), 1e-5);
        int changed = 0; boolean late = false;
        for (int i = 0; i < 100; i++) {
            if (layer.depth[i] < .29) { changed++; late |= i >= 50; }
            assertTrue(layer.dirty(i));
            assertEquals(.3, layer.loose[i] / layer.depth[i], 1e-6);
        }
        assertEquals(30, changed); assertTrue(late); assertTrue(layer.version > version);
    }
    @Test void layerPriorityIsLocalAndSmallTravelAccumulates() {
        SoilLayer outer = new SoilLayer(), inner = new SoilLayer();
        outer.hit(0, 0, true); inner.hit(0, 0, true); inner.hit(1, 0, true);
        boolean[] mask = new boolean[LegPixel.COUNT]; mask[0] = mask[1] = true;
        var wash = new SoilState.WashSession(42);
        wash.wash(List.of(outer, inner), mask, .2, .05);
        assertEquals(.3, outer.depth[0], 1e-6);
        wash.wash(List.of(outer, inner), mask, .3, .05);
        assertEquals(.3, inner.depth[0], 1e-6);
        for (int n = 0; n < 3; n++) wash.wash(List.of(outer, inner), mask, .5, .05);
        assertTrue(outer.dirty(0)); assertTrue(inner.depth[1] < .3f);
        assertEquals(.3, inner.depth[0], 1e-6);
    }
    @Test void lavaWashesTenPixelsInTwoBlocksWithoutTouchingDrySkin() {
        SoilLayer layer = new SoilLayer(); boolean[] wet = new boolean[LegPixel.COUNT];
        for (int i = 0; i < 11; i++) layer.hit(i, 0, true);
        Arrays.fill(wet, 0, 10, true);
        var wash = new SoilState.WashSession();
        assertEquals(0, wash.wash(List.of(layer), wet, 0, .30));
        assertEquals(0, wash.wash(List.of(layer), wet, .5, .30));
        assertEquals(2.1, totalDepth(layer) - layer.depth[10], 1e-6);
        for (int i = 0; i < 3; i++) wash.wash(List.of(layer), wet, .5, .30);
        assertTrue(layer.dirty(10));
        assertEquals(0, layer.coverage(i -> wet[i]));
    }
    @Test void waterUsesFractionalFixedBudgetAndNeverRoundsEveryStepUp() {
        SoilLayer layer = new SoilLayer(); boolean[] wet = new boolean[LegPixel.COUNT];
        for (int i = 0; i < 10; i++) { layer.hit(i, 0, true); wet[i] = true; }
        var wash = new SoilState.WashSession();
        assertEquals(0, wash.wash(List.of(layer), wet, .5, .05));
        assertEquals(0, wash.wash(List.of(layer), wet, .5, .05));
        assertEquals(2.7, totalDepth(layer), 1e-6);
        for (int n = 0; n < 18; n++) wash.wash(List.of(layer), wet, .5, .05);
        assertEquals(0, layer.concentration());
    }
    @Test void cleaningStartsOutsideAndPreservesCoveredInnerLayerUntilBudgetReachesIt() {
        var outer = new SoilLayer(); var inner = new SoilLayer();
        outer.hit(0, 0, true); inner.hit(0, 0, true);
        boolean[] mask = new boolean[LegPixel.COUNT]; mask[0] = true;
        new SoilState.WashSession().wash(List.of(outer, inner), mask, .5, .5);
        assertFalse(outer.dirty(0)); assertTrue(inner.dirty(0));
    }
    @Test void rainAndWetnessTakeMaximumAndDecayContinuously() {
        Climate c = new Climate(); c.tick(.05, true, false, false, 0, 1);
        c.tick(.05, false, false, false, 0, 1);
        assertEquals(.75, c.wet, 1e-8);
        c.tick(3, false, false, false, 0, 1); assertEquals(.5, c.wet, 1e-8);
        c.tick(12, false, false, false, 0, 1); assertEquals(.3, c.wet, 1e-8);
        c.tick(1, false, false, false, 1, 1); assertEquals(.3 - .3 / 45, c.wet, 1e-8);
        c.tick(7, false, false, false, 1, 1); assertEquals(1.25, c.wet, 1e-8);
        assertEquals(3.8125, c.ordinaryMultiplier(), 1e-8);
        assertEquals(.35, Climate.decay(12, .75), 1e-8);
    }
    @Test void displayRoundingDoesNotQuantizeTheNetherOrManualComparison() {
        Climate c = new Climate(); c.tick(.05, false, false, false, 0, .35);
        assertEquals(3, Climate.level(c.dry)); assertEquals(.35, c.ordinaryMultiplier(), 1e-8);
        c.dryCommand.set(3, -1); c.refresh(); assertEquals(.25, c.ordinaryMultiplier(), 1e-8);
        c.wetCommand.set(5, -1); c.dryCommand.set(2, -1); c.tick(.05, false, false, false, 0, 1);
        assertEquals(1.90625, c.ordinaryMultiplier(), 1e-8);
        c.dryCommand.set(255, -1); c.refresh(); assertEquals(0, c.ordinaryMultiplier());
    }
    @Test void hiddenManualEffectKeepsItsOwnCountdownAndReturnsAfterEnvironmentWeakens() {
        Climate c = new Climate(); c.wetCommand.set(2, 120);
        c.tick(8, false, false, false, 1, 1);
        assertEquals(1.25, c.wet); assertEquals(112, c.wetCommand.remaining);
        c.tick(.05, false, false, false, 0, 1);
        c.tick(20, false, false, false, 0, 1);
        assertEquals(.5, c.wet); assertEquals(2, c.wetCommand.level);
        c.tick(100, false, false, false, 0, 1);
        assertEquals(0, c.wetCommand.level); assertEquals(0, c.wet);
    }
    @Test void lavaBuildsGraduallyAndWaterQuenchesIt() {
        Climate c = new Climate(); c.tick(.20, false, true, false, 0, 1);
        assertEquals(1, c.ordinaryMultiplier());
        c.tick(.05, false, true, false, 0, 1);
        assertEquals(.85, c.ordinaryMultiplier(), 1e-8);
        c.tick(1.5, false, true, false, 0, 1); assertEquals(1, c.dry, 1e-8);
        c.tick(.25, false, false, false, 0, 1); assertEquals(.97, c.dry, 1e-8);
        c.tick(.25, true, false, true, 0, 1); assertEquals(.845, c.dry, 1e-8);
        c.tick(1.75, true, false, true, 0, 1); assertEquals(0, c.dry, 1e-8);
    }
    @Test void hitsDarkenByThirtyTwentyTwentyThenFiveAndArmorProtectsUntilSeventy() {
        SoilState state = new SoilState(42); state.boots = new SoilLayer();
        for (int n = 0; n < 2; n++) { assertSame(state.boots, state.target(0)); state.target(0).hit(0, 0, true); }
        assertEquals(.5, state.boots.depth[0], 1e-6);
        state.target(0).hit(0, 0, true);
        assertEquals(.7, state.boots.depth[0], 1e-6); assertSame(state.inner, state.target(0));
        state.boots.hit(0, 0, true); assertEquals(.75, state.boots.depth[0], 1e-6);
        for (int n = 0; n < 100; n++) state.boots.hit(0, 0, true);
        assertEquals(.95, state.boots.depth[0], 1e-6);
    }
    @Test void jumpingCannotRemoveAdheredDustOrSwampStains() {
        SoilLayer l = new SoilLayer(); l.hit(0, 0, true); l.hit(1, 0x304c23, false);
        for (int n = 0; n < 10000; n++) l.shake();
        assertEquals(.21, l.depth[0], 1e-5); assertEquals(.3, l.depth[1], 1e-6);
    }
    @Test void swampCoverageIsCappedLocallyAndExistingHigherCoverageIsNotWashedAway() {
        SoilState s = new SoilState(1); boolean[] mask = new boolean[LegPixel.COUNT];
        Arrays.fill(mask, 0, 100, true);
        for (int n = 0; n < 100; n++) s.stain(mask, .08, .5, 0x617b64);
        assertEquals(.5, s.inner.coverage(i -> mask[i]), 1e-8);
        assertEquals(0, s.inner.coverage(i -> !mask[i]));
        for (int n = 0; n < 100; n++) s.stain(mask, .08, .8, 0x617b64);
        assertEquals(.8, s.inner.coverage(i -> mask[i]), 1e-8);
        for (int n = 0; n < 10; n++) s.stain(mask, .08, .5, 0x617b64);
        assertEquals(.8, s.inner.coverage(i -> mask[i]), 1e-8);
    }
    @Test void commandsKeepCoverageAndConcentrationIndependent() {
        SoilState s = new SoilState(1); s.setCoverage(.5);
        assertEquals(.5, s.inner.coverage(i -> true));
        assertEquals(.3, s.inner.concentration(), 1e-6);
        assertTrue(s.setConcentration(.9)); assertEquals(.5, s.inner.coverage(i -> true));
        assertEquals(.9, s.inner.concentration(), 1e-6);
        s.setCoverage(0); assertFalse(s.setConcentration(.3));
    }
    @Test void waterCanWashDustThatArrivesAfterEnteringWithCleanSkin() {
        SoilLayer l = new SoilLayer(); boolean[] mask = new boolean[LegPixel.COUNT]; mask[0] = true;
        var wash = new SoilState.WashSession();
        wash.observe(List.of(l), mask);
        wash.wash(List.of(l), mask, .5, .05);
        l.hit(0, 0, true);
        for (int n = 0; n < 20; n++) wash.wash(List.of(l), mask, .5, .05);
        assertFalse(l.dirty(0));
    }
    @Test void sourceColorsControlAdhesionWithoutReclassifyingDirtyPixels() {
        assertEquals(1.08, SoilLayer.colorMultiplier(0xffffffff));
        assertEquals(1.08, SoilLayer.colorMultiplier(0xfff5f5dc));
        assertEquals(.86, SoilLayer.colorMultiplier(0xff151515));
        assertEquals(.86, SoilLayer.colorMultiplier(0xff6b4423));
        assertEquals(1, SoilLayer.colorMultiplier(0xffe8b98c));
    }
    @Test void snowAndPowderSnowWetnessDecayAlignsWithFiveTickClock() {
        Climate c = new Climate();
        c.tick(.05, false, false, false, 0, 1, true, .5);
        assertEquals(.5, c.wet, 1e-8);
        assertEquals(2, Climate.level(c.wet));
        assertEquals(-1, c.remaining(true), 1e-8);
        // Stepping from ordinary snow (50%) into powder snow (30%) decays smoothly toward 30%.
        c.tick(.20, false, false, false, 0, 1, true, .3);
        assertEquals(.475, c.wet, 1e-8);
        assertEquals(-1, c.remaining(true), 1e-8);
        c.tick(2.0, false, false, false, 0, 1, true, .3);
        assertEquals(.3, c.wet, 1e-8);
        assertEquals(-1, c.remaining(true), 1e-8);
        // Leaving powder snow decays -10% per 20 ticks (1s) while moving.
        c.tick(1.0, false, false, false, 0, 1, true, 0);
        assertEquals(.2, c.wet, 1e-8);
        assertEquals(2.0, c.remaining(true), 1e-8);
        c.tick(2.0, false, false, false, 0, 1, true, 0);
        assertEquals(0, c.wet, 1e-8);
        // Ordinary snow decays at 30% rate while stationary (-3% per 20 ticks).
        Climate still = new Climate();
        still.tick(.05, false, false, false, 0, 1, false, .5);
        assertEquals(.5, still.wet, 1e-8);
        still.tick(.20, false, false, false, 0, 1, false, 0);
        assertEquals(.4925, still.wet, 1e-8);
        still.tick(.75, false, false, false, 0, 1, false, 0);
        assertEquals(.47, still.wet, 1e-8);
        assertTrue(still.remaining(true) > 15);
    }
    @Test void snowWashingRespectsContactMaskAndConfiguredRates() {
        SoilLayer layer = new SoilLayer();
        boolean[] lower = new boolean[LegPixel.COUNT];
        for (int i = 0; i < LegPixel.COUNT; i++) {
            layer.hit(i, 0, true);
            lower[i] = LegPixel.ALL.get(i).height() <= 2;
        }
        double upperBefore = 0;
        for (int i = 0; i < LegPixel.COUNT; i++) if (!lower[i]) upperBefore += layer.depth[i];
        double lowerBefore = totalDepth(layer) - upperBefore;
        var snowWash = new SoilState.WashSession(7);
        snowWash.wash(List.of(layer), lower, .5, .02);
        double upperAfter = 0;
        for (int i = 0; i < LegPixel.COUNT; i++) if (!lower[i]) upperAfter += layer.depth[i];
        assertEquals(upperBefore, upperAfter, 1e-6);
        assertEquals(lowerBefore * .98, totalDepth(layer) - upperAfter, 1e-4);
        var powderWash = new SoilState.WashSession(7);
        boolean[] all = new boolean[LegPixel.COUNT];
        Arrays.fill(all, true);
        double beforePowder = totalDepth(layer);
        powderWash.wash(List.of(layer), all, .5, .05);
        assertEquals(beforePowder * .95, totalDepth(layer), 1e-4);
    }
    @Test void surfaceRulesCoverAllVersionsAndRespectPrecedence() {
        // 0.02x glass & natural ice (incl. 26.4 brittle_ice & chiseled_packed_ice)
        assertEquals(0.02, SurfaceRules.factorByBlockName("minecraft:tinted_glass"));
        assertEquals(0.02, SurfaceRules.factorByBlockName("minecraft:brittle_ice"));
        assertEquals(0.02, SurfaceRules.factorByBlockName("minecraft:chiseled_packed_ice"));
        // 0.15x 26.4 packed ice bricks
        assertEquals(0.15, SurfaceRules.factorByBlockName("minecraft:packed_ice_bricks"));
        assertEquals(0.15, SurfaceRules.factorByBlockName("minecraft:packed_ice_brick_stairs"));
        // 0.2x glazed terracotta (before terracotta) & crystals
        assertEquals(0.2, SurfaceRules.factorByBlockName("minecraft:white_glazed_terracotta"));
        assertEquals(0.2, SurfaceRules.factorByBlockName("minecraft:amethyst_block"));
        assertEquals(0.2, SurfaceRules.factorByBlockName("minecraft:ice_crystal"));
        // 0.3x snow & 26.4 snow bricks (powder_snow remains 1.0)
        assertEquals(0.3, SurfaceRules.factorByBlockName("minecraft:snow"));
        assertEquals(0.3, SurfaceRules.factorByBlockName("minecraft:snow_block"));
        assertEquals(0.3, SurfaceRules.factorByBlockName("minecraft:snow_bricks"));
        assertEquals(1.0, SurfaceRules.factorByBlockName("minecraft:powder_snow"));
        // 0.4x indoor carpet (not moss_carpet) & obsidian
        assertEquals(0.4, SurfaceRules.factorByBlockName("minecraft:carpet"));
        assertEquals(0.4, SurfaceRules.factorByBlockName("minecraft:red_carpet"));
        assertEquals(0.4, SurfaceRules.factorByBlockName("minecraft:obsidian"));
        // 0.5x smooth/polished, concrete (incl. 1.12.2 & 26.3), quartz, wool (incl. 26.3), metals
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:polished_calcite_bricks"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:polished_sulfur"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:polished_cinnabar"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:concrete"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:white_concrete"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:white_concrete_stairs"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:blue_wool_slab"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:quartz_pillar"));
        assertEquals(0.5, SurfaceRules.factorByBlockName("minecraft:iron_block"));
        // 0.7x cut stone/unoxidized cut copper & calcite (incl. 26.4)
        assertEquals(0.7, SurfaceRules.factorByBlockName("minecraft:cut_sandstone"));
        assertEquals(0.7, SurfaceRules.factorByBlockName("minecraft:waxed_cut_copper_slab"));
        assertEquals(1.0, SurfaceRules.factorByBlockName("minecraft:oxidized_cut_copper"));
        assertEquals(0.7, SurfaceRules.factorByBlockName("minecraft:calcite"));
        assertEquals(0.7, SurfaceRules.factorByBlockName("minecraft:calcite_pillar"));
        // 1.5x concrete powder (before concrete), coal, 26.2 potent_sulfur
        assertEquals(1.5, SurfaceRules.factorByBlockName("minecraft:concrete_powder"));
        assertEquals(1.5, SurfaceRules.factorByBlockName("minecraft:white_concrete_powder"));
        assertEquals(1.5, SurfaceRules.factorByBlockName("minecraft:coal_block"));
        assertEquals(1.5, SurfaceRules.factorByBlockName("minecraft:potent_sulfur"));
        // 1.4x suspicious_sand, packed_mud, nylium
        assertEquals(1.4, SurfaceRules.factorByBlockName("minecraft:suspicious_sand"));
        assertEquals(1.4, SurfaceRules.factorByBlockName("minecraft:packed_mud"));
        assertEquals(1.4, SurfaceRules.factorByBlockName("minecraft:crimson_nylium"));
        // 1.3x suspicious_gravel, leaf_litter, sculk, dripstone, 26.2 sulfur
        assertEquals(1.3, SurfaceRules.factorByBlockName("minecraft:suspicious_gravel"));
        assertEquals(1.3, SurfaceRules.factorByBlockName("minecraft:leaf_litter"));
        assertEquals(1.3, SurfaceRules.factorByBlockName("minecraft:sculk"));
        assertEquals(1.3, SurfaceRules.factorByBlockName("minecraft:dripstone_block"));
        assertEquals(1.3, SurfaceRules.factorByBlockName("minecraft:sulfur"));
        // 1.2x cobbled_deepslate, moss/pale_moss, blackstone, tuff, cinnabar, sandstone, terracotta (incl. 1.8/1.12), cracked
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
        // Default 1.0x
        assertEquals(1.0, SurfaceRules.factorByBlockName("minecraft:stone"));
        assertEquals(1.0, SurfaceRules.factorByBlockName("minecraft:oak_planks"));
    }

    @Test void washThresholdKeepsDirtyCountExactAndEncodable() throws Exception {
        // 16-bit quantized 0.30f/0.50f/0.70f leave +7.63e-6 after 0.05 wash steps, strictly inside (1e-7, 1e-5].
        SoilLayer layer = new SoilLayer();
        layer.restorePixel(0, 19661 / 65535f, 0, 0x171719, 1);
        layer.restorePixel(1, 32768 / 65535f, 0, 0x171719, 2);
        layer.restorePixel(2, 45875 / 65535f, 0, 0x171719, 3);
        for (int n = 0; n < 6; n++) layer.wash(0, 0.05);
        for (int n = 0; n < 10; n++) layer.wash(1, 0.05);
        for (int n = 0; n < 14; n++) layer.wash(2, 0.05);
        assertEquals(0, layer.dirtyCount());
        assertTrue(layer.isEmpty());
        for (int i = 0; i < 3; i++) assertFalse(layer.dirty(i));

        // Full walk -> save/reload -> water wash -> encode/decode round-trip must never corrupt packet encoding.
        SoilState state = new SoilState(7);
        Arrays.fill(state.outer.original, 0xffb6a58d);
        state.walk(2000, 1.0);
        var saved = DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.encodePlayerData(
            DirtyShoeCodec.PlayerPersistenceData.capture(state, new Climate())));
        SoilState reloaded = new SoilState(8);
        Arrays.fill(reloaded.outer.original, 0xffb6a58d);
        saved.applyTo(reloaded, new Climate());

        boolean[] all = new boolean[LegPixel.COUNT];
        Arrays.fill(all, true);
        var wash = new SoilState.WashSession(9);
        for (int step = 0; step < 300 && (!reloaded.inner.isEmpty() || !reloaded.outer.isEmpty()); step++) {
            wash.wash(reloaded.layers(), all, 0.5, 0.05);
            // Every intermediate snapshot must encode and decode cleanly on the server.
            var decoded = DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.encodePlayerData(
                DirtyShoeCodec.PlayerPersistenceData.capture(reloaded, new Climate())));
            assertEquals(reloaded.inner.dirtyCount(), decoded.inner.dirtyCount());
            assertEquals(reloaded.outer.dirtyCount(), decoded.outer.dirtyCount());
        }
        assertTrue(reloaded.inner.isEmpty());
        assertTrue(reloaded.outer.isEmpty());

        // Shake crossing the dirty threshold must also keep dirtyCount exact and clean out residuals.
        SoilLayer shaken = new SoilLayer();
        shaken.restorePixel(5, 0.00001002f, 0.00001002f, 0x171719, 1);
        shaken.shake();
        assertEquals(0, shaken.dirtyCount());
        assertEquals(0f, shaken.depth[5]);
        assertEquals(0f, shaken.loose[5]);
    }
}
