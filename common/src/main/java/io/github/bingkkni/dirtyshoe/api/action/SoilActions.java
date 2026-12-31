package io.github.bingkkni.dirtyshoe.api.action;

import java.util.UUID;

// 服务端权威污渍、护甲开关与手动气候效果主动操作接口
public interface SoilActions {
    // 护甲槽位编号常量
    final class SlotKind {
        public static final int BOOTS = 0; // 脚部靴子槽位
        public static final int LEGGINGS = 1; // 腿部护腿槽位

        private SlotKind() {}
    }

    // 玩家护甲检测覆写模式常量
    final class ArmorOverride {
        public static final int FOLLOW = 0; // 跟随服务端全局配置
        public static final int ENABLE = 1; // 强制启用护甲检测
        public static final int DISABLE = 2; // 强制禁用护甲检测

        private ArmorOverride() {}
    }

    // 设置目标玩家当前有效图层的覆盖率比例
    ActionResult setCoverage(UUID playerId, double ratio);

    // 调整目标玩家当前既有污渍的平均浓度比例
    ActionResult setConcentration(UUID playerId, double ratio);

    // 清空目标玩家皮肤内外层污渍与累计沾染预算
    ActionResult clearSkin(UUID playerId);

    // 清空目标玩家当前穿戴的靴子与护腿污渍
    ActionResult clearArmor(UUID playerId);

    // 清空目标玩家指定护甲槽位的污渍
    ActionResult clearSlot(UUID playerId, int slotKind);

    // 同时清空目标玩家的皮肤与当前穿戴护甲污渍
    ActionResult clearAll(UUID playerId);

    // 在目标玩家指定图层施加服务端权威彩色污渍
    ActionResult applyStain(UUID playerId, StainSpec spec);

    // 设置目标玩家的手动潮湿效果与隐藏粒子选项
    ActionResult setWetEffect(UUID playerId, int level, double seconds, boolean hideParticles);

    // 清除目标玩家的手动潮湿效果
    ActionResult clearWetEffect(UUID playerId);

    // 设置目标玩家的手动干燥效果与隐藏粒子选项
    ActionResult setDryEffect(UUID playerId, int level, double seconds, boolean hideParticles);

    // 清除目标玩家的手动干燥效果
    ActionResult clearDryEffect(UUID playerId);

    // 设置目标玩家的护甲检测覆写模式
    ActionResult setArmorOverride(UUID playerId, int override);
}
