package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import java.nio.file.Path;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.server.level.ServerPlayer;

// Fabric 1.21 服务端平台桥接实现
public final class FabricServerPlatform implements ServerPlatform {
    public static final FabricServerPlatform INSTANCE = new FabricServerPlatform(); // 单例平台适配器

    private FabricServerPlatform() {}

    // 返回 Fabric 加载器提供的配置目录路径
    @Override
    public Path configDir() {
        return FabricLoader.getInstance().getConfigDir();
    }

    // Fabric 核心无统一 FakePlayer 基类，交由 DirtyShoeServer 通用连接和类名校验兜底
    @Override
    public boolean isFakePlayer(ServerPlayer player) {
        return false;
    }

    // Fabric 1.21 无内置服务端权限节点系统，外部权限统一由 PermissionBridge 反射查询
    @Override
    public Boolean checkPlatformPermission(ServerPlayer player, DirtyPermission permission) {
        return null;
    }

    // 检查客户端是否声明支持 DirtyShoe 网络通道
    @Override
    public boolean canSend(ServerPlayer player) {
        return ServerPlayNetworking.canSend(player, DirtyShoePayload.TYPE);
    }

    // 通过 Fabric ServerPlayNetworking 发送编码后的协议字节包
    @Override
    public void sendToPlayer(ServerPlayer player, byte[] payload) {
        ServerPlayNetworking.send(player, new DirtyShoePayload(payload));
    }

    // Fabric 加入事件早于玩家列表索引完成，启用延迟到 tick 握手
    @Override
    public boolean deferJoinUntilTick() {
        return true;
    }
}
