package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.client.compat.extragore.BloodCommands;
import io.github.bingkkni.dirtyshoe.client.compat.extragore.ExtraGoreBridge;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.network.DirtyShoeNetwork;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

// Forge 客户端的裸字节上行与单边指令适配
public final class DirtyShoeSession extends ClientSession {
    private long lastSkinGeneration = -1L;
    private boolean lastLeftOuter;
    private boolean lastRightOuter;

    // 绑定本次 PLAY 使用的引擎和本地目录
    public DirtyShoeSession(DirtyShoeEngine engine) {
        super(engine, Minecraft.getInstance().gameDirectory.toPath(), DirtyShoeClient.LOG);
    }

    // 代理可能没有 Forge 协商表，不能据此阻断主动敲门
    @Override
    protected boolean canSend() {
        return true;
    }

    // 裸字节通道在投递时校验连接和传输版本
    @Override
    protected boolean sendBytes(Connection connection, byte[] bytes) {
        return DirtyShoeNetwork.sendToServer(connection, bytes);
    }

    // 仅在皮肤重新采样或裤腿开关变化时构造遮罩，发送失败继续重试
    public void maybeSendSkinMask() {
        long generation = engine.textures.skinGeneration();

        if (lastSkinGeneration == generation && lastLeftOuter == engine.soil.leftOuter && lastRightOuter == engine.soil.rightOuter) return;
        if (!sendSkinMaskIfChanged()) return;
        lastSkinGeneration = generation;
        lastLeftOuter = engine.soil.leftOuter;
        lastRightOuter = engine.soil.rightOuter;
    }

    // 异版通道无法交换裸帧，加入时按明确的通道版本暂停同步和单边模拟
    @Override
    void checkTransport(Connection connection) {
        DirtyShoeNetwork.mismatchedTransport(connection).ifPresent(this::protocolMismatch);
    }

    // 仅在加载兼容版 Extra Gore 时向服务端声明血渍指令扩展能力
    @Override
    protected int declaredClientFeatures() {
        return ExtraGoreBridge.isAvailable()
            ? DirtyShoeProtocol.Feature.BLOOD_COMMANDS
            : DirtyShoeProtocol.Feature.NONE;
    }

    // 服务端授权能力变更或会话重置时刷新动态血渍指令状态
    @Override
    protected void onFeaturePolicyChanged(int allowedFlags, int revision) {
        BloodCommands.onPolicyChanged();
    }

    // 清除显示缓存时同步作废已上报的遮罩代际
    @Override
    protected void resetDisplay() {
        super.resetDisplay();
        lastSkinGeneration = -1L;
    }

    // 将系统消息发送到聊天栏而非快捷栏上方
    static void showChat(LocalPlayer player, Component message) {
        player.displayClientMessage(message, false);
    }

    // 使用本代际的连接状态决定指令归属
    static boolean localCommands() {
        return DirtyShoeClient.shouldUseClientCommands();
    }

    // 查找当前连接绑定的引擎
    static DirtyShoeEngine currentEngine() {
        return DirtyShoeClient.engine();
    }
}
