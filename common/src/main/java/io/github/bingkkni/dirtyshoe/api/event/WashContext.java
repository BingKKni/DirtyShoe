package io.github.bingkkni.dirtyshoe.api.event;

import java.util.UUID;

// 清洗前拦截钩子接收的只读介质与玩家装备上下文
public record WashContext(
    UUID playerId,
    String dimensionKey,
    String worldKey,
    int medium,
    boolean hasBoots,
    boolean hasLeggings,
    boolean armorCheck,
    boolean swimming,
    double baseFraction
) {
    // 清洗介质编号常量
    public static final class Medium {
        public static final int WATER_WALK = 1; // 清水浅涉行走
        public static final int WATER_SWIM = 2; // 清水游泳
        public static final int CAULDRON = 3; // 装水炼药锅
        public static final int LAVA = 4; // 岩浆
        public static final int FIRE = 5; // 火焰与营火
        public static final int SNOW = 6; // 积雪
        public static final int POWDER_SNOW = 7; // 细雪

        private Medium() {}
    }

    // 判断当前清洗介质是否属于清水类
    public boolean isCleanWater() {
        return medium == Medium.WATER_WALK || medium == Medium.WATER_SWIM || medium == Medium.CAULDRON;
    }

    // 判断玩家当前是否穿戴了靴子或护腿中的任意一件
    public boolean hasLegArmor() {
        return hasBoots || hasLeggings;
    }
}
