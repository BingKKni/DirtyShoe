package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig.ActionSettings;
import io.github.bingkkni.dirtyshoe.core.physics.Climate;
import io.github.bingkkni.dirtyshoe.core.physics.MediumContact;
import io.github.bingkkni.dirtyshoe.core.physics.PlayerSimulation;
import io.github.bingkkni.dirtyshoe.core.physics.SoilState;

// 客户端介质接触物理桥接器，直接委托双端共用的 PlayerSimulation 结算
final class ContactPhysics {
    private final PlayerSimulation simulation;

    // 绑定玩家脏污状态与气候状态机
    ContactPhysics(SoilState soil, Climate climate) {
        this.simulation = new PlayerSimulation(soil, climate, System.nanoTime());
    }

    // 传送、切换护甲开关或断开接触时重置清洗会话基准
    void resetWashSessions() {
        simulation.resetWashSessions();
    }

    // 按当前接触介质委托共享步进器执行清洗与浑水沉积
    void tick(MediumContact contact, boolean spectator, boolean swimming, boolean canMove, double horizontal, double distance, ActionSettings actions) {
        simulation.tickContacts(contact, spectator, swimming, canMove, horizontal, distance, 1.0,
            actions, 1.0, PlayerSimulation.WashPolicy.Const.DEFAULT);
    }
}
