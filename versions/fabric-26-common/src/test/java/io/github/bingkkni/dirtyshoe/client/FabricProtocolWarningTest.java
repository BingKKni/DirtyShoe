package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import org.junit.jupiter.api.Test;

// Fabric 的 1.21.x 和 26.x 测试类路径可独立初始化两组原版聊天事件
final class FabricProtocolWarningTest {
    // 悬浮事件的编解码器可能触发物品注册表初始化，不能依赖其他测试的执行顺序
    @Test
    void olderClientHasOnlyOneInteractiveSibling() {
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        ProtocolWarningTest.assertOlderClient();
    }
}
