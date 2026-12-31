package io.github.bingkkni.dirtyshoe.core;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.ActionSettings;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.RainSettings;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.physics.StainMaterial;
import io.github.bingkkni.dirtyshoe.core.physics.SurfaceRules;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.CommandInput;
import io.github.bingkkni.dirtyshoe.core.session.DirtyMessages;
import java.io.IOException;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.lang.reflect.Method;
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
    // 起跳与落地的步态独立计量，默认倍率下也与整段同速结算一致
    @Test
    void jumpGaits() {
        double expected;
        double sprint;
        ActionSettings actions = new ActionSettings();
        PlayerSimulation sim;

        for (double scale : List.of(0.0, 1.0)) {
            actions.sprintDirt = scale;
            // 分别计算两段位移实际适用的扬尘倍率
            sprint = PlayerSimulation.Const.SPRINT_FACTOR * scale;
            for (boolean airborne : List.of(false, true)) {
                for (boolean landing : List.of(false, true)) {
                    sim = new PlayerSimulation(new SoilState(1), new Climate(), 2);
                    move(sim, actions, 0, airborne, MediumContact.Const.EMPTY);
                    sim.step(new PlayerSimulation.StepInput(2, 1, 0, false, true, airborne, false, false, true, true, true,
                        1, 0, 0, 0, null, actions, 1, MediumContact.Const.EMPTY, false, PlayerSimulation.RuntimeModifiers.Const.NONE));
                    assertEquals(0, sim.soil.dustBudget());
                    move(sim, actions, 3, landing, MediumContact.Const.EMPTY);
                    // 两段位移长度不同，可识别落地步态覆盖起跳步态的错误
                    expected = (2 * (airborne ? sprint : 1) + (landing ? sprint : 1)) * PlayerSimulation.Const.DRY_JUMP_FACTOR
                        // 按颜色倍率和行走基准换算沾灰预算
                        * SoilState.Const.COLOR_MAX_MULTIPLIER / SoilState.Const.WALK_DIVISOR;
                    assertEquals(expected, sim.soil.dustBudget(), 1e-14);
                }
            }
        }
    }

    // 浅水落地保留两段步态的距离，悬空入水则丢弃整段跳跃
    @Test
    void waterContactSettlesJumpOnlyOnLanding() {
        double expected;
        ActionSettings actions = new ActionSettings();
        MediumContact water = new MediumContact();
        PlayerSimulation sim;

        water.hasWater = water.water[0] = true;
        actions.dryJumpDirt = 0;
        for (boolean grounded : List.of(true, false)) {
            sim = new PlayerSimulation(new SoilState(1), new Climate(), 2);
            move(sim, actions, 0, false, MediumContact.Const.EMPTY);
            sim.step(new PlayerSimulation.StepInput(2, 1, 0, false, true, true, false, false, true, true, true,
                1, 0, 0, 0, null, actions, 1, MediumContact.Const.EMPTY, false, PlayerSimulation.RuntimeModifiers.Const.NONE));
            sim.step(new PlayerSimulation.StepInput(3, 0, 0, grounded, false, false, false, false, true, true, true,
                1, 0, 0, 0, null, actions, 1, water, false, PlayerSimulation.RuntimeModifiers.Const.NONE));
            // 按涉水步行倍率折算空中疾跑段和落地步行段，湿跳不受干跳开关影响
            expected = grounded ? (2 * PlayerSimulation.Const.SPRINT_FACTOR + 1) * sim.currentMultiplier
                // 将加权距离换算为未满一次沾灰的预算
                * SoilState.Const.COLOR_MAX_MULTIPLIER / SoilState.Const.WALK_DIVISOR : 0;
            if (grounded) assertTrue(expected > 0);
            assertEquals(expected, sim.soil.dustBudget(), 1e-14);
            // 原地触地不得补算已取消或已结算的跳跃
            move(sim, actions, 3, false, water);
            assertEquals(expected, sim.soil.dustBudget(), 1e-14);
        }
    }

    // 切换涉水与游泳后旧步距不得再次参与清洗
    @Test
    void switchWaterGait() {
        ActionSettings actions = new ActionSettings();
        MediumContact water = new MediumContact();
        SoilState soil = new SoilState(7);
        PlayerSimulation sim = new PlayerSimulation(soil, new Climate(), 8);

        actions.waterSwimWash = 1000;
        water.hasWater = water.water[0] = true;
        soil.inner.restorePixel(0, 0.5f, 0, 0, 1);
        sim.tickContacts(water, false, false, true, 0.49, 0.49, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        sim.tickContacts(water, false, true, true, 0, 0.001, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0.5, soil.inner.depth[0]);
        sim.tickContacts(water, false, false, true, 0.01, 0.01, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0.5, soil.inner.depth[0]);
        sim.tickContacts(water, false, true, true, 0, 0.049, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0.5, soil.inner.depth[0]);
        sim.tickContacts(water, false, true, true, 0, 0.001, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0, soil.inner.depth[0]);
    }

    // 超长距离清空已有污渍后，精确余量应能触发下一次清洗
    @Test
    void hugeWashRemainder() {
        // 用非二进制精确步长构造会被大数相减吞掉的余量
        double step = SoilState.Const.WASH_STEP_DISTANCE / 3;
        // 从长距离清洗后的累计余量反推下次触发所需步距
        double remaining = step - (0.01 + 1e15 % step) % step;
        boolean[] mask = {true};
        SoilState soil = new SoilState(1);
        SoilState.WashSession session = new SoilState.WashSession(2);

        soil.inner.restorePixel(0, 0.5f, 0, 0, 1);
        session.wash(soil.layers(), mask, 0.01, 3);
        assertEquals(1, session.wash(soil.layers(), mask, 1e15, 3));
        soil.inner.restorePixel(0, 0.5f, 0, 0, 1);
        // 保留少量未走完的步距以验证不会提前清洗
        assertEquals(0, session.wash(soil.layers(), mask, remaining - 0.001, 3));
        assertEquals(1, session.wash(soil.layers(), mask, 0.001, 3));
        soil.inner.restorePixel(0, 0.5f, 0, 0, 1);
        assertEquals(1, session.wash(soil.layers(), mask, Double.MAX_VALUE, 3));
    }

    // 关闭涉水清洗释放残余步距，超额比例按更短步距触发
    @Test
    void washScaleAndSessionRelease() {
        ActionSettings actions = new ActionSettings();
        MediumContact water = new MediumContact();
        SoilState soil = new SoilState(7);
        PlayerSimulation sim = new PlayerSimulation(soil, new Climate(), 8);

        water.hasWater = water.water[0] = water.water[1] = water.cauldron[1] = true;
        soil.inner.restorePixel(0, 0.5f, 0, 0, 1);
        soil.inner.restorePixel(1, 0.5f, 0, 0, 1);
        sim.tickContacts(water, false, false, true, 0.4, 0.4, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        actions.waterWalkWash = 0;
        sim.tickContacts(water, false, false, true, 0.5, 0.5, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0.5, soil.inner.depth[0]);
        assertEquals(0.475, soil.inner.depth[1], 1e-6);
        actions.waterWalkWash = 40;
        actions.cauldronWash = 0;
        sim.tickContacts(water, false, false, true, 0.24, 0.24, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0.5, soil.inner.depth[0]);
        sim.tickContacts(water, false, false, true, 0.01, 0.01, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0, soil.inner.depth[0]);
        assertEquals(0.475, soil.inner.depth[1], 1e-6);
        actions.waterSwimWash = 1000;
        soil.inner.restorePixel(0, 0.5f, 0, 0, 1);
        sim.tickContacts(water, false, true, true, 0, 0.05, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0, soil.inner.depth[0]);
    }

    // 同时接触不同介质时，各自倍率只影响对应像素
    @Test
    void independentWashMasks() {
        ActionSettings actions = new ActionSettings();
        MediumContact contact = new MediumContact();
        SoilState soil = new SoilState(4);
        PlayerSimulation sim = new PlayerSimulation(soil, new Climate(), 5);

        contact.hasLava = contact.lava[0] = true;
        contact.hasSnow = contact.snow[1] = true;
        contact.hasPowderSnow = contact.powderSnow[2] = true;
        for (int i = 0; i < 3; i++) soil.inner.restorePixel(i, 0.5f, 0, 0, 1);
        actions.lavaWash = 2;
        actions.snowWash = 0;
        actions.powderSnowWash = 3;
        sim.tickContacts(contact, false, true, true, 0, 0.5, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0.2, soil.inner.depth[0], 1e-6);
        assertEquals(0.5, soil.inner.depth[1]);
        assertEquals(0.425, soil.inner.depth[2], 1e-6);
    }

    // 浸泡、行走与游泳的增量分别控制，关闭后不消耗已有预算
    @Test
    void dirtyWaterScales() {
        ActionSettings actions = new ActionSettings();
        MediumContact water = new MediumContact();
        SoilState soil = new SoilState(1);
        PlayerSimulation sim = new PlayerSimulation(soil, new Climate(), 2);

        water.hasWater = water.hasDirty = water.water[0] = water.dirty[0] = true;
        actions.dirtyWaterIdleStain = 2;
        actions.dirtyWaterWalkStain = 0;
        sim.tickContacts(water, false, false, true, 1, 1, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0.001728, soil.stainBudget(SoilState.Const.CHANNEL_LOW), 1e-9);
        assertEquals(0, soil.stainBudget(SoilState.Const.CHANNEL_HIGH));
        actions.dirtyWaterIdleStain = 0;
        actions.dirtyWaterWalkStain = 2;
        actions.dirtyWaterSwimStain = 3;
        sim.tickContacts(water, false, false, true, 0.5, 1, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        sim.tickContacts(water, false, true, true, 0, 0.5, 1, actions, 1, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0.001728, soil.stainBudget(SoilState.Const.CHANNEL_LOW), 1e-9);
        assertEquals(0.02808, soil.stainBudget(SoilState.Const.CHANNEL_HIGH), 1e-9);
    }

    // 疾跑开关不影响步行，落地抖落独立于落地沾灰
    @Test
    void movementAndShakeScales() {
        double budget;
        ActionSettings actions = new ActionSettings();
        MediumContact water = new MediumContact();
        SoilState soil = new SoilState(1);
        PlayerSimulation sim = new PlayerSimulation(soil, new Climate(), 2);

        actions.sprintDirt = actions.dryJumpDirt = actions.cleanWaterWalkDirt = 0;
        actions.dryJumpShake = 200;
        soil.inner.restorePixel(0, 0.5f, 0.25f, 0, 1);
        move(sim, actions, 0, false, MediumContact.Const.EMPTY);
        move(sim, actions, 1, true, MediumContact.Const.EMPTY);
        assertEquals(0, soil.dustBudget());
        move(sim, actions, 2, false, MediumContact.Const.EMPTY);
        budget = soil.dustBudget();
        assertTrue(budget > 0);
        sim.jump();
        move(sim, actions, 3, false, MediumContact.Const.EMPTY);
        assertEquals(budget, soil.dustBudget());
        assertEquals(0.25, soil.inner.depth[0]);
        assertEquals(0, soil.inner.loose[0]);
        actions.dryJumpShake = 0;
        actions.dryJumpDirt = 2;
        soil.inner.restorePixel(0, 0.5f, 0.25f, 0, 1);
        sim.jump();
        move(sim, actions, 4, false, MediumContact.Const.EMPTY);
        assertEquals(0.5, soil.inner.depth[0]);
        // 将干跳新增预算与起跳前的行走预算相加
        assertEquals(2.9 * budget, soil.dustBudget(), 1e-9);
        water.hasWater = water.water[0] = true;
        move(sim, actions, 5, false, water);
        // 关闭涉水沾灰时应保留干跳结算后的预算
        assertEquals(2.9 * budget, soil.dustBudget(), 1e-9);
    }

    // 固定气候与地面条件，仅改变位移和姿态
    private static void move(PlayerSimulation sim, ActionSettings actions, double x, boolean sprint, MediumContact contact) {
        sim.step(new PlayerSimulation.StepInput(x, 0, 0, true, false, sprint, false, false, true, true, true,
            1, 0, 0, 0, new RainSettings(), actions, 1, contact, false, PlayerSimulation.RuntimeModifiers.Const.NONE));
    }

    // 常驻强度在网络和扩展存档中无损往返，反序列化拒绝越界及非有限值
    @Test
    void dimensionStrengthRoundTripAndBounds() throws IOException {
        byte[] encoded;
        Climate climate = new Climate();
        Climate.Snapshot snapshot;
        DirtyShoeProtocol.SelfState state;
        DirtyShoeCodec.PlayerPersistenceData saved;
        ByteArrayOutputStream raw = new ByteArrayOutputStream();

        climate.tick(0.1, false, false, true, true, false, 0, 0.1, 0.2, true, 0, new RainSettings());
        snapshot = climate.snapshot();
        assertEquals(0.1, snapshot.dimensionWetValue());
        assertEquals(0.2, snapshot.dimensionDryValue());
        state = (DirtyShoeProtocol.SelfState) DirtyShoeProtocol.decodeServer(DirtyShoeProtocol.encode(
            new DirtyShoeProtocol.SelfState(snapshot, 1, 1, 1, true, 0.0, 0.0)));
        assertEquals(snapshot, state.climate());
        saved = DirtyShoeCodec.PlayerPersistenceData.capture(new SoilState(0), climate);
        assertEquals(snapshot, DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.encodePlayerData(saved)).climate());
        try (var out = new DataOutputStream(raw)) {
            DirtyShoeCodec.writeClimate(out, snapshot);
        }
        for (double invalid : List.of(-0.1, Climate.Const.MAX_WET + 1, Double.NaN, Double.POSITIVE_INFINITY)) {
            encoded = raw.toByteArray();
            // 从扩展气候尾部定位维度潮湿强度
            ByteBuffer.wrap(encoded).putDouble(encoded.length - 11 - 2 * Double.BYTES - 2 - Double.BYTES, invalid);
            try (var in = new DataInputStream(new ByteArrayInputStream(encoded))) {
                assertThrows(IOException.class, () -> DirtyShoeCodec.readClimate(in));
            }
        }
        for (double invalid : List.of(-0.1, 1.1, Double.NaN, Double.NEGATIVE_INFINITY)) {
            encoded = raw.toByteArray();
            // 从扩展气候尾部定位维度干燥强度
            ByteBuffer.wrap(encoded).putDouble(encoded.length - 11 - Double.BYTES - 2 - Double.BYTES, invalid);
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

        climate.tick(0.25, true, false, false, false, false, 0, 0.1, 0, true, 0, settings);
        climate.wetCommand.set(3, 30, false);
        climate.tick(0.1, false, false, false, false, false, 0, 0.1, 0, true, 0, settings);
        assertEquals(29.9, climate.remaining(true), 1e-8);
        climate.tick(0.1, false, false, false, false, false, 0, 0.1, 0, true, 0, settings);
        assertEquals(29.8, climate.remaining(true), 1e-8);
    }

    // 离浆残留与较弱维度干燥叠加时显示手动倒计时，无手动时显示余热倒计时
    @Test
    void weakDimensionDryRetainsManualCountdownAfterLava() {
        Climate climate = new Climate();
        RainSettings settings = new RainSettings();

        climate.tick(10, false, true, false, false, false, 0, 0, 0.1, true, 0, settings);
        climate.dryCommand.set(4, 30, false);
        for (int tick = 1; tick <= 5; tick++) {
            climate.tick(0.1, false, false, false, false, false, 0, 0, 0.1, true, 0, settings);
            // 手动效果按真实经过时间扣减
            assertEquals(30 - tick * 0.1, climate.remaining(false), 1e-8);
        }
        for (double dimension : List.of(0.6, 0.8)) {
            climate.clear();
            climate.tick(10, false, true, false, false, false, 0, 0, dimension, true, 0, settings);
            climate.tick(0.1, false, false, false, false, false, 0, 0, dimension, true, 0, settings);
            assertEquals(49.9, climate.remaining(false), 1e-9);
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

        climate.tick(20, false, true, false, false, false, 0, 0, 0.5, false, 0, settings);
        climate.tick(0.01, false, false, false, false, false, 0, 0, 0.5, false, 0, settings);
        snapshot = climate.snapshot();
        assertFalse(snapshot.wasLava());
        assertTrue(snapshot.dimensionDry());
        assertEquals(1.0, snapshot.lavaProtection());
        restored.restore(snapshot);
        assertEquals(49.99, restored.remaining(false), 1e-9);
        state = (DirtyShoeProtocol.SelfState) DirtyShoeProtocol.decodeServer(DirtyShoeProtocol.encode(
            new DirtyShoeProtocol.SelfState(snapshot, 1, 1, 1, true, 0.0, 0.0)));
        assertEquals(snapshot, state.climate());
        restored.restore(state.climate());
        assertEquals(49.99, restored.remaining(false), 1e-9);
        data = DirtyShoeCodec.PlayerPersistenceData.capture(new SoilState(1), restored);
        assertEquals(snapshot, DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.encodePlayerData(data)).climate());
    }

    // 入水后的永久环境优先于同等级手动效果，仅更强效果展示倒计时
    @Test
    void permanentWaterBeatsEqualManualWet() {
        Climate climate = new Climate();
        RainSettings settings = new RainSettings();

        climate.wetCommand.set(3, 30, false);
        climate.tick(0.01, true, false, false, false, false, 0, 0, 0, false, 0, settings);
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
        s.shake(1.0);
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

        c.tick(0.20, false, false, false, false, false, 0.75, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0, c.wet);
        c.tick(0.05, false, false, false, false, false, 0.75, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.005, c.wet, 1e-8);
        c.tick(0.15, false, false, false, false, false, 0.75, 0.0, 0.0, true, 0.0, new RainSettings());
        c.tick(0.10, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.004, c.wet, 1e-8);
        assertEquals(1.0, c.remaining(true));
        c.tick(40, false, false, false, false, false, 0.75, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.75, c.wet, 1e-8);
        c.tick(2.0, false, false, false, false, false, 1.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.75, c.wet, 1e-8);
        c.tick(0.25, false, false, false, false, false, 0.75, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.75, c.wet, 1e-8);
        c.tick(5.0, false, false, false, false, false, 0.75, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.75, c.wet, 1e-8);
        c.tick(20.0, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.67, c.wet, 1e-8);
        assertEquals(167.5, c.remaining(true));
        c.tick(167.5, false, false, false, false, false, 0, 0, 0, true, 0, new RainSettings());
        assertEquals(0.0, c.wet, 1e-8);
    }

    // 静止时降低天气变化和离水衰减速率
    @Test
    void stationaryRatesAreThirtyPercentIncludingWaterResidue() {
        Climate c = new Climate();
        Climate thunder = new Climate();

        c.tick(0.25, false, true, false, false, false, 0.75, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0, c.wet, 1e-8);
        assertEquals(0.18, c.dry, 1e-8);
        c.tick(0.25, false, false, false, false, false, 0.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0, c.wet, 1e-8);
        assertEquals(0.1785, c.dry, 1e-8);
        c.tick(0.25, true, false, false, false, false, 0.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.111, c.dry, 1e-8);
        c.tick(0.05, false, false, false, false, false, 0.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.75, c.wet, 1e-8);
        c.tick(10.0, false, false, false, false, false, 0.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.5, c.wet, 1e-8);
        thunder.tick(0.25, false, false, false, false, false, 1.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.003, thunder.wet, 1e-8);
        thunder.tick(0.25, false, false, false, false, false, 0, 0, 0, false, 0, new RainSettings());
        assertEquals(0.0027, thunder.wet, 1e-8);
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

        c.tick(0.05, true, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        c.tick(0.05, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.75, c.wet, 1e-8);
        c.tick(3.0, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.5, c.wet, 1e-8);
        c.tick(12.0, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.3, c.wet, 1e-8);
        c.tick(1.0, false, false, false, false, false, 1.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.3 - 0.3 / 45.0, c.wet, 1e-8);
        c.tick(20, false, false, false, false, false, 1.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.75, c.wet, 1e-8);
        assertEquals(2.3125, c.ordinaryMultiplier(1.0), 1e-8);
        assertEquals(0.35, Climate.decay(12.0, 0.75), 1e-8);
    }

    // 显示取整不能改变下界干燥和手动效果的强度比较
    @Test
    void displayRoundingDoesNotQuantizeTheNetherOrManualComparison() {
        Climate c = new Climate();

        c.tick(0.05, false, false, false, false, false, 0.0, 0.0, 0.65, true, 0.0, new RainSettings());
        assertEquals(3, Climate.level(c.dry));
        assertEquals(0.35, c.ordinaryMultiplier(1.0), 1e-8);
        c.dryCommand.set(3, Climate.Const.PERMANENT, false);
        c.refresh();
        assertEquals(0.25, c.ordinaryMultiplier(1.0), 1e-8);
        c.wetCommand.set(5, Climate.Const.PERMANENT, false);
        c.dryCommand.set(2, Climate.Const.PERMANENT, false);
        c.tick(0.05, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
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
        c.tick(20, false, false, false, false, false, 1.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.75, c.wet);
        assertEquals(100, c.wetCommand.remaining);
        c.tick(0.05, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        c.tick(20.0, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.67, c.wet, 1e-9);
        c.tick(45, false, false, false, false, false, 0, 0, 0, true, 0, new RainSettings());
        assertEquals(0.5, c.wet);
        assertEquals(2, c.wetCommand.level);
        c.tick(125.0, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0, c.wetCommand.level);
        assertEquals(0.0, c.wet);
    }

    // 岩浆逐步积累防护，入水后加快消退
    @Test
    void lavaBuildsGraduallyAndWaterQuenchesIt() {
        Climate c = new Climate();

        c.tick(0.20, false, true, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(1.0, c.ordinaryMultiplier(1.0));
        c.tick(0.05, false, true, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.4, c.ordinaryMultiplier(1.0), 1e-8);
        c.tick(1.5, false, true, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(1.0, c.dry, 1e-8);
        c.tick(0.25, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.995, c.dry, 1e-8);
        c.tick(0.25, true, false, false, false, true, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.77, c.dry, 1e-8);
        c.tick(1.75, true, false, false, false, true, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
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
        for (int n = 0; n < 10000; n++) l.shake(SoilLayer.Const.SHAKE_DECAY);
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

        c.tick(0.05, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.5, new RainSettings());
        assertEquals(0.5, c.wet, 1e-8);
        assertEquals(2, Climate.level(c.wet));
        assertEquals(Climate.Const.PERMANENT, c.remaining(true), 1e-8);
        c.tick(0.20, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.3, new RainSettings());
        assertEquals(0.475, c.wet, 1e-8);
        assertEquals(Climate.Const.PERMANENT, c.remaining(true), 1e-8);
        c.tick(2.0, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.3, new RainSettings());
        assertEquals(0.3, c.wet, 1e-8);
        assertEquals(Climate.Const.PERMANENT, c.remaining(true), 1e-8);
        c.tick(1.0, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.2, c.wet, 1e-8);
        assertEquals(2.0, c.remaining(true), 1e-8);
        c.tick(2.0, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, new RainSettings());
        assertEquals(0.0, c.wet, 1e-8);
        still.tick(0.05, false, false, false, false, false, 0.0, 0.0, 0.0, false, 0.5, new RainSettings());
        assertEquals(0.5, still.wet, 1e-8);
        still.tick(0.20, false, false, false, false, false, 0.0, 0.0, 0.0, false, 0.0, new RainSettings());
        assertEquals(0.4925, still.wet, 1e-8);
        still.tick(0.75, false, false, false, false, false, 0.0, 0.0, 0.0, false, 0.0, new RainSettings());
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
        shaken.shake(SoilLayer.Const.SHAKE_DECAY);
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

        climate.tick(0.05, true, false, false, false, false, 0, 0.0, 0.0, true, 0, new RainSettings());
        climate.tick(0.05, false, false, false, false, false, 0, 0.0, 0.0, true, 0, new RainSettings());
        assertEquals(remaining, climate.remaining(true), 1e-9);
        for (int i = 0; i < 2000; i++) {
            previous = climate.remaining(true);
            moving = i % 2 == 0;
            climate.tick(0.05, false, false, false, false, false, 0, 0.0, 0.0, moving, 0, new RainSettings());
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
                climate.tick(0.05, false, false, false, false, false, 0, 0.0, 0.0, moving, 0, new RainSettings());
            }
            assertEquals(0, climate.dryCommand.level);
            assertEquals(0, climate.remaining(false));
        }
    }

    // 下界和末地离浆后从余热倒计时切回常驻干燥
    @Test
    void lavaCountdownReturnsToPermanentDimensionDryness() {
        Climate climate = new Climate();

        for (double dimension : new double[]{0.35, 0.6}) {
            climate.clear();
            climate.tick(2, false, true, false, false, false, 0, 0.0, 1.0 - dimension, true, 0, new RainSettings());
            assertEquals(1, climate.dry);
            for (int i = 0; i < 1000; i++) {
                climate.tick(0.05, false, false, false, false, false, 0, 0.0, 1.0 - dimension, true, 0, new RainSettings());
                // 余热散尽后只剩常驻维度效果
                if (i < 999) assertEquals(50 - (i + 1) * 0.05, climate.remaining(false), 1e-8);
                else assertEquals(Climate.Const.PERMANENT, climate.remaining(false));
            }
            assertEquals(1 - dimension, climate.dry, 1e-9);
            climate.tick(0.05, false, false, false, false, false, 0, 0.0, 0.0, true, 0, new RainSettings());
            assertEquals(0, climate.remaining(false));
        }
    }

    // 非法时长应忽略，极端有限时长应直接快进并保留时钟余量
    @Test
    @Timeout(10)
    void extremeClimateStepsPreserveClockPhase() {
        Climate climate = new Climate();
        Climate.Snapshot initial = climate.snapshot();

        climate.tick(Double.NaN, true, false, false, false, false, 1, 0.0, 0.0, true, 0, new RainSettings());
        climate.tick(Double.POSITIVE_INFINITY, true, false, false, false, false, 1, 0.0, 0.0, true, 0, new RainSettings());
        climate.tick(-1, true, false, false, false, false, 1, 0.0, 0.0, true, 0, new RainSettings());
        assertEquals(initial, climate.snapshot());
        assertTrue(CommandInput.parseDuration(Long.toString(Long.MAX_VALUE)).isEmpty());
        climate.tick(0.125, false, false, false, false, false, 0, 0.0, 0.0, true, 0, new RainSettings());
        climate.tick(Double.MAX_VALUE, false, true, false, false, false, 1, 0.0, 0.0, true, 1, new RainSettings());
        assertEquals(0.125, climate.snapshot().interval(), 1e-9);
        assertTrue(climate.snapshot().valid());
        assertEquals(0, climate.wet);
        assertEquals(1, climate.dry);
        climate.tick(Double.MAX_VALUE, false, false, false, false, false, 1, 0, 0, true, 1, new RainSettings());
        assertEquals(1.0, climate.wet);
        assertEquals(Climate.Const.THUNDER_CAP, climate.snapshot().rainBonus());
        climate.tick(0.25, false, false, false, false, false, 0.75, 0.0, 0.0, true, 0, new RainSettings());
        assertEquals(0.975, climate.wet, 1e-9);
        assertEquals(Climate.Const.RAIN_CAP, climate.snapshot().rainBonus(), 1e-9);
        climate.tick(Double.MAX_VALUE, false, false, false, false, false, 0, 0.0, 0.0, false, 0, new RainSettings());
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
        state.shake(1.0);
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

        sim.step(new PlayerSimulation.StepInput(0.0, 64.0, 0.0, true, false, false, false, false, true, true, true, 1.0, 0.0, 0.0, 0.0, null, new ActionSettings(), 0.0, MediumContact.Const.EMPTY, false, PlayerSimulation.RuntimeModifiers.Const.NONE));
        sim.step(new PlayerSimulation.StepInput(3.0, 64.0, 0.0, true, false, false, false, false, true, true, true, 1.0, 0.0, 0.0, 0.0, null, new ActionSettings(), 0.0, MediumContact.Const.EMPTY, false, PlayerSimulation.RuntimeModifiers.Const.NONE));
        assertTrue(soil.inner.isEmpty());
        for (int i = 1; i <= 100; i++) {
            // 按固定步长推进疾跑采样位置
            sim.step(new PlayerSimulation.StepInput(3.0 + i * 0.25, 64.0, 0.0, true, false, true, false, false, true, true, true, 1.5, 0.0, 0.0, 0.0, null, new ActionSettings(), 2.0, MediumContact.Const.EMPTY, false, PlayerSimulation.RuntimeModifiers.Const.NONE));
        }
        assertFalse(soil.inner.isEmpty());
        assertEquals(0.35, PlayerSimulation.dimensionFactor("minecraft:the_nether"));
        assertEquals(0.6, PlayerSimulation.dimensionFactor("minecraft:the_end"));
        assertEquals(1.0, PlayerSimulation.dimensionFactor("minecraft:overworld"));
        cauldron.hasWater = true;
        Arrays.fill(cauldron.water, true);
        sim.step(new PlayerSimulation.StepInput(16.0, 64.0, 0.0, true, false, false, false, false, true, true, true, 1.0, 0.0, 0.0, 0.0, null, new ActionSettings(), 1.0, cauldron, false, PlayerSimulation.RuntimeModifiers.Const.NONE));
        assertTrue(sim.inWater);
        sim.step(new PlayerSimulation.StepInput(16.0, 64.0, 0.0, true, false, false, false, false, true, true, true, 1.0, 0.0, 0.0, 0.0, null, new ActionSettings(), 1.0, MediumContact.Const.EMPTY, false, PlayerSimulation.RuntimeModifiers.Const.NONE));
        assertTrue(climate.wet > 0.0);
    }
    // 清水与水下气泡柱保持潮湿，离水后沿原曲线衰减
    @Test
    void immersionKeepsWetUntilLeavingWater() {
        Climate climate = new Climate();
        RainSettings settings = new RainSettings();

        assertEquals(0.0, climate.wet);
        climate.tick(0.05, true, false, false, false, false, 0, 0, 0, false, 0, settings);
        assertEquals(0.75, climate.wet);
        assertEquals(3, Climate.level(climate.wet));
        assertEquals(Climate.Const.PERMANENT, climate.remaining(true));
        for (int i = 0; i < 2400; i++) {
            climate.tick(0.05, true, false, false, false, false, 0, 0, 0, false, 0, settings);
            assertEquals(0.75, climate.wet);
            assertEquals(0.0, climate.snapshot().waterAge());
            assertEquals(Climate.Const.PERMANENT, climate.remaining(true));
        }
        climate.tick(0.05, false, false, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(0.75, climate.wet);
        assertEquals(60.0, climate.remaining(true));
        climate.tick(3.0, false, false, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(0.5, climate.wet, 1e-9);
        climate.tick(12.0, false, false, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(0.3, climate.wet, 1e-9);
        climate.tick(45.0, false, false, false, false, false, 0, 0, 0, true, 0, settings);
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
            climate.tick(0.05, true, false, false, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(level == 3 ? Climate.Const.PERMANENT : 29.95, climate.remaining(true), 1e-8);
            climate.tick(0.05, false, false, false, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(29.9, climate.remaining(true), 1e-8);
        }
        for (boolean snow : new boolean[]{true, false}) {
            climate = new Climate();
            climate.tick(40, false, false, false, false, false, snow ? 0 : 0.75, 0, 0, true, snow ? 0.75 : 0, settings);
            climate.wetCommand.set(Climate.level(climate.automaticWet), 30, false);
            assertEquals(Climate.Const.PERMANENT, climate.remaining(true));
            climate.tick(0.05, false, false, false, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(29.95, climate.remaining(true), 1e-8);
        }
        climate = new Climate();
        climate.tick(5, false, true, false, false, false, 0, 0, 0, true, 0, settings);
        climate.dryCommand.set(Climate.level(climate.automaticDry), 30, false);
        assertEquals(Climate.Const.PERMANENT, climate.remaining(false));
        climate.tick(0.05, false, false, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(29.95, climate.remaining(false), 1e-8);
    }

    // 首次接触火焰或岩浆时立即显示永久，更强的手动干燥仍显示倒计时
    @Test
    void firstHeatContactRespectsStrongerManualCountdown() {
        Climate climate;
        RainSettings settings = new RainSettings();

        for (boolean lava : List.of(true, false)) {
            for (double elapsed : List.of(0.05, 0.10, 0.15, 0.20, 0.25)) {
                climate = new Climate();
                climate.tick(elapsed, false, lava, !lava, false, false, 0, 0, 0, true, 0, settings);
                assertEquals(Climate.Const.PERMANENT, climate.remaining(false));

                climate = new Climate();
                climate.dryCommand.set(4, 30, false);
                climate.tick(elapsed, false, lava, !lava, false, false, 0, 0, 0, true, 0, settings);
                // 手动倒计时按实际接触时长扣减
                assertEquals(30 - elapsed, climate.remaining(false), 1e-8);
            }
        }
    }

    // 不同热源达到着火保底后仍沿用各自的冷却速度
    @Test
    void burningPreservesHeatSource() {
        double expected;
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        for (boolean lava : List.of(true, false)) {
            c.clear();
            c.tick(2, false, lava, !lava, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(1, c.dry);
            c.tick(lava ? 30 : 18.75, false, false, false, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(0.4, c.dry, 1e-9);
            c.tick(0.05, false, false, false, true, false, 0, 0, 0, true, 0, settings);
            assertEquals(0.5, c.dry);
            c.tick(2, false, false, false, true, false, 0, 0, 0, true, 0, settings);
            assertEquals(0.5, c.dry);
            assertEquals(Climate.Const.PERMANENT, c.remaining(false));
            c.tick(0.05, false, false, false, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(lava ? 24.9 : 15.65, c.remaining(false), 1e-9);
            c.tick(0.15, false, false, false, false, false, 0, 0, 0, true, 0, settings);
            expected = lava ? 0.495 : 0.492;
            assertEquals(expected, c.dry, 1e-9);
            c.tick(0.25, true, false, false, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(lava ? 0.27 : 0.242, c.dry, 1e-9);
            c.tick(0.5, true, false, false, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(0, c.dry);
        }
    }

    // 直接点燃按维度补足干燥，强岩浆余热在着火时保持
    @Test
    void ignitionAcrossDimensions() {
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        for (double dimension : List.of(0.0, 0.4, 0.65)) {
            c.clear();
            c.tick(0.05, false, false, false, true, false, 0, 0, dimension, false, 0, settings);
            assertEquals(dimension == 0.65 ? 0.65 : 0.5, c.dry, 1e-9);
            assertEquals(Climate.Const.PERMANENT, c.remaining(false));
            assertEquals(0, c.snapshot().lavaProtection());
            c.tick(1, false, false, false, true, false, 0, 0, dimension, true, 0, settings);
            c.tick(0.2, false, false, false, false, false, 0, 0, dimension, true, 0, settings);
            if (dimension == 0) assertEquals(0.492, c.dry, 1e-9);
            if (dimension == 0.4) assertEquals(5, c.remaining(false), 1e-9);
            c.tick(20, false, false, false, false, false, 0, 0, dimension, true, 0, settings);
            assertEquals(dimension, c.dry, 1e-9);
        }
        c.clear();
        c.tick(1, false, true, false, false, false, 0, 0, 0, true, 0, settings);
        c.tick(10, false, false, false, false, false, 0, 0, 0, true, 0, settings);
        c.tick(5, false, false, false, true, false, 0, 0, 0.65, true, 0, settings);
        assertEquals(0.8, c.snapshot().lavaProtection(), 1e-9);
        c.tick(0.25, false, false, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(0.795, c.dry, 1e-9);
    }

    // 火焰接触压制雷暴并按移动状态推进
    @Test
    void fireAndThunderRates() {
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        c.tick(0.25, false, false, true, false, false, 1, 0, 0, true, 0, settings);
        assertEquals(0.15, c.dry, 1e-9);
        assertEquals(0, c.wet, 1e-9);
        assertEquals(Climate.Const.PERMANENT, c.remaining(false));
        c.tick(0.25, false, false, true, false, false, 0, 0, 0, false, 0, settings);
        assertEquals(0.195, c.dry, 1e-9);
        c.tick(0.25, false, false, false, false, false, 0, 0, 0, false, 0, settings);
        assertEquals(0.1926, c.dry, 1e-9);
        c.tick(0.25, true, false, false, false, false, 0, 0, 0, false, 0, settings);
        assertEquals(0.1176, c.dry, 1e-9);
    }

    // 从水中直接踏入岩浆或火焰立即蒸发，单纯着火保留离水首帧
    @Test
    void waterEvaporatesAtStrongestHeatRate() {
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        for (double rate : List.of(60.0, 30.0, 20.0)) {
            c.clear();
            c.tick(0.25, true, false, false, false, false, 0, 0, 0, true, 0, settings);
            c.tick(0.25, false, rate == 60, rate == 30, true, false, 0, 0, 0, true, 0, settings);
            // 仅直接接触热源可跳过离水起点
            assertEquals(rate == 20 ? 0 : rate * 0.25, c.snapshot().waterAge());
            // 按对应蒸发倍率折算剩余时长
            assertEquals(rate == 20 ? 3 : 60 / rate - 0.25, c.remaining(true), 1e-9);
            c.tick(c.remaining(true), false, rate == 60, rate == 30, true, false, 0, 0, 0, true, 0, settings);
            assertEquals(0, c.wet);
        }
    }

    // 自然风干和进火烘干都应在离水计时结束的当帧清除潮湿
    @Test
    void waterDriesExactlyOnGlass() {
        double glass = SurfaceRules.factorByBlockName("minecraft:glass");
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        for (int walkingTicks : List.of(1200, 1050)) {
            c.clear();
            c.tick(0.05, true, false, false, false, false, 0, 0, 0, true, 0, settings);
            // 离水首帧只建立计时起点
            c.tick(0.05, false, false, false, false, false, 0, 0, 0, true, 0, settings);
            for (int i = 0; i < walkingTicks; i++) {
                c.tick(0.05, false, false, false, false, false, 0, 0, 0, true, 0, settings);
            }
            if (walkingTicks == 1050) {
                for (int i = 0; i < 5; i++) {
                    c.tick(0.05, false, false, true, false, false, 0, 0, 0, true, 0, settings);
                }
            }
            assertTrue(c.snapshot().waterAge() >= Climate.Const.WATER_DECAY_SECONDS);
            assertEquals(0.0, c.wet);
            assertFalse(c.moist(false, 0));
            assertEquals(0.0, c.remaining(true));
            // 火焰余热消散后再检查玻璃的原始倍率
            if (walkingTicks == 1050) c.tick(5, false, false, false, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(0.02, c.ordinaryMultiplier(glass));
        }
    }

    // 禁用或减缓自然衰减时保留微量降雨湿度
    @Test
    void tinyRainBonusSurvivesSmallDecay() {
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        settings.rainWetGain = 1e-9;
        c.tick(0.25, false, false, false, false, false, 0.5, 0, 0, true, 0, settings);
        settings.rainWetDecay = 0.0;
        c.tick(0.25, false, false, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(1e-9, c.snapshot().rainBonus());
        assertEquals(Climate.Const.PERMANENT, c.remaining(true));
        assertEquals(1, c.effectiveWetLevel());
        assertEquals(1, c.wetParticleLevel());
        c.setScoped(1e-12, 1e-12);
        assertEquals(0.0, c.scopedWet());
        assertEquals(0.0, c.scopedDry());
        settings.rainWetDecay = 1e-10;
        c.tick(0.05, false, false, false, false, false, 0, 0, 0, true, 0, settings);
        // 补回当前时钟相位，核对完整衰减时长
        assertEquals(2.5, c.remaining(true) + c.snapshot().interval());
        c.tick(0.20, false, false, false, false, false, 0, 0, 0, true, 0, settings);
        // 只扣除本步配置的衰减量
        assertEquals(1e-9 - settings.rainWetDecay, c.snapshot().rainBonus());
        assertEquals(2.25, c.remaining(true));
        for (int i = 1; i < 10; i++) {
            assertTrue(c.remaining(true) > 0.0);
            c.tick(0.25, false, false, false, false, false, 0, 0, 0, true, 0, settings);
        }
        assertRainCleared(c);
    }

    // 满额降雨逐帧自然衰减至最后一步时应精确归零
    @Test
    void slowRainDecayClearsAtLastStep() {
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        settings.rainWetDecay = 0.0005;
        moveInClimate(c, settings, 750, 0.5, 0.0);
        assertEquals(0.75, c.snapshot().rainBonus());
        moveInClimate(c, settings, 7499, 0.0, 0.0);
        assertTrue(c.wet > 0.0);
        moveInClimate(c, settings, 1, 0.0, 0.0);
        assertRainCleared(c);
    }

    // 关闭自然衰减时维度烘干的雨水在读档后也应保持清零
    @Test
    void dimensionDryingClearsRainAcrossSave() throws IOException {
        Climate c = new Climate();
        Climate restored = new Climate();
        RainSettings settings = new RainSettings();

        settings.rainWetDecay = 0.0;
        moveInClimate(c, settings, 105, 0.5, 0.0);
        assertEquals(0.105, c.snapshot().rainBonus(), 1e-15);
        moveInClimate(c, settings, 5000, 0.0, 0.001);
        moveInClimate(c, settings, 1, 0.0, 0.0);
        assertRainCleared(c);
        restored.restore(DirtyShoeCodec.decodePlayerData(DirtyShoeCodec.encodePlayerData(
            DirtyShoeCodec.PlayerPersistenceData.capture(new SoilState(0), c))).climate());
        moveInClimate(restored, settings, 1200, 0.0, 0.0);
        assertRainCleared(restored);
    }

    // 逐帧移动以保留连续气候步的舍入误差
    private static void moveInClimate(Climate c, RainSettings settings, int ticks, double rain, double dimensionDry) {
        for (int i = 0; i < ticks; i++) {
            c.tick(0.05, false, false, false, false, false, rain, 0, dimensionDry, true, 0, settings);
        }
    }

    // 核对雨水残留、潮湿判定和玻璃地面的原始倍率
    private static void assertRainCleared(Climate c) {
        assertEquals(0.0, c.snapshot().rainBonus());
        assertEquals(0.0, c.wet);
        assertFalse(c.moist(false, 0));
        assertEquals(0.0, c.remaining(true));
        assertEquals(0.02, c.ordinaryMultiplier(0.02));
    }

    // 离火后雨水应完全消失，关闭自然衰减时也不能留下永久潮湿
    @Test
    void fireDriesRainExactlyBeforeCoolingOnGlass() {
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        for (double decay : List.of(Climate.Const.RAIN_DECAY, 0.0)) {
            c.clear();
            settings.rainWetDecay = decay;
            for (int i = 0; i < 150; i++) {
                c.tick(0.05, false, false, false, false, false, 0.5, 0, 0, true, 0, settings);
            }
            assertEquals(0.15, c.snapshot().rainBonus(), 1e-9);
            for (int i = 0; i < 5; i++) {
                c.tick(0.05, false, false, true, false, false, 0, 0, 0, true, 0, settings);
            }
            c.tick(0.05, false, false, false, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(0.0, c.snapshot().rainBonus());
            assertEquals(0.0, c.wet);
            assertFalse(c.moist(false, 0));
            assertEquals(0.0, c.remaining(true));
            // 等余热消散再检查玻璃的原始倍率
            c.tick(5, false, false, false, false, false, 0, 0, 0, true, 0, settings);
            assertEquals(0.02, c.ordinaryMultiplier(0.02));
        }
    }

    // 着火逐步烘干积雪后不能留下微量潮湿
    @Test
    void burningDriesSnowExactly() {
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        c.tick(0.25, false, false, false, false, false, 0, 0, 0, true, 0.5, settings);
        assertEquals(0.5, c.snapshot().snowBonus());
        for (int i = 0; i < 5; i++) {
            c.tick(0.25, false, false, false, true, false, 0, 0, 0, true, 0, settings);
        }
        assertEquals(0.0, c.snapshot().snowBonus());
        assertEquals(0.0, c.wet);
    }

    // 降雨和雪层减弱后精确回落到各自的非零边界
    @Test
    void rainAndSnowDecayToExactEnvironmentalLimits() {
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        settings.thunderWetGain = 0.4;
        settings.rainWetCap = 0.3;
        settings.rainWetDecay = 0.1;
        c.tick(0.25, false, false, false, false, false, 1, 0, 0, true, 0.2, settings);
        c.tick(0.25, false, false, false, false, false, 0.5, 0, 0, true, 0.175, settings);
        assertEquals(settings.rainWetCap, c.snapshot().rainBonus());
        assertEquals(0.175, c.snapshot().snowBonus());
    }

    // 静止时空气冷却岩浆余热，移动时降雨冷却火焰余热
    @Test
    void fractionalCoolingClearsBothHeatSourcesExactly() {
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        c.tick(0.25, false, true, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(0.6, c.snapshot().lavaProtection());
        for (int i = 0; i < 400; i++) {
            c.tick(0.25, false, false, false, false, false, 0, 0, 0, false, 0, settings);
        }
        assertEquals(0.0, c.snapshot().lavaProtection());
        c.tick(2, false, false, true, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(1.0, c.snapshot().fireProtection());
        for (int i = 0; i < 10; i++) {
            c.tick(0.25, false, false, false, false, false, 0.5, 0, 0, true, 0, settings);
        }
        assertEquals(0.0, c.snapshot().fireProtection());
    }

    // 脚下热源屏蔽雨雪、浑水和常驻湿气，离开后湿气恢复并冷却余热
    @Test
    void heatOverridesWetSourcesAndDriesResidue() {
        double decay;
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        settings.rainWetDecay = 0;
        for (boolean lava : List.of(true, false)) {
            for (double rain : List.of(0.0, 1.0)) {
                c.clear();
                c.tick(12.5, false, false, false, false, false, 1, 0, 0, true, 0.5, settings);
                c.tick(0.25, lava, lava, !lava, false, true, rain, 0.5, 0, true, 1, settings);
                decay = lava ? 0.25 : 0.15;
                assertFalse(c.snapshot().wasWater());
                assertFalse(c.snapshot().wasRain());
                assertFalse(c.snapshot().wasThunder());
                assertFalse(c.snapshot().wasSnow());
                // 雨雪残留按最强热源同步减少
                assertEquals(0.5 - decay, c.snapshot().rainBonus(), 1e-9);
                // 被压制的雪面不能抬升残留
                assertEquals(0.5 - decay, c.snapshot().snowBonus(), 1e-9);
                assertEquals(lava ? 0.6 : 0.15, c.dry, 1e-9);
                assertEquals(lava ? 0.25 : 0.75, c.remaining(true), 1e-9);
                c.tick(2, false, lava, !lava, false, true, rain, 0.5, 0, true, 1, settings);
                assertEquals(0, c.wet);
                c.tick(0.25, false, false, false, false, false, 0, 0.5, 0, true, 0, settings);
                assertEquals(0.5, c.wet);
                assertEquals(lava ? 0.92125 : 0.9125, c.dry, 1e-9);
                assertEquals(lava ? 3 : 2.75, c.remaining(false));
            }
        }
    }

    // 普通雨、雷暴和不同雪层冷却两种余热，恢复快照后保持相同时钟相位
    @Test
    void rainAndSnowCoolResidualHeat() {
        boolean normal;
        Climate c = new Climate();
        Climate restored = new Climate();
        RainSettings settings = new RainSettings();

        for (boolean lava : List.of(true, false)) {
            for (double rain : List.of(0.5, 1.0, 0.0)) {
                for (double snow : List.of(0.0, 0.3, 0.5)) {
                    if (rain == 0 && snow == 0) continue;
                    normal = rain == 0.5 && snow == 0;
                    c.clear();
                    c.tick(2, false, lava, !lava, false, false, 0, 0, 0, true, 0, settings);
                    c.tick(0.3, false, false, false, false, false, rain, 0, 0, true, snow, settings);
                    assertEquals(lava ? normal ? 0.92 : 0.88 : normal ? 0.9 : 0.85, c.dry, 1e-9);
                    assertEquals(lava ? normal ? 2.95 : 1.95 : normal ? 2.2 : 1.45, c.remaining(false), 1e-9);
                    restored.restore(c.snapshot());
                    assertEquals(c.remaining(false), restored.remaining(false));
                    restored.tick(c.remaining(false), false, false, false, false, false, rain, 0, 0, true, snow, settings);
                    assertEquals(0, restored.dry, 1e-9);
                }
            }
        }
    }

    // 水锅压制下界气体和侧边火，离锅后按维度强度烘干
    @Test
    void waterSuppressesIgnitionAndDimensionDryness() {
        double rate;
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        for (double dry : List.of(0.65, 0.4, 1.0)) {
            c.clear();
            c.tick(2, false, true, false, false, false, 0, 0, dry, true, 0, settings);
            c.tick(0.25, true, false, true, true, false, 0, 0, dry, true, 0, settings);
            assertFalse(c.snapshot().wasFire());
            assertEquals(0.775, c.dry, 1e-9);
            assertEquals(1, c.remaining(false));
            for (int i = 0; i < 8; i++) {
                c.tick(0.25, true, false, false, i % 2 == 0, false, 0, 0, dry, true, 0, settings);
                assertFalse(c.snapshot().wasOnFire());
                assertEquals(0.75, c.wet);
                if (i >= 3) assertEquals(0, c.dry);
            }
            c.tick(0.25, false, false, false, false, false, 0, 0, dry, true, 0, settings);
            assertEquals(dry, c.dry, 1e-9);
            rate = dry == 0.65 ? 13.65 : dry == 0.4 ? 8.4 : 21;
            // 维度气体缩短离水倒计时
            assertEquals(60 / rate, c.remaining(true), 1e-9);
            c.tick(1, false, false, false, false, false, 0, 0, dry, true, 0, settings);
            assertEquals(rate, c.snapshot().waterAge(), 1e-9);
            c.clear();
            c.tick(12.5, false, false, false, false, false, 1, 0, 0, true, 0.5, settings);
            c.tick(0.25, false, false, false, false, false, 0, 0, dry, true, 0, settings);
            assertEquals(dry == 0.65 ? 0.43175 : dry == 0.4 ? 0.458 : 0.395, c.snapshot().rainBonus(), 1e-9);
            assertEquals(c.snapshot().rainBonus(), c.snapshot().snowBonus());
        }
    }

    // 露天雨压制侧边火，遮雨后立即恢复着火保底并烘干雨雪，指令独立计时
    @Test
    void shelterRestoresIgnitionWithoutClearingCommands() {
        Climate c = new Climate();
        RainSettings settings = new RainSettings();

        c.tick(0.25, false, false, true, false, false, 0, 0, 0, true, 0, settings);
        c.tick(0.25, false, false, false, true, false, 0.5, 0, 0, true, 0, settings);
        assertEquals(0.05, c.dry, 1e-9);
        c.tick(10, false, false, false, true, false, 0.5, 0, 0, true, 0.3, settings);
        assertEquals(0, c.dry);
        c.tick(0.05, false, false, false, true, false, 0, 0, 0, true, 0, settings);
        assertEquals(0.5, c.dry);
        assertEquals(Climate.Const.PERMANENT, c.remaining(false));
        assertEquals(0.7, c.remaining(true), 1e-9);
        c.tick(0.2, false, false, false, true, false, 0, 0, 0, true, 0, settings);
        assertEquals(0.105, c.snapshot().rainBonus(), 1e-9);
        assertEquals(0.2, c.snapshot().snowBonus(), 1e-9);
        c.wetCommand.set(4, 10, true);
        c.dryCommand.set(3, 12, false);
        c.tick(1, false, true, false, false, false, 0, 0, 0, true, 0, settings);
        assertEquals(0, c.automaticWet);
        assertEquals(9, c.remaining(true));
        c.tick(2, true, false, false, true, false, 0, 0, 0, true, 0, settings);
        assertEquals(0, c.automaticDry);
        assertEquals(9, c.remaining(false));
        assertEquals(7, c.remaining(true));
        assertTrue(c.wetCommand.hideParticles);
    }

    // 自定义材质规范化、代表色统计、保留既有污渍色调及覆盖率指标边界
    @Test
    void stainMaterialAndCoverageMetrics() {
        int leftOuterPixel = -1;
        int rightInnerPixel = -1;
        int tint;
        StainMaterial blood = new StainMaterial(0xaa8a0303, 0.0f, 0.6f);
        StainMaterial clamped = new StainMaterial(0xff112233, Float.NaN, 5.0f);
        SoilState soil = new SoilState(11L);
        SoilLayer boots = new SoilLayer();

        assertEquals(0x8a0303, blood.tintRgb());
        assertEquals(0.0f, blood.looseRatio());
        assertEquals(0.6f, blood.initialDepth());
        assertEquals(0x112233, clamped.tintRgb());
        assertEquals(0.0f, clamped.looseRatio());
        assertEquals(SoilLayer.Const.MAX_DEPTH, clamped.initialDepth());
        assertEquals(-1, soil.inner.representativeTint());
        assertEquals(0.0, soil.exposedCoverage());
        assertEquals(0.0, soil.exposedConcentration());
        assertEquals(0.0, soil.bodyCoverage());

        soil.inner.restorePixel(0, 0.4f, 0.2f, 0x204060, 1);
        soil.setCoverage(0.5, blood);
        assertEquals(0.2f, soil.inner.loose[0], 1e-6);
        assertEquals(0x204060, soil.inner.tint[0]);
        for (int i = 1; i < LegPixel.Const.COUNT; i++) {
            if (soil.inner.dirty(i)) {
                assertEquals(0x8a0303, soil.inner.tint[i]);
                assertEquals(0.0f, soil.inner.loose[i]);
            }
        }
        tint = soil.inner.representativeTint();
        assertTrue(tint >= 0 && tint != 0x204060 && tint != 0x8a0303);

        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (leftOuterPixel < 0 && LegPixel.LEGS[i] == LegPixel.Const.LEG_LEFT) leftOuterPixel = i;
            if (rightInnerPixel < 0 && LegPixel.LEGS[i] == LegPixel.Const.LEG_RIGHT) rightInnerPixel = i;
        }
        soil = new SoilState(22L);
        soil.outer.original[leftOuterPixel] = 0xffffffff;
        soil.outer.restorePixel(leftOuterPixel, 0.8f, 0.0f, 0x800000, 1);
        soil.leftOuter = false;
        assertEquals(-1, soil.outer.representativeTint());
        assertEquals(0.0, soil.exposedCoverage());
        // 单像素全身覆盖率按总腿部像素数归一化
        assertEquals(1.0 / LegPixel.Const.COUNT, soil.bodyCoverage(), 1e-12);
        soil.inner.restorePixel(rightInnerPixel, 0.6f, 0.0f, 0x008000, 1);
        boots.original[rightInnerPixel] = 0xffffffff;
        boots.restorePixel(rightInnerPixel, 0.4f, 0.0f, 0x000080, 1);
        soil.boots = boots;
        // 仅右腿外露像素计入可见覆盖率
        assertEquals(1.0 / LegPixel.Const.COUNT, soil.exposedCoverage(), 1e-12);
        assertEquals(0.4, soil.exposedConcentration(), 1e-6);
        // 内外层两个受污像素合并计入全身覆盖率
        assertEquals(2.0 / LegPixel.Const.COUNT, soil.bodyCoverage(), 1e-12);
    }

    // 临时区域气候不污染快照，与自然/手动取最大值并在恢复或清零后立即回落
    @Test
    void scopedClimateStaysOutOfSnapshotAndOverridesMultipliers() {
        double expectedOrdinary;
        Climate climate = new Climate();
        Climate.Snapshot baseSnapshot = climate.snapshot();
        RainSettings settings = new RainSettings();

        climate.setScoped(0.75, 0.25);
        assertEquals(baseSnapshot, climate.snapshot());
        assertFalse(climate.sourceChanged(baseSnapshot));
        assertFalse(climate.heatChanged(baseSnapshot));
        assertEquals(0.75, climate.effectiveWet());
        assertEquals(0.25, climate.effectiveDry());
        assertEquals(3, climate.effectiveWetLevel());
        assertEquals(1, climate.effectiveDryLevel());
        assertEquals(Climate.Const.PERMANENT, climate.remaining(true));
        assertEquals(Climate.Const.PERMANENT, climate.remaining(false));
        assertEquals(3, climate.wetParticleLevel());
        assertTrue(climate.moist(false, 0.0));
        // 手动与临时湿度取最大值后再乘干燥减免
        expectedOrdinary = (1.0 + 0.75 * 1.5 * (1.0 + 0.75)) * (1.0 - 0.25);
        assertEquals(expectedOrdinary, climate.ordinaryMultiplier(1.5), 1e-9);
        // 无手动湿度时按临时湿度增益与干燥减免合成浑水倍率
        assertEquals((1.0 + 0.75) * (1.0 - 0.25), climate.stainMultiplier(), 1e-9);

        climate.wetCommand.set(4, 30.0, true);
        climate.refresh();
        assertEquals(0, climate.wetParticleLevel());
        assertEquals(30.0, climate.remaining(true));
        // 手动湿度强于临时湿度时取手动增益再乘干燥减免
        assertEquals((1.0 + 1.0) * (1.0 - 0.25), climate.stainMultiplier(), 1e-9);

        climate.tick(0.05, false, false, false, false, false, 0.5, 0.0, 0.0, true, 0.0, settings);
        assertEquals(0.75, climate.scopedWet());
        assertEquals(0.25, climate.scopedDry());
        climate.restore(baseSnapshot);
        assertEquals(0.0, climate.scopedWet());
        assertEquals(0.0, climate.scopedDry());
        climate.setScoped(Double.NaN, Double.POSITIVE_INFINITY);
        assertEquals(0.0, climate.scopedWet());
        assertEquals(0.0, climate.scopedDry());
        climate.setScoped(999.0, 999.0);
        assertEquals(Climate.Const.MAX_WET, climate.scopedWet());
        assertEquals(1.0, climate.scopedDry());
        climate.clear();
        assertEquals(0.0, climate.scopedWet());
        assertEquals(0.0, climate.scopedDry());

        // 较弱临时气候不得将较强的有限手动倒计时误判为永久
        climate.wetCommand.set(1, 10.0, false);
        climate.dryCommand.set(1, 10.0, false);
        climate.refresh();
        climate.setScoped(0.249999995, 0.249999995);
        assertEquals(10.0, climate.remaining(true));
        assertEquals(10.0, climate.remaining(false));
        climate.setScoped(0.25, 0.25);
        assertEquals(Climate.Const.PERMANENT, climate.remaining(true));
        assertEquals(Climate.Const.PERMANENT, climate.remaining(false));

        // 略强于临时气候的有限自动潮湿仍须保留有限倒计时
        climate.clear();
        settings.rainWetGain = 0.250000005;
        settings.rainWetCap = 0.75;
        settings.rainWetDecay = 0.001;
        climate.tick(0.25, false, false, false, false, false, 0.5, 0.0, 0.0, true, 0.0, settings);
        climate.tick(0.05, false, false, false, false, false, 0.0, 0.0, 0.0, true, 0.0, settings);
        climate.setScoped(0.25, 0.0);
        assertTrue(climate.remaining(true) > 0.0);
    }

    // 外部修饰器支持不受地表上限截断的行走倍率、零浑水跳过浸染及策略取消时重置清洗会话
    @Test
    void runtimeModifiersScaleDirtBlockStainAndResetCancelledWash() {
        int[] calls = {0};
        double[] policy = {1.0};
        ActionSettings actions = new ActionSettings();
        RainSettings rainSettings = new RainSettings();
        MediumContact water = new MediumContact();
        MediumContact dirty = new MediumContact();
        SoilState soil = new SoilState(5L);
        PlayerSimulation sim = new PlayerSimulation(soil, new Climate(), 6L);
        PlayerSimulation.RuntimeModifiers boosted = new PlayerSimulation.RuntimeModifiers(
            150.0, 0.0, 0.5, 0.0, (medium, baseFraction) -> 1.0
        );
        PlayerSimulation.WashPolicy togglePolicy = (medium, baseFraction) -> {
            calls[0]++;
            return policy[0];
        };

        assertEquals(PlayerSimulation.RuntimeModifiers.Const.MAX_DIRT_MULTIPLIER, boosted.walkDirt());
        sim.step(new PlayerSimulation.StepInput(0.0, 0.0, 0.0, true, false, false, false, false, true, true, true,
            1.0, 0.0, 0.0, 0.0, rainSettings, actions, 1.0, MediumContact.Const.EMPTY, false, boosted));
        assertEquals(0.5, sim.climate.scopedWet());
        // 超过地表倍率上限的外部修饰倍率仍须完整参与综合倍率计算
        assertEquals((1.0 + 0.5 * 1.0 * 1.5) * 100.0, sim.currentMultiplier, 1e-9);

        dirty.hasWater = dirty.hasDirty = dirty.water[0] = dirty.dirty[0] = true;
        sim.tickContacts(dirty, false, false, true, 1.0, 1.0, 1.0, actions, 0.0, togglePolicy);
        assertEquals(0, calls[0]);
        assertEquals(0.0, soil.stainBudget(SoilState.Const.CHANNEL_LOW));
        assertEquals(0.0, soil.stainBudget(SoilState.Const.CHANNEL_HIGH));

        water.hasWater = water.water[0] = true;
        soil.inner.restorePixel(0, 0.5f, 0.0f, 0, 1);
        sim.tickContacts(water, false, false, true, 0.4, 0.4, 1.0, actions, 1.0, togglePolicy);
        assertEquals(1, calls[0]);
        assertEquals(0.5f, soil.inner.depth[0]);
        // 取消期间大幅移动不得积累步距，且必须清空此前已累计的步距
        policy[0] = 0.0;
        sim.tickContacts(water, false, false, true, 10.0, 10.0, 1.0, actions, 1.0, togglePolicy);
        assertEquals(0.5f, soil.inner.depth[0]);
        policy[0] = 1.0;
        sim.tickContacts(water, false, false, true, 0.1, 0.1, 1.0, actions, 1.0, togglePolicy);
        assertEquals(0.5f, soil.inner.depth[0]);
        sim.tickContacts(water, false, false, true, 0.4, 0.4, 1.0, actions, 1.0, togglePolicy);
        assertTrue(soil.inner.depth[0] < 0.5f);
        // 返回无穷大倍率同样取消清洗并重置已累计步距
        soil.inner.restorePixel(0, 0.5f, 0.0f, 0, 1);
        sim.tickContacts(water, false, false, true, 0.4, 0.4, 1.0, actions, 1.0, togglePolicy);
        policy[0] = Double.POSITIVE_INFINITY;
        sim.tickContacts(water, false, false, true, 2.0, 2.0, 1.0, actions, 1.0, togglePolicy);
        assertEquals(0.5f, soil.inner.depth[0]);
        policy[0] = 1.0;
        sim.tickContacts(water, false, false, true, 0.1, 0.1, 1.0, actions, 1.0, togglePolicy);
        assertEquals(0.5f, soil.inner.depth[0]);
        // 返回中止信号时立即结束本帧剩余介质与浑水浸染模拟
        water.hasDirty = true;
        water.dirty[1] = true;
        water.water[1] = true;
        policy[0] = PlayerSimulation.WashPolicy.Const.ABORT;
        sim.tickContacts(water, false, false, true, 2.0, 2.0, 1.0, actions, 1.0, togglePolicy);
        assertEquals(0.5f, soil.inner.depth[0]);
        assertEquals(0.0, soil.stainBudget(SoilState.Const.CHANNEL_LOW));
        assertEquals(0.0, soil.stainBudget(SoilState.Const.CHANNEL_HIGH));
    }

    // 校验手动像素浓度与抖落比例的边界防护、微量临时气候一致性及遮罩无分配对比
    @Test
    void soilBoundsTinyScopedClimateAndSkinMaskMatches() throws Exception {
        long version;
        SoilLayer layer = new SoilLayer();
        SoilState state = new SoilState(13L);
        Climate climate = new Climate();
        SkinMask mask;
        Method setPixelDepth = SoilLayer.class.getDeclaredMethod("setPixelDepth", int.class, float.class, StainMaterial.class);

        setPixelDepth.setAccessible(true);
        layer.restorePixel(0, 0.5f, 0.4f, 0x112233, 1);
        version = layer.version;
        setPixelDepth.invoke(layer, -1, 0.8f, StainMaterial.Const.DEFAULT_DUST);
        setPixelDepth.invoke(layer, LegPixel.Const.COUNT, 0.8f, StainMaterial.Const.DEFAULT_DUST);
        setPixelDepth.invoke(layer, 0, Float.POSITIVE_INFINITY, StainMaterial.Const.DEFAULT_DUST);
        setPixelDepth.invoke(layer, 0, Float.NEGATIVE_INFINITY, StainMaterial.Const.DEFAULT_DUST);
        setPixelDepth.invoke(layer, 0, Float.NaN, StainMaterial.Const.DEFAULT_DUST);
        assertEquals(0.5f, layer.depth[0]);
        assertEquals(version, layer.version);

        layer.shake(-0.5f);
        layer.shake(Float.NaN);
        layer.shake(Float.POSITIVE_INFINITY);
        assertEquals(0.5f, layer.depth[0]);
        assertEquals(0.4f, layer.loose[0]);
        assertEquals(version, layer.version);
        layer.shake(Float.MIN_VALUE);
        assertEquals(0.5f, layer.depth[0]);
        assertEquals(0.4f, layer.loose[0]);
        assertEquals(version, layer.version);
        state.inner.restorePixel(0, 0.5f, 0.4f, 0x112233, 1);
        version = state.inner.version;
        state.shake(Double.POSITIVE_INFINITY);
        assertEquals(0.5f, state.inner.depth[0]);
        assertEquals(0.4f, state.inner.loose[0]);
        assertEquals(version, state.inner.version);
        layer.shake(5.0f);
        assertEquals(0.1f, layer.depth[0], 1e-6);
        assertEquals(0.0f, layer.loose[0]);

        climate.setScoped(1e-12, 1e-12);
        assertEquals(0.0, climate.scopedWet());
        assertEquals(0.0, climate.scopedDry());
        assertFalse(climate.moist(false, 0.0));
        assertEquals(0, climate.effectiveWetLevel());
        assertEquals(0, climate.effectiveDryLevel());
        assertEquals(0.0, climate.remaining(true));
        assertEquals(0.0, climate.remaining(false));
        climate.setScoped(1e-6, 1e-6);
        assertTrue(climate.moist(false, 0.0));
        assertEquals(1, climate.effectiveWetLevel());
        assertEquals(1, climate.effectiveDryLevel());
        assertEquals(Climate.Const.PERMANENT, climate.remaining(true));
        assertEquals(Climate.Const.PERMANENT, climate.remaining(false));
        assertFalse(DirtyMessages.current(DirtyMessages.translator("en_us"), state, climate, 1.0, 1.0)
            .get(0).contains("Wet §a+0%"));
        assertFalse(DirtyMessages.current(DirtyMessages.translator("en_us"), state, climate, 1.0, 1.0)
            .get(0).contains("Dry §c-0%"));
        assertEquals(0, Climate.level(0.0));
        assertEquals(0, Climate.level(Double.NaN));
        assertEquals(0, Climate.level(1e-12));
        assertEquals(1, Climate.level(1e-6));

        state.inner.original[0] = 0xff101010;
        state.outer.original[0] = 0;
        state.outer.original[1] = 0xfff0f0f0;
        state.leftOuter = false;
        mask = SkinMask.capture(state);
        assertTrue(mask.matches(state));
        assertFalse(mask.matches(null));
        state.leftOuter = true;
        assertFalse(mask.matches(state));
        state.leftOuter = false;
        assertTrue(mask.matches(state));
        state.outer.original[0] = 0xffffffff;
        assertFalse(mask.matches(state));
        state.outer.original[0] = 0;
        state.inner.original[0] = 0xffffffff;
        assertFalse(mask.matches(state));
    }
}
