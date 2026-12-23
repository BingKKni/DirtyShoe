package io.github.bingkkni.dirtyshoe.core.protocol;

import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;

// 客户端上报去重指纹，用于判断自上次发包以来状态是否发生实质变化
public record SyncFingerprint(
    long innerVersion,
    long outerVersion,
    boolean armorCheck,
    long contacts,
    double dustBudget,
    double stain0,
    double stain1,
    String bootsId,
    long bootsVersion,
    String leggingsId,
    long leggingsVersion,
    Climate.Snapshot normalizedClimate
) {
    // 捕获当前脏污版本号、护甲版本号与归一化气候快照；完全干燥静置时折叠递增计时器以避免无意义定时发包
    public static SyncFingerprint capture(
        SoilState soil,
        Climate.Snapshot climate,
        String bootsId,
        SoilLayer bootsSoil,
        String leggingsId,
        SoilLayer leggingsSoil
    ) {
        boolean idle;
        Climate.Snapshot normalized;

        idle = climate.waterAge() >= Climate.Const.WATER_DECAY_SECONDS
            && climate.rainBonus() == 0.0
            && climate.snowBonus() == 0.0
            && climate.lavaProtection() == 0.0
            && !climate.wasWater()
            && !climate.wasLava()
            && !climate.wasRain()
            && !climate.wasSnow();
        normalized = idle
            ? new Climate.Snapshot(
                Climate.Const.WATER_DECAY_SECONDS, 0.0, 0.0, 0.0, 0.0, Climate.Const.MOVING_ACTIVITY,
                false, false, false, false,
                climate.automaticWet(), climate.automaticDry(), climate.wet(), climate.dry(),
                climate.wetManualLevel(), climate.wetManualRemaining(),
                climate.dryManualLevel(), climate.dryManualRemaining()
            )
            : climate;
        return new SyncFingerprint(
            soil.inner.version,
            soil.outer.version,
            soil.armorCheck,
            soil.contacts(),
            soil.dustBudget(),
            soil.stainBudget(SoilState.Const.CHANNEL_LOW),
            soil.stainBudget(SoilState.Const.CHANNEL_HIGH),
            bootsId,
            bootsSoil == null ? -1L : bootsSoil.version,
            leggingsId,
            leggingsSoil == null ? -1L : leggingsSoil.version,
            normalized
        );
    }
}
