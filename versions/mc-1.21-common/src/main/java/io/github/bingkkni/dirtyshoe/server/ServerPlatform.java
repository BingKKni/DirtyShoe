package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyPermission;
import java.nio.file.Path;
import net.minecraft.server.level.ServerPlayer;

// 1.21 各加载器服务端差异抽象接口（隔离配置目录、假人识别、权限 API 与发包通道差异）
public interface ServerPlatform {
    // 返回加载器提供的服务端配置目录路径
    Path configDir();

    // 判断服务端玩家实体是否为加载器定义的假人或无效连接
    boolean isFakePlayer(ServerPlayer player);

    // 查询加载器原生权限系统裁决结果，不支持时返回 null
    Boolean checkPlatformPermission(ServerPlayer player, DirtyPermission permission);

    // 检查目标玩家当前网络连接是否已注册 DirtyShoe 通道
    boolean canSend(ServerPlayer player);

    // 将编码后的协议字节发送给目标玩家
    void sendToPlayer(ServerPlayer player, byte[] payload);

    // 指示是否需将玩家加入握手推迟到服务器 tick 执行（避免加入事件早于玩家列表索引完成）
    boolean deferJoinUntilTick();
}
