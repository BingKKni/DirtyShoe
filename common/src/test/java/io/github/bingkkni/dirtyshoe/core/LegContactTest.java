package io.github.bingkkni.dirtyshoe.core;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.ActionSettings;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegKinematics;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.SkinMask;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 双腿投影、标准护甲遮罩与跨帧介质清洗的回归测试
class LegContactTest {
    // 在原点构造满水炼药锅，其他格子为空气
    private static void fillCauldron(int x, int y, int z, LegKinematics.Cell cell) {
        if (x != 0 || y != 0 || z != 0) return;
        cell.fluid = LegKinematics.Medium.WATER;
        cell.fluidBottom = LegKinematics.Const.CAULDRON_BOTTOM;
        cell.fluidTop = LegKinematics.cauldronTop(0, 3);
        cell.fluidInset = LegKinematics.Const.CAULDRON_INSET;
    }

    // 覆盖原地跳跃时两种飞溅带宽度，普通涉水不得因垂直位移获得清洗预算
    @Test
    void jumpingInPlaceWashesOnlyInsideTheCauldron() {
        jumpInWater(true, false);
        jumpInWater(true, true);
        jumpInWater(false, true);
    }

    // 从锅底起跳，逐帧推进重力、阻力、离水、重新接触和落地
    private static void jumpInWater(boolean cauldron, boolean movingSplash) {
        int sole = 0;
        double floor = LegKinematics.Const.CAULDRON_BOTTOM;
        double y = floor;
        double velocity = 0.42;
        boolean airborne = false;
        boolean leftWater = false;
        boolean reentered = false;
        SoilState soil = new SoilState(42L);
        PlayerSimulation sim = new PlayerSimulation(soil, new Climate(), 4L);
        LegKinematics.Sampler sampler = new LegKinematics.Sampler();
        LegKinematics.Pose pose;
        LegKinematics.BlockLookup lookup = (bx, by, bz, out) -> {
            fillCauldron(bx, by, bz, out);
            if (!cauldron) out.fluidInset = 0.0;
        };
        MediumContact contact;

        while (!LegPixel.ALL.get(sole).sole()) sole++;
        // 固结污渍不会被干燥跳跃抖落，确保只测清洗效果
        soil.inner.restorePixel(sole, 0.5f, 0.0f, 0, 1);
        for (int tick = 0; tick < 20; tick++) {
            pose = new LegKinematics.Pose(0.5, y, 0.5, 0, 0, 0, false, false, 1);
            assertEquals(airborne, sim.isMovingTo(0.5, y, 0.5));
            contact = sampler.sample(pose, movingSplash && sim.isMovingTo(0.5, y, 0.5), false, y < 1.05, lookup);
            sim.step(new PlayerSimulation.StepInput(
                0.5, y, 0.5, y == floor, tick == 1, false, false, false, true, true, true,
                1.0, 0.0, 0.0, 0.0, null, new ActionSettings(), 1.0, contact, false, PlayerSimulation.RuntimeModifiers.Const.NONE
            ));
            if (!airborne) {
                assertTrue(sim.inWater);
                assertEquals(cauldron, contact.cauldron[sole]);
                assertEquals(0.5f, soil.inner.depth[sole]);
            } else {
                leftWater |= !sim.inWater;
                reentered |= leftWater && sim.inWater;
                if (y == floor) break;
            }
            // 按原版起跳速度逐步积分竖直位移，落地时截断到锅底
            airborne = true;
            y = Math.max(floor, y + velocity);
            velocity = (velocity - 0.08) * 0.98;
        }
        assertTrue(reentered);
        assertEquals(floor, y);
        if (cauldron) assertTrue(soil.inner.depth[sole] < 0.5f);
        else assertEquals(0.5f, soil.inner.depth[sole]);
    }

    // 预判不推进上一步位置，过滤抖动、非法坐标、初次定位和传送
    @Test
    void movementPreviewChecksBothThresholdsWithoutAdvancing() {
        PlayerSimulation sim = new PlayerSimulation(new SoilState(1L), new Climate(), 2L);
        PlayerSimulation.StepInput origin = new PlayerSimulation.StepInput(
            0, 0, 0, true, false, false, false, false, true, true, true,
            1, 0, 0.0, 0.0, null, new ActionSettings(), 1, MediumContact.Const.EMPTY, false, PlayerSimulation.RuntimeModifiers.Const.NONE
        );

        assertFalse(sim.isMovingTo(1, 0, 0));
        sim.step(origin);
        assertFalse(sim.isMovingTo(0, PlayerSimulation.Const.MOVE_EPSILON, 0));
        assertTrue(sim.isMovingTo(0, 0.42, 0));
        assertFalse(sim.isMovingTo(Double.NaN, 0, 0));
        assertFalse(sim.isMovingTo(0, Double.POSITIVE_INFINITY, 0));
        assertFalse(sim.isMovingTo(0, 0, 5));
        assertTrue(sim.isMovingTo(0, 0, 4));
        assertFalse(sim.isMovingTo(0, 0, 0));
        sim.teleport();
        assertFalse(sim.isMovingTo(1, 0, 0));
    }

    // 同帧接触锅内清水、普通清水和浑水时只在对应像素上累计各自的步距
    @Test
    void mixedWaterKeepsIndependentMasksAndTravel() {
        double[] coords = new double[LegPixel.Const.COUNT * 3];
        SoilState soil = new SoilState(10L);
        PlayerSimulation sim = new PlayerSimulation(soil, new Climate(), 11L);
        MediumContact contact;

        for (int i = 0; i < 3; i++) {
            // 将相邻像素分别投到不同水体的中心
            coords[i * 3] = i + 0.5;
            coords[i * 3 + 1] = coords[i * 3 + 2] = 0.5;
            soil.inner.restorePixel(i, 0.5f, 0.0f, 0, 1);
        }
        contact = LegKinematics.sampleProjected(0.25, coords, 0.0, false, true, (x, y, z, out) -> {
            fillCauldron(0, y, z, out);
            if (x != 0) out.fluidInset = 0.0;
            if (x == 2) out.fluid |= LegKinematics.Medium.DIRTY_WATER;
        });
        assertTrue(contact.hasWater && contact.hasDirty && contact.cauldron[0]);
        assertFalse(contact.cauldron[1] || contact.cauldron[2]);
        sim.tickContacts(contact, false, false, true, 0.0, 0.5, 1.0, new ActionSettings(), 1.0, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0.475f, soil.inner.depth[0], 1e-6);
        assertEquals(0.5f, soil.inner.depth[1]);
        assertEquals(0.5f, soil.inner.depth[2]);
        assertEquals(0.0, soil.stainBudget(SoilState.Const.CHANNEL_HIGH));
        sim.tickContacts(contact, false, false, true, 0.5, 0.5, 1.0, new ActionSettings(), 1.0, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0.45f, soil.inner.depth[0], 1e-6);
        assertEquals(0.475f, soil.inner.depth[1], 1e-6);
        assertEquals(0.5f, soil.inner.depth[2]);
        sim.tickContacts(contact, false, false, true, 0.0, 0.4, 1.0, new ActionSettings(), 1.0, PlayerSimulation.WashPolicy.Const.DEFAULT);
        sim.tickContacts(MediumContact.Const.EMPTY, false, false, true, 0.0, 0.0, 1.0, new ActionSettings(), 1.0, PlayerSimulation.WashPolicy.Const.DEFAULT);
        sim.tickContacts(contact, false, false, true, 0.0, 0.1, 1.0, new ActionSettings(), 1.0, PlayerSimulation.WashPolicy.Const.DEFAULT);
        assertEquals(0.45f, soil.inner.depth[0], 1e-6);
    }

    // 在同一坐标切换方块，验证缓存跨帧失效，旧掩码和共享空结果均保持不变
    @Test
    void samplerReusesCellsButNeverContactResults() {
        int[] calls = {0};
        LegKinematics.Cell[] first = new LegKinematics.Cell[1];
        LegKinematics.Pose pose = new LegKinematics.Pose(0.5, 0.25, 0.5, 0, 0, 0, false, false, 1);
        LegKinematics.Sampler sampler = new LegKinematics.Sampler();
        MediumContact water;
        MediumContact snow;

        water = sampler.sample(pose, false, true, true, (x, y, z, cell) -> {
            first[0] = cell;
            calls[0]++;
            fillCauldron(x, y, z, cell);
        });
        assertEquals(1, calls[0]);
        snow = sampler.sample(pose, false, true, true, (x, y, z, cell) -> {
            assertSame(first[0], cell);
            calls[0]++;
            cell.powderSnow = true;
        });
        assertEquals(2, calls[0]);
        assertSame(MediumContact.Const.EMPTY, sampler.sample(pose, false, true, true, (x, y, z, cell) -> {}));
        assertNotSame(water, snow);
        assertTrue(water.hasWater && water.cauldron[40] && !water.hasPowderSnow);
        assertTrue(snow.hasPowderSnow && snow.powderSnow[40] && !snow.hasWater);
        assertTrue(MediumContact.Const.EMPTY.isEmpty());
        assertFalse(MediumContact.Const.EMPTY.cauldron[40]);
    }

    // 投影给定姿态到独立缓冲，便于比较边界帧
    private static double[] project(LegKinematics.Pose pose) {
        double[] coords = new double[LegPixel.Const.COUNT * 3];

        LegKinematics.project(pose, coords);
        return coords;
    }

    // 潜行下移不受模型缩放影响，旧枢轴相较新枢轴会进一步改变雪线接触
    @Test
    void crouchingUsesRenderOffsetAndVersionSpecificLegPivot() {
        LegKinematics.Pose pose = new LegKinematics.Pose(0.5, 0.5, 0.5, 0, 0, 0, true, false, 2);
        double[] stand = project(new LegKinematics.Pose(0.5, 0.5, 0.5, 0, 0, 0, false, false, 2));
        double[] crouch = project(pose);
        LegKinematics.BlockLookup snow = (x, y, z, out) -> {
            out.snow = true;
            out.snowTop = crouch[1] - 0.01;
        };

        assertEquals(stand[1] - 0.25, crouch[1], 1e-9);
        assertEquals(stand[2] - 0.46875, crouch[2], 1e-9);
        assertFalse(LegKinematics.sample(pose, false, true, false, snow).snow[0]);
        assertFalse(new LegKinematics.Sampler().sample(pose, false, true, false, snow).snow[0]);
        assertTrue(new LegKinematics.Sampler(true).sample(pose, false, true, false, snow).snow[0]);
    }

    // 起泳插值、退出俯卧、陆地爬行和实体入水使用互不替代的状态量
    @Test
    void swimPitchAndProneTranslationHaveDifferentBoundaries() {
        double[] stand = project(new LegKinematics.Pose(0, 0, 0, 180, 0, 0, false, false, 1));
        double[] start = project(new LegKinematics.Pose(0, 0, 0, 180, 30, 0, 0, false, true, true, 0, 1, true));
        double[] enter = project(new LegKinematics.Pose(0, 0, 0, 180, 30, 0, 0, false, true, true, 0.5f, 1, true));
        double[] exit = project(new LegKinematics.Pose(0, 0, 0, 180, 30, 0, 0, false, false, true, 0.5f, 1, false));
        double[] crawl = project(new LegKinematics.Pose(0, 0, 0, 180, 30, 0, 0, false, false, false, 0.5f, 1, true));
        double[] level = project(new LegKinematics.Pose(0, 0, 0, 180, 0, 0, 0, false, true, true, 0.5f, 1, true));

        assertArrayEquals(stand, start, 1e-9);
        assertArrayEquals(level, crawl, 1e-9);
        // 水中按视角插值俯仰后旋转完整俯卧偏移，退出帧只保留旋转
        assertEquals(-0.5 + 0.3 * Math.sin(Math.PI / 3), enter[1] - exit[1], 1e-9);
        assertEquals(Math.sin(Math.PI / 3) + 0.15, enter[2] - exit[2], 1e-9);
        assertTrue(Math.abs(crawl[1] - enter[1]) > 0.05);
    }

    // 用原版铁、金、钻石护甲的 64x32 贴图行列独立校验左右腿六个面
    @Test
    void standardArmorMatchesVanillaOpaqueUvRows() {
        SoilLayer boots = new SoilLayer();
        SoilLayer leggings = new SoilLayer();
        LegPixel pixel;

        SkinMask.applyStandardArmorMask(boots, true);
        SkinMask.applyStandardArmorMask(leggings, false);
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            pixel = LegPixel.ALL.get(i);
            // 顶面和底面共用行范围，腿侧按贴图行区分靴口和裤脚
            assertEquals(pixel.v() < 4 ? pixel.armorU() >= 8 : pixel.v() >= 10, boots.exists(i));
            assertEquals(pixel.v() < 4 ? pixel.armorU() < 8 : pixel.v() <= 12, leggings.exists(i));
        }
    }

    // 营火顶面上的脚底像素仍在火格内，离格后缓存不能残留
    @Test
    void campfireContact() {
        // 为每个腿部像素分配世界坐标分量
        double[] points = new double[LegPixel.Const.COUNT * 3];
        LegKinematics.Cell cell = new LegKinematics.Cell();
        MediumContact contact;

        // 将脚底放在营火碰撞面上，另一像素高于火焰
        points[1] = 7.0 / 16.0;
        points[4] = 1.01;
        points[7] = 1.0;
        contact = LegKinematics.sampleProjected(0, points, 0.2, false, true, (x, y, z, out) -> {
            if (y == 0) out.setFire(y);
        });
        assertFalse(contact.isEmpty());
        assertTrue(contact.hasFire);
        assertTrue(contact.fire[0]);
        assertFalse(contact.fire[1]);
        assertTrue(contact.fire[2]);
        cell.setFire(0);
        cell.reset();
        assertFalse(cell.fire);
        assertEquals(0, cell.fireTop);
    }
}
