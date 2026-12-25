package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.LegPixel;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;
import java.util.List;

// 协调客户端各介质接触会话，每帧只取得一次活跃图层
final class ContactPhysics {
    // 无接触占位与各介质的清洗速率，无需提前加载群系注册表
    static final class Const {
        static final int DEFAULT_WATER_COLOR = 0x617b64; // 默认浑水染色基准色
        private static final double LAVA_WASH = 0.30; // 岩浆清洗比例
        private static final double WATER_WASH = 0.05; // 涉水清洗比例
        private static final double SWIM_WASH = 0.01; // 游泳清洗比例
        private static final double SNOW_WASH = 0.02; // 积雪清洗比例
        private static final double POWDER_WASH = 0.05; // 细雪清洗比例

        private static final double STAIN_UNIT = 0.5; // 浑水浸染的时间与距离换算基准
        private static final double IDLE_STAIN = 0.008; // 浸泡时的沉积速率
        private static final double SWIM_STAIN = 0.006; // 游泳时的沉积速率
        private static final double WALK_STAIN = 0.004; // 涉水行走时的沉积速率
        private static final double IDLE_CAP = 0.5; // 浸泡可扩散的覆盖上限
        private static final double MOVING_CAP = 0.8; // 移动可扩散的覆盖上限
        static final FluidContact EMPTY = new FluidContact(); // 未接触介质时共享的只读占位

        private Const() {}
    }

    private final SoilState soil;
    private final Climate climate;
    private final boolean[] clean = new boolean[LegPixel.Const.COUNT];
    private SoilState.WashSession water;
    private SoilState.WashSession lava;
    private SoilState.WashSession snow;
    private SoilState.WashSession powder;

    // 绑定当前玩家的物理状态，采样结果由每帧独立传入
    ContactPhysics(SoilState soil, Climate climate) {
        this.soil = soil;
        this.climate = climate;
    }

    // 传送、切换护甲开关或断开接触时释放全部基准
    void resetWashSessions() {
        water = lava = snow = powder = null;
    }

    // 按实际接触介质分配步距，静止时仅更新基准
    void tick(FluidContact contact, boolean spectator, boolean swimming, boolean canMove, double horizontal, double distance) {
        double walked = swimming ? distance : horizontal;
        double modifier;
        boolean anyClean = false;
        List<SoilLayer> layers;

        if (spectator || contact == Const.EMPTY) {
            resetWashSessions();
            return;
        }
        layers = soil.layers();
        if (contact.hasWater && !contact.hasLava) {
            // 浑水只参与浸染，不能同时清洗同一像素
            for (int i = 0; i < clean.length; i++) {
                clean[i] = contact.water[i] && !contact.dirty[i];
                anyClean |= clean[i];
            }
        }
        lava = wash(lava, layers, contact.hasLava, contact.lava, distance, Const.LAVA_WASH);
        water = wash(water, layers, anyClean, clean, walked, swimming ? Const.SWIM_WASH : Const.WATER_WASH);
        snow = wash(snow, layers, contact.hasSnow, contact.snow, distance, Const.SNOW_WASH);
        powder = wash(powder, layers, contact.hasPowderSnow, contact.powderSnow, distance, Const.POWDER_WASH);
        if (!contact.hasDirty) return;
        modifier = climate.stainMultiplier();
        // 静止浸泡与主动移动分别累积浑水沉积预算
        soil.stain(contact.dirty, Const.IDLE_STAIN * DirtyShoeEngine.Const.TICK_SECONDS / Const.STAIN_UNIT * modifier,
            Const.IDLE_CAP, contact.waterColor);
        if (canMove && walked > DirtyShoeEngine.Const.MOVE_EPSILON) {
            // 游泳按三维距离计量，浅水行走只取水平距离
            soil.stain(contact.dirty, (swimming ? Const.SWIM_STAIN : Const.WALK_STAIN) * walked / Const.STAIN_UNIT * modifier,
                Const.MOVING_CAP, contact.waterColor);
        }
    }

    // 有效移动由清洗方法内部观察接触区域，避免重复扫描
    private static SoilState.WashSession wash(SoilState.WashSession session, List<SoilLayer> layers,
                                               boolean active, boolean[] mask, double distance, double fraction) {
        if (!active) return null;
        if (session == null) session = new SoilState.WashSession(System.nanoTime());
        if (distance > DirtyShoeEngine.Const.MOVE_EPSILON) session.wash(layers, mask, distance, fraction);
        else session.observe(layers, mask);
        return session;
    }
}
