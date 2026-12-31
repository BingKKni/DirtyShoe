package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.client.compat.extragore.BloodCommands;
import io.github.bingkkni.dirtyshoe.client.compat.extragore.BloodStainTracker;
import io.github.bingkkni.dirtyshoe.client.compat.extragore.ExtraGoreBridge;
import io.github.bingkkni.dirtyshoe.client.render.TexturePixels;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.session.ClientSessionState;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.ActionSettings;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

// Extra Gore 5.4 纯客户端血渍兼容桥、物理隔离、混色与指令路由单元测试
final class ExtraGoreCompatTest {
    // 未加载 Extra Gore 时桥接层应安全停用且不抛异常
    @Test
    void unavailableBridgeIsSafe() {
        ExtraGoreBridge.SampleResult out = new ExtraGoreBridge.SampleResult();

        assertFalse(ExtraGoreBridge.isAvailable());
        assertFalse(ExtraGoreBridge.prepareTick());
        ExtraGoreBridge.sampleGround(0.0, 0.0, 0.0, out);
        assertFalse(out.hit);
        assertEquals(ExtraGoreBridge.Const.DEFAULT_BLOOD_RGB, ExtraGoreBridge.defaultBloodRgb());
        ExtraGoreBridge.invalidateAtlasCache();
    }

    // 校验普通血、绿血与黏性血的双层色彩校准及透明边缘回退过滤
    @Test
    void colorCalibrationAndFallbackWindow() {
        int redNormal = ExtraGoreBridge.fallbackCalibratedRgb(0xff0000, false);
        int redViscous = ExtraGoreBridge.fallbackCalibratedRgb(0xff0000, true);
        int greenNormal = ExtraGoreBridge.calibratePixelRgb(0xff808080, 0x00ff00, false);

        assertEquals(0x720000, redNormal);
        assertEquals(0x7b0000, redViscous);
        assertEquals(0, (greenNormal >> 16) & 255);
        assertTrue(((greenNormal >> 8) & 255) > 100 && ((greenNormal >> 8) & 255) < 125);
        assertEquals(0, greenNormal & 255);
        assertEquals(-1, ExtraGoreBridge.fallbackSample(0.1, 0.5, 0xff0000, false));
        assertEquals(-1, ExtraGoreBridge.fallbackSample(0.5, 0.9, 0xff0000, false));
        assertEquals(-1, ExtraGoreBridge.fallbackSample(Double.NaN, 0.5, 0xff0000, false));
        assertEquals(-1, ExtraGoreBridge.fallbackSample(0.5, Double.NaN, 0xff0000, false));
        assertEquals(-1, ExtraGoreBridge.fallbackSample(Double.POSITIVE_INFINITY, 0.5, 0xff0000, false));
        assertEquals(redNormal, ExtraGoreBridge.fallbackSample(0.5, 0.5, 0xff0000, false));
    }

    // 校验逆旋转局部 UV 映射与二维三角形重心插值高度判定
    @Test
    void rotatedUvAndTriangleBarycentric() {
        float angle = (float) (Math.PI / 2.0);
        double u;
        double v;
        double hitY;
        double missY;
        double degenY;

        u = ExtraGoreBridge.rotatedU(0.0, 0.5, 1.0f, angle);
        v = ExtraGoreBridge.rotatedV(0.0, 0.5, 1.0f, angle);
        assertEquals(0.75, u, 1e-6);
        assertEquals(0.5, v, 1e-6);

        hitY = ExtraGoreBridge.triangleHitY(
            0.25, 0.25,
            0.0, 1.0, 0.0,
            1.0, 2.0, 0.0,
            0.0, 3.0, 1.0
        );
        assertEquals(1.75, hitY, 1e-6);

        missY = ExtraGoreBridge.triangleHitY(
            0.9, 0.9,
            0.0, 1.0, 0.0,
            1.0, 2.0, 0.0,
            0.0, 3.0, 1.0
        );
        assertTrue(Double.isNaN(missY));

        degenY = ExtraGoreBridge.triangleHitY(
            0.5, 0.5,
            0.0, 0.0, 0.0,
            1.0, 0.0, 1.0,
            2.0, 0.0, 2.0
        );
        assertTrue(Double.isNaN(degenY));

        assertTrue(Double.isNaN(ExtraGoreBridge.triangleHitY(
            Double.NaN, 0.25,
            0.0, 1.0, 0.0,
            1.0, 2.0, 0.0,
            0.0, 3.0, 1.0
        )));
        assertTrue(Double.isNaN(ExtraGoreBridge.triangleHitY(
            0.25, 0.25,
            Double.NaN, 1.0, 0.0,
            1.0, 2.0, 0.0,
            0.0, 3.0, 1.0
        )));
        assertTrue(Double.isNaN(ExtraGoreBridge.triangleHitY(
            0.25, 0.25,
            0.0, Double.NaN, 0.0,
            1.0, 2.0, 0.0,
            0.0, 3.0, 1.0
        )));
    }

    // 校验 Porter-Duff 上层血渍覆盖普通灰尘的合成公式及空输入边界
    @Test
    void porterDuffCompositeArgb() {
        int onlyDust;
        int onlyBlood;
        int layered;
        int r;
        int g;
        int b;

        assertEquals(0, TexturePixels.compositeArgb(0.0f, 0x171719, 0.0f, 0x720000));
        assertEquals(0, TexturePixels.compositeArgb(Float.NaN, 0x171719, -1.0f, 0x720000));

        onlyDust = TexturePixels.compositeArgb(0.5f, 0x102030, 0.0f, 0xff0000);
        assertEquals(128, onlyDust >>> 24);
        assertEquals(0x102030, onlyDust & 0xffffff);

        onlyBlood = TexturePixels.compositeArgb(0.0f, 0x102030, 0.5f, 0x800000);
        assertEquals(128, onlyBlood >>> 24);
        assertEquals(0x800000, onlyBlood & 0xffffff);

        layered = TexturePixels.compositeArgb(0.5f, 0x0000ff, 0.5f, 0xff0000);
        assertEquals(191, layered >>> 24);
        r = (layered >> 16) & 255;
        g = (layered >> 8) & 255;
        b = layered & 255;
        assertTrue(r > b);
        assertEquals(170, r, 2);
        assertEquals(0, g);
        assertEquals(85, b, 2);
    }

    // 校验血渍子命令路径精确匹配且绝不误截其他脏污指令
    @Test
    void bloodSubcommandMatching() {
        assertEquals(BloodCommands.Subcommand.COVERAGE, BloodCommands.matchBloodSubcommand("/dirtyshoe set bloodcoverage 50%"));
        assertEquals(BloodCommands.Subcommand.CONCENTRATION, BloodCommands.matchBloodSubcommand("  /DiRtYsHoE:DiRtYsHoE set bloodconcentration 80% "));
        assertEquals(BloodCommands.Subcommand.COVERAGE, BloodCommands.matchBloodSubcommand("dirtyshoe set bloodcoverage"));
        assertEquals("50%", BloodCommands.extractValueArg("/dirtyshoe set bloodcoverage 50%"));
        assertEquals("80%", BloodCommands.extractValueArg("dirtyshoe set bloodconcentration   80%  "));
        assertEquals("", BloodCommands.extractValueArg("/dirtyshoe set bloodcoverage"));

        for (String ignored : List.of(
            "/dirtyshoe reload",
            "/dirtyshoe help",
            "/dirtyshoe current",
            "/dirtyshoe set coverage 50%",
            "/dirtyshoe set concentration 50%",
            "/dirtyshoe set effect wet 30",
            "/dirtyshoe set armorcheck enable",
            "/dirtyshoe set bloodcoverage_extra 50%",
            "/dirtyshoe set bloodconcentration2 50%",
            "/other set bloodcoverage 50%"
        )) {
            assertEquals(BloodCommands.Subcommand.NONE, BloodCommands.matchBloodSubcommand(ignored), ignored);
        }
    }

    // 校验左右脚隔离、护甲遮挡不穿透皮肤、干跳不抖落、清水独立清洗及死亡清皮保靴
    @Test
    void bloodPhysicsIsolationAndWashing() {
        BloodStainTracker.PlayerBlood state = new BloodStainTracker.PlayerBlood(42L);
        SoilState ordinary = new SoilState(7L);
        SoilState blood;
        SoilLayer boots;
        MediumContact water = new MediumContact();
        ActionSettings actions = new ActionSettings();
        ItemStack bootStack;

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        bootStack = new ItemStack(Items.LEATHER_BOOTS);
        ordinary.inner.hit(0, 0x171719, true);
        blood = state.ensureBlood(99L);
        state.syncState(true, false, false, ItemStack.EMPTY, ItemStack.EMPTY, false,
            EquipmentTracker::serverId, EquipmentTracker::canonicalSignature);

        // 左脚踩血仅污染左脚低处像素，且浮尘分量必须为零以免疫干跳抖落
        assertTrue(state.applyFootBlood(LegPixel.Const.LEG_LEFT, 12.0, 0x720000) > 0);
        for (int i = 0; i < LegPixel.Const.COUNT; i++) {
            if (blood.inner.dirty(i)) {
                assertEquals(LegPixel.Const.LEG_LEFT, LegPixel.LEGS[i]);
                assertTrue(LegPixel.HEIGHTS[i] <= BloodStainTracker.Const.MAX_BLOOD_HEIGHT);
                assertEquals(0.0f, blood.inner.loose[i]);
            }
        }
        blood.shake(10.0);
        assertFalse(blood.inner.isEmpty());

        // 清水洗去血渍后普通灰尘必须完好无损
        Arrays.fill(water.water, true);
        water.hasWater = true;
        for (int n = 0; n < 80; n++) {
            state.wash(water, false, false, true, 0.5, 0.5, actions);
        }
        assertFalse(BloodStainTracker.hasAnyBlood(blood));
        assertFalse(ordinary.inner.isEmpty());
        assertFalse(state.setConcentration(0.5));

        // 穿靴踩血应仅写入外露靴子层，不穿透到脚皮
        state.syncState(true, false, false, bootStack, ItemStack.EMPTY, true,
            EquipmentTracker::serverId, EquipmentTracker::canonicalSignature);
        boots = state.boots.layer;
        assertNotNull(boots);
        assertTrue(state.applyFootBlood(LegPixel.Const.LEG_RIGHT, 12.0, 0x720000) > 0);
        assertTrue(blood.inner.isEmpty());
        assertFalse(boots.isEmpty());

        // 死亡清空皮肤血渍但保留靴子血渍
        state.applyFootBlood(LegPixel.Const.LEG_LEFT, 4.0, 0x720000);
        blood.inner.hit(230, 0x720000, false);
        state.onDeath();
        assertTrue(blood.inner.isEmpty());
        assertFalse(boots.isEmpty());

        // 血渍覆盖率清零不得影响普通灰尘
        state.setCoverage(0.0, 0x720000);
        assertFalse(BloodStainTracker.hasAnyBlood(blood));
        assertFalse(ordinary.inner.isEmpty());
    }

    // 校验护甲连续性绑定：同引用保留、服务端 ID 增删保留、克隆一致保留、异物清空且避免每 tick 哈希
    @Test
    void conservativeSlotBindingAvoidsRedundantHashing() {
        AtomicInteger hashCalls = new AtomicInteger();
        BloodStainTracker.SlotBinding binding = new BloodStainTracker.SlotBinding();
        ItemStack first;
        ItemStack sameClone;
        ItemStack differentEnchant;
        SoilLayer originalLayer;
        SoilLayer retained;

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        first = new ItemStack(Items.LEATHER_BOOTS);
        originalLayer = binding.resolve(
            EquipmentSlot.FEET,
            first,
            true,
            EquipmentTracker::serverId,
            stack -> {
                hashCalls.incrementAndGet();
                return EquipmentTracker.canonicalSignature(stack);
            }
        );
        assertNotNull(originalLayer);
        originalLayer.hit(0, 0x720000, false);
        assertEquals(0, hashCalls.get());

        // 同引用耐久变化与服务端标识增删均不得清空血渍或重复计算签名
        first.setDamageValue(5);
        first.getOrCreateTag().putString("dirtyshoe_id", "00000000-0000-0000-0000-000000000001");
        retained = binding.resolve(
            EquipmentSlot.FEET,
            first,
            false,
            EquipmentTracker::serverId,
            stack -> {
                hashCalls.incrementAndGet();
                return EquipmentTracker.canonicalSignature(stack);
            }
        );
        assertSame(originalLayer, retained);
        assertEquals(0, hashCalls.get());

        first.getOrCreateTag().remove("dirtyshoe_id");
        retained = binding.resolve(
            EquipmentSlot.FEET,
            first,
            false,
            EquipmentTracker::serverId,
            stack -> {
                hashCalls.incrementAndGet();
                return EquipmentTracker.canonicalSignature(stack);
            }
        );
        assertSame(originalLayer, retained);
        assertEquals(0, hashCalls.get());

        // 同引用多帧稳定检查不得触发额外 SHA-256
        for (int i = 0; i < 10; i++) {
            assertSame(originalLayer, binding.resolve(
                EquipmentSlot.FEET,
                first,
                false,
                EquipmentTracker::serverId,
                stack -> {
                    hashCalls.incrementAndGet();
                    return EquipmentTracker.canonicalSignature(stack);
                }
            ));
        }
        assertEquals(0, hashCalls.get());

        // 相同规范签名的新实例保留血渍，且仅在本次换栈比对时计算上一引用与新克隆签名
        sameClone = new ItemStack(Items.LEATHER_BOOTS);
        sameClone.setDamageValue(12);
        assertSame(originalLayer, binding.resolve(
            EquipmentSlot.FEET,
            sameClone,
            false,
            EquipmentTracker::serverId,
            stack -> {
                hashCalls.incrementAndGet();
                return EquipmentTracker.canonicalSignature(stack);
            }
        ));
        assertEquals(2, hashCalls.get());

        // 规范签名不同的新靴子必须清空旧血渍防串染
        differentEnchant = new ItemStack(Items.LEATHER_BOOTS);
        differentEnchant.getOrCreateTag().putString("custom", "other");
        assertNull(binding.resolve(
            EquipmentSlot.FEET,
            differentEnchant,
            false,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        ));

        // 换用不同护甲物品时重建独立图层
        originalLayer = binding.resolve(
            EquipmentSlot.FEET,
            new ItemStack(Items.IRON_BOOTS),
            true,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        );
        assertNotNull(originalLayer);
        assertNotSame(retained, originalLayer);
        assertNotEquals(0, originalLayer.count(i -> true));
    }

    // 命令方块补全上下文严禁注入纯客户端血渍候选或接管解析树
    @Test
    void commandBlockSkipsBloodSuggestions() {
        AtomicBoolean parseCalled = new AtomicBoolean();
        AtomicBoolean futureCalled = new AtomicBoolean();

        BloodCommands.augmentSuggestions(
            null,
            "/dirtyshoe set ",
            15,
            true,
            true,
            false,
            null,
            parsed -> parseCalled.set(true),
            future -> futureCalled.set(true)
        );
        BloodCommands.augmentSuggestions(
            null,
            "dirtyshoe set bloodcoverage ",
            28,
            true,
            true,
            false,
            null,
            parsed -> parseCalled.set(true),
            future -> futureCalled.set(true)
        );
        assertFalse(parseCalled.get());
        assertFalse(futureCalled.get());
    }

    // 极端坐标不得越过整数桶遍历边界，防止空间索引循环溢出死循环
    @Test
    void bucketBoundsRejectIntegerOverflowCoordinates() {
        assertTrue(ExtraGoreBridge.withinBucketBounds(0.0, 0.0, 2.0));
        assertTrue(ExtraGoreBridge.withinBucketBounds(-1000.5, 2000.25, ExtraGoreBridge.Const.MAX_BUCKET_RADIUS));
        assertFalse(ExtraGoreBridge.withinBucketBounds(Integer.MAX_VALUE, 0.0, 1.0));
        assertFalse(ExtraGoreBridge.withinBucketBounds(Integer.MAX_VALUE - 0.5, 0.0, 0.5));
        assertFalse(ExtraGoreBridge.withinBucketBounds(Integer.MIN_VALUE, 0.0, 1.0));
        assertFalse(ExtraGoreBridge.withinBucketBounds(0.0, Integer.MAX_VALUE, 0.0));
        assertFalse(ExtraGoreBridge.withinBucketBounds(0.0, Integer.MIN_VALUE + 0.5, 1.0));
        assertFalse(ExtraGoreBridge.withinBucketBounds(Double.NaN, 0.0, 1.0));
        assertFalse(ExtraGoreBridge.withinBucketBounds(0.0, Double.POSITIVE_INFINITY, 1.0));
    }

    // 护甲无服务端标识且原地修改标签后，换栈须比对当前标签避免旧副本串染
    @Test
    void slotBindingUsesCurrentTagAfterInPlaceNbtEdit() {
        AtomicInteger hashCalls = new AtomicInteger();
        BloodStainTracker.SlotBinding binding = new BloodStainTracker.SlotBinding();
        BloodStainTracker.SlotBinding secondBinding = new BloodStainTracker.SlotBinding();
        ItemStack edited;
        ItemStack staleOriginal;
        ItemStack secondEdited;
        SoilLayer originalLayer;
        SoilLayer secondLayer;

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        edited = new ItemStack(Items.LEATHER_BOOTS);
        staleOriginal = new ItemStack(Items.LEATHER_BOOTS);
        originalLayer = binding.resolve(
            EquipmentSlot.FEET,
            edited,
            true,
            EquipmentTracker::serverId,
            stack -> {
                hashCalls.incrementAndGet();
                return EquipmentTracker.canonicalSignature(stack);
            }
        );
        assertNotNull(originalLayer);
        originalLayer.hit(0, 0x720000, false);
        assertEquals(0, hashCalls.get());

        // 原地写入新标签并保持同引用同步一次，应保留原血渍且不重复哈希
        edited.getOrCreateTag().putString("custom", "enchanted");
        assertSame(originalLayer, binding.resolve(
            EquipmentSlot.FEET,
            edited,
            false,
            EquipmentTracker::serverId,
            stack -> {
                hashCalls.incrementAndGet();
                return EquipmentTracker.canonicalSignature(stack);
            }
        ));
        assertEquals(0, hashCalls.get());

        // 切换到修改后完整克隆仍应沿用原血渍层
        assertSame(originalLayer, binding.resolve(
            EquipmentSlot.FEET,
            edited.copy(),
            false,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        ));

        // 另建绑定重复原地改动后，切换到修改前的旧同构靴必须清空血渍
        secondEdited = new ItemStack(Items.LEATHER_BOOTS);
        secondLayer = secondBinding.resolve(
            EquipmentSlot.FEET,
            secondEdited,
            true,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        );
        assertNotNull(secondLayer);
        secondLayer.hit(0, 0x720000, false);
        secondEdited.getOrCreateTag().putString("custom", "enchanted");
        assertSame(secondLayer, secondBinding.resolve(
            EquipmentSlot.FEET,
            secondEdited,
            false,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        ));
        assertNull(secondBinding.resolve(
            EquipmentSlot.FEET,
            staleOriginal,
            false,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        ));
    }

    // 原地改动标签后旧栈被拆分取空，换入拆分后新栈须保留血渍而修改前副本不得串染
    @Test
    void slotBindingHandlesEmptiedStackAfterInPlaceNbtEdit() {
        BloodStainTracker.SlotBinding binding = new BloodStainTracker.SlotBinding();
        BloodStainTracker.SlotBinding secondBinding = new BloodStainTracker.SlotBinding();
        ItemStack stack;
        ItemStack stale;
        ItemStack moved;
        ItemStack secondStack;
        SoilLayer originalLayer;
        SoilLayer secondLayer;

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        stack = new ItemStack(Items.LEATHER_BOOTS);
        stale = stack.copy();
        originalLayer = binding.resolve(
            EquipmentSlot.FEET,
            stack,
            true,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        );
        assertNotNull(originalLayer);
        originalLayer.hit(0, 0x720000, false);
        stack.getOrCreateTag().putString("custom", "changed");
        moved = stack.split(1);
        assertTrue(stack.isEmpty());
        assertSame(originalLayer, binding.resolve(
            EquipmentSlot.FEET,
            moved,
            false,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        ));

        secondStack = new ItemStack(Items.LEATHER_BOOTS);
        secondLayer = secondBinding.resolve(
            EquipmentSlot.FEET,
            secondStack,
            true,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        );
        assertNotNull(secondLayer);
        secondLayer.hit(0, 0x720000, false);
        secondStack.getOrCreateTag().putString("custom", "changed");
        secondStack.split(1);
        assertTrue(secondStack.isEmpty());
        assertNull(secondBinding.resolve(
            EquipmentSlot.FEET,
            stale,
            false,
            EquipmentTracker::serverId,
            EquipmentTracker::canonicalSignature
        ));
    }

    // 血渍清空后重置独立清洗会话，避免历史未结算步距跨次残留
    @Test
    void bloodWashTravelDoesNotCarryOverAfterReset() {
        double beforeDepth;
        BloodStainTracker.PlayerBlood state = new BloodStainTracker.PlayerBlood(7L);
        MediumContact water = new MediumContact();
        ActionSettings actions = new ActionSettings();

        Arrays.fill(water.water, true);
        water.hasWater = true;

        // 染满后在水中微移不足单步清洗距离，随后经覆盖率清零
        state.setCoverage(1.0, 0x720000);
        state.wash(water, false, false, true, 0.3, 0.3, actions);
        state.setCoverage(0.0, 0x720000);
        assertFalse(BloodStainTracker.hasAnyBlood(state.blood));

        // 重染后再次水中微移不应因残留步距立即掉血渍
        state.setCoverage(1.0, 0x720000);
        beforeDepth = totalDepth(state.blood.inner);
        state.wash(water, false, false, true, 0.3, 0.3, actions);
        assertEquals(beforeDepth, totalDepth(state.blood.inner), 1e-6);

        // 经浓度清零后再次重染并微移，总深度仍不得变化
        assertTrue(state.setConcentration(0.0));
        assertFalse(BloodStainTracker.hasAnyBlood(state.blood));
        state.setCoverage(1.0, 0x720000);
        beforeDepth = totalDepth(state.blood.inner);
        state.wash(water, false, false, true, 0.3, 0.3, actions);
        assertEquals(beforeDepth, totalDepth(state.blood.inner), 1e-6);
    }

    // 累加单层脏污像素深度用于回归比较
    private static double totalDepth(SoilLayer layer) {
        double sum = 0.0;

        for (float d : layer.depth) {
            // 累计当前像素深度
            sum += d;
        }
        return sum;
    }

    // 平面边界判定必须拒绝非有限边界与非有限查询坐标
    @Test
    void containsFiniteRejectsNonFiniteBoundsAndValues() {
        assertTrue(ExtraGoreBridge.containsFinite(0.5, 0.0, 1.0));
        assertFalse(ExtraGoreBridge.containsFinite(1.5, 0.0, 1.0));
        assertFalse(ExtraGoreBridge.containsFinite(0.5, Double.NEGATIVE_INFINITY, 1.0));
        assertFalse(ExtraGoreBridge.containsFinite(0.5, 0.0, Double.POSITIVE_INFINITY));
        assertFalse(ExtraGoreBridge.containsFinite(0.5, Double.NaN, 1.0));
        assertFalse(ExtraGoreBridge.containsFinite(0.5, 0.0, Double.NaN));
        assertFalse(ExtraGoreBridge.containsFinite(Double.NaN, 0.0, 1.0));
        assertFalse(ExtraGoreBridge.containsFinite(Double.POSITIVE_INFINITY, 0.0, 1.0));
    }

    // Extra Gore 运行时停用时应立即清理已保留的远端玩家血渍引用
    @Test
    @SuppressWarnings("unchecked")
    void trackerClearsRetainedBloodWhenBridgeUnavailable() throws ReflectiveOperationException {
        UUID remoteId = UUID.randomUUID();
        BloodStainTracker tracker = new BloodStainTracker(null);
        BloodStainTracker.PlayerBlood remoteState = new BloodStainTracker.PlayerBlood(13L);
        Field playersField;
        Map<UUID, BloodStainTracker.PlayerBlood> players;

        remoteState.setCoverage(0.5, ExtraGoreBridge.Const.DEFAULT_BLOOD_RGB);
        playersField = BloodStainTracker.class.getDeclaredField("players");
        playersField.setAccessible(true);
        players = (Map<UUID, BloodStainTracker.PlayerBlood>) playersField.get(tracker);
        players.put(remoteId, remoteState);
        assertNotNull(tracker.skinBlood(remoteId));

        assertFalse(ExtraGoreBridge.isAvailable());
        tracker.tick(null);
        assertNull(tracker.skinBlood(remoteId));
        assertTrue(players.isEmpty());
    }

    // 停用桥接时应清空全部缓存且在会话更新时立即收敛本地扩展能力授权
    @Test
    @SuppressWarnings("unchecked")
    void bridgeDisableConvergesClientFeaturesImmediately() throws ReflectiveOperationException {
        boolean prevAvailable;
        boolean prevWarned;
        boolean prevPopulated;
        Object prevSim;
        Object prevGeo;
        Object prevSnapshot;
        Field availableField = ExtraGoreBridge.class.getDeclaredField("available");
        Field warnedField = ExtraGoreBridge.class.getDeclaredField("runtimeWarned");
        Field populatedField = ExtraGoreBridge.class.getDeclaredField("cachedPopulated");
        Field simField = ExtraGoreBridge.class.getDeclaredField("cachedSim");
        Field geoField = ExtraGoreBridge.class.getDeclaredField("cachedGeo");
        Field snapField = ExtraGoreBridge.class.getDeclaredField("cachedSnapshot");
        Field spriteCacheField = ExtraGoreBridge.class.getDeclaredField("SPRITE_CACHE");
        Method disableMethod = ExtraGoreBridge.class.getDeclaredMethod("disable", Throwable.class);
        Method policyMethod = ClientSessionState.class.getDeclaredMethod(
            "handleFeaturePolicy", DirtyShoeProtocol.ClientFeaturePolicy.class
        );
        Map<Integer, Object> spriteCache;
        AtomicBoolean canSend = new AtomicBoolean(true);
        ClientSessionState session;

        availableField.setAccessible(true);
        warnedField.setAccessible(true);
        populatedField.setAccessible(true);
        simField.setAccessible(true);
        geoField.setAccessible(true);
        snapField.setAccessible(true);
        spriteCacheField.setAccessible(true);
        disableMethod.setAccessible(true);
        policyMethod.setAccessible(true);
        prevAvailable = availableField.getBoolean(null);
        prevWarned = warnedField.getBoolean(null);
        prevPopulated = populatedField.getBoolean(null);
        prevSim = simField.get(null);
        prevGeo = geoField.get(null);
        prevSnapshot = snapField.get(null);
        spriteCache = (Map<Integer, Object>) spriteCacheField.get(null);

        try {
            availableField.setBoolean(null, true);
            warnedField.setBoolean(null, true);
            populatedField.setBoolean(null, true);
            simField.set(null, new Object());
            geoField.set(null, new Object());
            snapField.set(null, new Object());
            spriteCache.put(0, null);
            session = new ClientSessionState(null, new SoilState(1L), new Climate(), null) {
                // 按测试开关决定是否允许发包
                @Override
                protected boolean canSend() {
                    return canSend.get();
                }

                // 模拟发送客户端协议消息
                @Override
                public boolean send(DirtyShoeProtocol.Message message) {
                    return canSend.get();
                }

                // 测试会话无需刷新展示状态
                @Override
                protected void resetDisplay() {}

                // 测试会话忽略协议不匹配告警
                @Override
                protected void warnMismatch(int serverProtocol) {}

                // 依据桥接可用性声明血液指令特性
                @Override
                protected int declaredClientFeatures() {
                    return ExtraGoreBridge.isAvailable()
                        ? DirtyShoeProtocol.Feature.BLOOD_COMMANDS
                        : DirtyShoeProtocol.Feature.NONE;
                }
            };
            session.handleServerHello(new DirtyShoeProtocol.ServerHello(DirtyShoeProtocol.Const.PROTOCOL_VERSION));
            policyMethod.invoke(session, new DirtyShoeProtocol.ClientFeaturePolicy(DirtyShoeProtocol.Feature.BLOOD_COMMANDS, 1));
            assertTrue(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));

            disableMethod.invoke(null, new IllegalStateException("test"));
            assertFalse(ExtraGoreBridge.isAvailable());
            assertNull(simField.get(null));
            assertNull(geoField.get(null));
            assertNull(snapField.get(null));
            assertFalse(populatedField.getBoolean(null));
            assertTrue(spriteCache.isEmpty());

            // 发送受阻时也必须立刻回收本地已获授权
            canSend.set(false);
            session.sendClientFeaturesIfNeeded();
            assertFalse(session.hasAllowedFeature(DirtyShoeProtocol.Feature.BLOOD_COMMANDS));
        } finally {
            spriteCache.clear();
            availableField.setBoolean(null, prevAvailable);
            warnedField.setBoolean(null, prevWarned);
            populatedField.setBoolean(null, prevPopulated);
            simField.set(null, prevSim);
            geoField.set(null, prevGeo);
            snapField.set(null, prevSnapshot);
        }
    }

    // 缺少双参资源路径工厂时图集快照读取应回退为空而不触发链接异常停用桥接
    @Test
    void bridgePrepareTickSkipsAtlasSnapshotWhenFactoryUnsupported() throws ReflectiveOperationException {
        long prevResetGen;
        long prevTickIndex;
        boolean prevAvailable;
        boolean prevWarned;
        boolean prevAtlasSupported;
        boolean prevPopulated;
        Object prevSim;
        Object prevGeo;
        Object prevSnapshot;
        Object fakeSim = new Object();
        Object fakeGeo = new Object();
        Field availableField = ExtraGoreBridge.class.getDeclaredField("available");
        Field warnedField = ExtraGoreBridge.class.getDeclaredField("runtimeWarned");
        Field atlasField = ExtraGoreBridge.class.getDeclaredField("atlasSupported");
        Field populatedField = ExtraGoreBridge.class.getDeclaredField("cachedPopulated");
        Field resetGenField = ExtraGoreBridge.class.getDeclaredField("cachedResetGen");
        Field tickIndexField = ExtraGoreBridge.class.getDeclaredField("cachedTickIndex");
        Field simField = ExtraGoreBridge.class.getDeclaredField("cachedSim");
        Field geoField = ExtraGoreBridge.class.getDeclaredField("cachedGeo");
        Field snapField = ExtraGoreBridge.class.getDeclaredField("cachedSnapshot");
        Field mhSimField = ExtraGoreBridge.class.getDeclaredField("mhSimulation");
        Field mhSizeField = ExtraGoreBridge.class.getDeclaredField("mhSize");
        Field mhResetField = ExtraGoreBridge.class.getDeclaredField("mhResetGeneration");
        Field mhTickField = ExtraGoreBridge.class.getDeclaredField("mhTickIndex");
        Field mhGeoField = ExtraGoreBridge.class.getDeclaredField("mhSurfaceGeometry");
        Field mhTexSnapField = ExtraGoreBridge.class.getDeclaredField("mhTexSnapshot");
        Field mhSettledField = ExtraGoreBridge.class.getDeclaredField("mhSettled");
        MethodHandle prevMhSim;
        MethodHandle prevMhSize;
        MethodHandle prevMhReset;
        MethodHandle prevMhTick;
        MethodHandle prevMhGeo;
        MethodHandle prevMhTexSnap;
        MethodHandle prevMhSettled;

        for (Field field : List.of(
            availableField, warnedField, atlasField, populatedField, resetGenField, tickIndexField,
            simField, geoField, snapField, mhSimField, mhSizeField, mhResetField,
            mhTickField, mhGeoField, mhTexSnapField, mhSettledField
        )) {
            field.setAccessible(true);
        }
        prevAvailable = availableField.getBoolean(null);
        prevWarned = warnedField.getBoolean(null);
        prevAtlasSupported = atlasField.getBoolean(null);
        prevPopulated = populatedField.getBoolean(null);
        prevResetGen = resetGenField.getLong(null);
        prevTickIndex = tickIndexField.getLong(null);
        prevSim = simField.get(null);
        prevGeo = geoField.get(null);
        prevSnapshot = snapField.get(null);
        prevMhSim = (MethodHandle) mhSimField.get(null);
        prevMhSize = (MethodHandle) mhSizeField.get(null);
        prevMhReset = (MethodHandle) mhResetField.get(null);
        prevMhTick = (MethodHandle) mhTickField.get(null);
        prevMhGeo = (MethodHandle) mhGeoField.get(null);
        prevMhTexSnap = (MethodHandle) mhTexSnapField.get(null);
        prevMhSettled = (MethodHandle) mhSettledField.get(null);

        try {
            availableField.setBoolean(null, true);
            warnedField.setBoolean(null, true);
            atlasField.setBoolean(null, false);
            populatedField.setBoolean(null, false);
            resetGenField.setLong(null, Long.MIN_VALUE);
            tickIndexField.setLong(null, Long.MIN_VALUE);
            mhSimField.set(null, MethodHandles.constant(Object.class, fakeSim));
            mhSizeField.set(null, MethodHandles.dropArguments(MethodHandles.constant(int.class, 1), 0, Object.class));
            mhResetField.set(null, MethodHandles.dropArguments(MethodHandles.constant(long.class, 1L), 0, Object.class));
            mhTickField.set(null, MethodHandles.dropArguments(MethodHandles.constant(long.class, 1L), 0, Object.class));
            mhGeoField.set(null, MethodHandles.dropArguments(MethodHandles.constant(Object.class, fakeGeo), 0, Object.class));
            mhTexSnapField.set(null, MethodHandles.throwException(Object.class, NoSuchMethodError.class)
                .bindTo(new NoSuchMethodError("ResourceLocation.fromNamespaceAndPath"))
                .asType(MethodType.methodType(Object.class)));
            mhSettledField.set(null, MethodHandles.dropArguments(
                MethodHandles.constant(boolean.class, false), 0, Object.class, int.class
            ));

            assertFalse(ExtraGoreBridge.prepareTick());
            assertTrue(ExtraGoreBridge.isAvailable());
            assertNull(snapField.get(null));
            assertFalse(atlasField.getBoolean(null));

            // 探测通过后运行期才触发链接错误时仍须降级图集读取并保留桥接可用性
            tickIndexField.setLong(null, Long.MIN_VALUE);
            atlasField.setBoolean(null, true);
            assertFalse(ExtraGoreBridge.prepareTick());
            assertTrue(ExtraGoreBridge.isAvailable());
            assertNull(snapField.get(null));
            assertFalse(atlasField.getBoolean(null));
        } finally {
            availableField.setBoolean(null, prevAvailable);
            warnedField.setBoolean(null, prevWarned);
            atlasField.setBoolean(null, prevAtlasSupported);
            populatedField.setBoolean(null, prevPopulated);
            resetGenField.setLong(null, prevResetGen);
            tickIndexField.setLong(null, prevTickIndex);
            simField.set(null, prevSim);
            geoField.set(null, prevGeo);
            snapField.set(null, prevSnapshot);
            mhSimField.set(null, prevMhSim);
            mhSizeField.set(null, prevMhSize);
            mhResetField.set(null, prevMhReset);
            mhTickField.set(null, prevMhTick);
            mhGeoField.set(null, prevMhGeo);
            mhTexSnapField.set(null, prevMhTexSnap);
            mhSettledField.set(null, prevMhSettled);
        }
    }

    // 引擎为空时 retainPlayers 与 clear 仍须安全移除血渍玩家并清空全部追踪集合
    @Test
    @SuppressWarnings("unchecked")
    void bloodStainTrackerRetainPlayersHandlesNullEngineSafely() throws ReflectiveOperationException {
        UUID keptId = UUID.randomUUID();
        UUID removedId = UUID.randomUUID();
        BloodStainTracker tracker = new BloodStainTracker(null);
        BloodStainTracker.PlayerBlood kept = new BloodStainTracker.PlayerBlood(11L);
        BloodStainTracker.PlayerBlood removed = new BloodStainTracker.PlayerBlood(17L);
        Field playersField = BloodStainTracker.class.getDeclaredField("players");
        Field presentField = BloodStainTracker.class.getDeclaredField("present");
        Field pendingField = BloodStainTracker.class.getDeclaredField("pendingStep");
        Field dimField = BloodStainTracker.class.getDeclaredField("previousDimension");
        Method retainMethod = BloodStainTracker.class.getDeclaredMethod("retainPlayers", Set.class);
        Map<UUID, BloodStainTracker.PlayerBlood> players;
        Set<UUID> present;
        List<Object> pending;

        playersField.setAccessible(true);
        presentField.setAccessible(true);
        pendingField.setAccessible(true);
        dimField.setAccessible(true);
        retainMethod.setAccessible(true);
        kept.setCoverage(0.5, ExtraGoreBridge.Const.DEFAULT_BLOOD_RGB);
        removed.setCoverage(0.5, ExtraGoreBridge.Const.DEFAULT_BLOOD_RGB);
        players = (Map<UUID, BloodStainTracker.PlayerBlood>) playersField.get(tracker);
        present = (Set<UUID>) presentField.get(tracker);
        pending = (List<Object>) pendingField.get(tracker);
        players.put(keptId, kept);
        players.put(removedId, removed);
        present.add(keptId);
        present.add(removedId);
        pending.add(null);
        dimField.set(tracker, "overworld");

        retainMethod.invoke(tracker, Set.of(keptId));
        assertTrue(players.containsKey(keptId));
        assertFalse(players.containsKey(removedId));
        assertNotNull(tracker.skinBlood(keptId));
        assertNull(tracker.skinBlood(removedId));

        tracker.clear();
        assertTrue(players.isEmpty());
        assertTrue(present.isEmpty());
        assertTrue(pending.isEmpty());
        assertNull(dimField.get(tracker));
    }

    // 校验兼容桥声明独立魔法粒子过滤句柄且子步插值距离为正
    @Test
    void bridgeBindsIndependentMagicHandle() throws NoSuchFieldException {
        Field magicField = ExtraGoreBridge.class.getDeclaredField("mhMagic");

        assertEquals(MethodHandle.class, magicField.getType());
        assertTrue(Modifier.isStatic(magicField.getModifiers()));
        assertTrue(BloodStainTracker.Const.SUBSTEP_DISTANCE > 0.0);
    }
}
