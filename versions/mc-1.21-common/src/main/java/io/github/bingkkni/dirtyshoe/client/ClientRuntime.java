package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// 1.21 共享客户端运行时，适配平台事件和指令让位
public final class ClientRuntime {
    public static final Logger LOG = LoggerFactory.getLogger("DirtyShoe"); // 客户端日志
    private static ClientPlatform platform;
    private static GroundRules rules;
    private static final PlaySessions SESSIONS = new PlaySessions(() -> new DirtyShoeEngine(rules, platform), LOG); // 跨加载器共用的会话边界

    private ClientRuntime() {}

    // 绑定平台实现并加载地表沾灰配置规则
    public static void init(ClientPlatform clientPlatform) {
        platform = clientPlatform;
        rules = new GroundRules(clientPlatform.configDir(), LOG);
    }

    // 客户端收到新标签后在主线程丢弃旧倍率
    public static void onTagsLoaded() {
        Minecraft.getInstance().execute(rules::invalidateCache);
    }

    // 获取当前绑定的客户端平台实现
    public static ClientPlatform platform() {
        return platform;
    }

    // 主菜单尚未创建会话时仍可编辑本地规则
    public static GroundRules configRules() {
        return rules;
    }

    // 获取当前游戏会话的引擎
    public static DirtyShoeEngine engine() {
        return SESSIONS.engine();
    }

    // 单人内置服、权威同步与版本降级时让位给服务端原生指令树
    public static boolean shouldUseClientCommands() {
        return Minecraft.getInstance().getSingleplayerServer() == null && (engine() == null || !engine().session.isServerHandled());
    }

    // 死亡重生后仅清空单边模式的皮肤脏污和气候
    public static void onRespawnAfterDeath() {
        SESSIONS.respawn();
    }

    // 在客户端主线程安全销毁当前模拟引擎与动态贴图资源
    public static void reset(String reason) {
        SESSIONS.reset(reason);
    }

    // 使用实际收包连接判断消息归属
    public static void onPayloadReceived(Connection connection, byte[] data) {
        SESSIONS.receive(connection, data);
    }

    // 进入 PLAY 时按本次监听器协商握手
    public static void onJoin(Connection connection) {
        SESSIONS.join(connection);
    }

    // 仅在底层连接真正断开时清理会话
    public static void onDisconnect(Connection connection) {
        SESSIONS.disconnected(connection);
    }

    // 配置阶段断开时检查当前绑定的网络连接是否已关闭
    public static void onDisconnectedSession() {
        SESSIONS.disconnected(null);
    }

    // 仅驱动已加入世界的活动会话
    public static void onClientTick(Minecraft client) {
        SESSIONS.tick(client);
    }
}
