package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.ActionSettings;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 在共享接触掩码上验证介质分流和换装边界
class ContactPhysicsTest {
    // 清水不应冲淡同一接触区域内的浑水像素，积雪与细雪分别结算
    @Test
    void mixedContactsWashOnlyMatchingPixels() {
        float before;
        SoilState soil = new SoilState(3L);
        ContactPhysics physics = new ContactPhysics(soil, new Climate());
        MediumContact contact = new MediumContact();

        for (int i = 0; i < 5; i++) soil.inner.hit(i, 0, false);
        before = soil.inner.depth[0];
        contact.hasWater = contact.water[0] = contact.water[1] = true;
        contact.hasDirty = contact.dirty[1] = true;
        contact.hasSnow = contact.snow[2] = true;
        contact.hasPowderSnow = contact.powderSnow[3] = true;
        physics.tick(contact, false, false, true, 0.5, 0.5, new ActionSettings());
        // 各介质按自身清洗比例扣减，未接触和浑水区域保持原浓度
        assertEquals(before * 0.95, soil.inner.depth[0], 1e-6);
        assertEquals(before, soil.inner.depth[1]);
        assertEquals(before * 0.98, soil.inner.depth[2], 1e-6);
        assertEquals(before * 0.95, soil.inner.depth[3], 1e-6);
        assertEquals(before, soil.inner.depth[4]);
        contact.hasLava = contact.lava[4] = true;
        physics.tick(contact, false, false, true, 0.5, 0.5, new ActionSettings());
        // 同时接触岩浆时不重复应用清水预算
        assertEquals(before * 0.95, soil.inner.depth[0], 1e-6);
        assertEquals(before * 0.7, soil.inner.depth[4], 1e-6);
    }

    // 旁观不产生浸染，浑水游泳按实际游动距离积累污渍
    @Test
    void swimmingInDirtyWaterStainsWithoutHorizontalTravel() {
        SoilState soil = new SoilState(8L);
        ContactPhysics physics = new ContactPhysics(soil, new Climate());
        MediumContact contact = new MediumContact();

        contact.hasWater = contact.hasDirty = true;
        Arrays.fill(contact.water, true);
        Arrays.fill(contact.dirty, true);
        physics.tick(contact, true, true, true, 0, 3, new ActionSettings());
        assertTrue(soil.inner.isEmpty());
        physics.tick(contact, false, true, true, 0, 3, new ActionSettings());
        assertFalse(soil.inner.isEmpty());
    }

    // 水中静止换装与离水重入均不能沿用前一次接触的步距
    @Test
    @Timeout(10)
    void replacingBootsAndLeavingWaterDiscardPartialSteps() {
        float before;
        SoilState soil = new SoilState(7L);
        SoilLayer old = new SoilLayer();
        ContactPhysics physics = new ContactPhysics(soil, new Climate());
        MediumContact contact = new MediumContact();

        contact.hasWater = contact.water[0] = true;
        soil.boots = old;
        old.hit(0, 0, false);
        physics.tick(contact, false, false, true, 0.4, 0.4, new ActionSettings());
        soil.boots = new SoilLayer();
        soil.boots.hit(0, 0, false);
        before = soil.boots.depth[0];
        physics.tick(contact, false, false, true, 0, 0, new ActionSettings());
        physics.tick(contact, false, false, true, 0.1, 0.1, new ActionSettings());
        assertEquals(before, soil.boots.depth[0]);
        physics.tick(MediumContact.Const.EMPTY, false, false, true, 0, 0, new ActionSettings());
        physics.tick(contact, false, false, true, 0.4, 0.4, new ActionSettings());
        assertEquals(before, soil.boots.depth[0]);
        physics.tick(contact, false, false, true, 0.1, 0.1, new ActionSettings());
        assertTrue(soil.boots.depth[0] < before);
        assertEquals(before, old.depth[0]);
    }

    // 仅移动时按火焰倍率清洗，超额倍率缩短步距
    @Test
    void fireWash() {
        ActionSettings actions = new ActionSettings();
        SoilState soil = new SoilState(3);
        ContactPhysics physics = new ContactPhysics(soil, new Climate());
        MediumContact fire = new MediumContact();

        soil.inner.restorePixel(0, 0.5f, 0, 0, 1);
        fire.hasFire = fire.fire[0] = true;
        physics.tick(fire, false, false, true, 0, 0, actions);
        assertEquals(0.5, soil.inner.depth[0]);
        physics.tick(fire, false, false, true, 0.5, 0.5, actions);
        assertEquals(0.45, soil.inner.depth[0], 1e-6);
        actions.fireWash = 0;
        physics.tick(fire, false, false, true, 1, 1, actions);
        assertEquals(0.45, soil.inner.depth[0], 1e-6);
        actions.fireWash = 20;
        physics.tick(fire, false, false, true, 0.25, 0.25, actions);
        assertEquals(0, soil.inner.depth[0]);
    }
}
