package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.SharedConstants;
import org.junit.jupiter.api.Test;

// Forge 1.20.1 的原版聊天事件不依赖完整注册表
final class ForgeProtocolWarningTest {
    // 使用游戏实际检测到的本机版本验证下载链接
    @Test
    void olderClientHasOnlyOneInteractiveSibling() {
        SharedConstants.tryDetectVersion();
        ProtocolWarningTest.assertOlderClient();
    }
}
