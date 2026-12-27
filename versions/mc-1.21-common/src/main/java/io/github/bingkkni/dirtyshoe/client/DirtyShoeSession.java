package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

// 1.21 客户端的平台上行与单边指令适配
public final class DirtyShoeSession extends ClientSession {
    private final ClientPlatform platform;

    // 绑定本次 PLAY 使用的引擎和平台通道
    public DirtyShoeSession(DirtyShoeEngine engine, ClientPlatform platform) {
        super(engine, platform.gameDir(), ClientRuntime.LOG);
        this.platform = platform;
    }

    // 在编码前确认服务端已声明上行通道
    @Override
    protected boolean canSend() {
        return platform.canSendToServer();
    }

    // 使用当前平台投递上行消息
    @Override
    protected boolean sendBytes(Connection connection, byte[] bytes) {
        platform.sendToServer(bytes);
        return true;
    }

    // 将系统消息发送到聊天栏而非快捷栏上方
    static void showChat(LocalPlayer player, Component message) {
        player.displayClientMessage(message, false);
    }

    // 使用本代际的连接状态决定指令归属
    static boolean localCommands() {
        return ClientRuntime.shouldUseClientCommands();
    }

    // 查找当前连接绑定的引擎
    static DirtyShoeEngine currentEngine() {
        return ClientRuntime.engine();
    }
}
