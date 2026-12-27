package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.DirtyShoeClient;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.Connection;
import net.minecraft.network.chat.Component;

// Fabric 26.x 客户端的通道上行与单边指令适配
public final class DirtyShoeSession extends ClientSession {
    // 绑定本次 PLAY 使用的引擎和本地目录
    public DirtyShoeSession(DirtyShoeEngine engine) {
        super(engine, FabricLoader.getInstance().getGameDir(), DirtyShoeClient.LOG);
    }

    // 在编码前确认服务端已声明上行通道
    @Override
    protected boolean canSend() {
        return ClientPlayNetworking.canSend(DirtyShoePayload.TYPE);
    }

    // 提交已编码的上行消息
    @Override
    protected boolean sendBytes(Connection connection, byte[] bytes) {
        ClientPlayNetworking.send(new DirtyShoePayload(bytes));
        return true;
    }

    // 使用原版系统消息通道保留聊天组件的交互样式
    static void showChat(LocalPlayer player, Component message) {
        player.sendSystemMessage(message);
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
