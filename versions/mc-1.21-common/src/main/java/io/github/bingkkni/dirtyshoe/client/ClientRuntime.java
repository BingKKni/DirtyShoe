package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// 1.21 共享客户端运行时生命周期管理器，统一处理代理切子服重置与双模指令让位
public final class ClientRuntime {
    public static final Logger LOG = LoggerFactory.getLogger("DirtyShoe");
    private static ClientPlatform platform;
    private static DirtyShoeEngine engine;
    private static GroundRules rules;
    private static Connection sessionConnection;

    private ClientRuntime() {}

    // 绑定平台实现并加载地表沾灰配置规则
    public static void init(ClientPlatform clientPlatform) {
        platform = clientPlatform;
        rules = GroundRules.load(clientPlatform.configDir());
    }

    // 获取当前绑定的客户端平台实现
    public static ClientPlatform platform() {
        return platform;
    }

    // 获取当前活跃的物理模拟引擎实例，未进世界时返回 null
    public static DirtyShoeEngine engine() {
        return engine;
    }

    // 判断当前是否应启用客户端单边指令（单人内置服、权威同步与版本降级时让位给服务端原生指令树）
    public static boolean shouldUseClientCommands() {
        Minecraft mc = Minecraft.getInstance();

        if (mc.getSingleplayerServer() != null) return false;
        return engine == null || (!engine.session.serverSynced && !engine.session.protocolMismatch);
    }

    // 死亡重生后在渲染主线程清空本地皮肤脏污与气候状态并重置位移参考点
    public static void onRespawnAfterDeath() {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread()) {
            client.execute(ClientRuntime::onRespawnAfterDeath);
            return;
        }
        if (engine != null) {
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.teleport();
        }
    }

    // 懒加载创建客户端模拟引擎
    private static DirtyShoeEngine ensureEngine() {
        if (engine == null) engine = new DirtyShoeEngine(rules, platform);
        return engine;
    }

    // 在客户端主线程安全销毁当前模拟引擎与动态贴图资源
    public static void reset(String reason) {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread()) {
            client.execute(() -> reset(reason));
            return;
        }
        if (engine != null) {
            LOG.info("Clearing DirtyShoe state: {}", reason);
            engine.close();
            engine = null;
        }
    }

    // 收到服务端协议包时按底层连接切换或复用会话并交由会话层解码处理
    public static void onPayloadReceived(byte[] data) {
        Connection connection;
        var handler = Minecraft.getInstance().getConnection();

        if (handler == null) return;
        connection = handler.getConnection();
        if (sessionConnection != connection) {
            reset("new payload connection");
            sessionConnection = connection;
        }
        ensureEngine().session.receive(data);
    }

    // 进入 PLAY 阶段时完整重置状态并主动敲门，修复代理服同连接切子服串号问题
    public static void onJoin(Connection connection) {
        if (rules != null) rules.invalidateCache();
        if (sessionConnection != connection) {
            reset("new network connection");
            sessionConnection = connection;
            ensureEngine().session.onPlayEnter();
        } else if (engine != null) {
            LOG.info("Resetting DirtyShoe session across PLAY re-entry on the same connection");
            engine.resetForServerSwitch();
        } else {
            ensureEngine().session.onPlayEnter();
        }
    }

    // 仅当底层网络连接真正断开时才清理会话，避免代理服重配置间隙误释放
    public static void onDisconnect(Connection connection) {
        if (connection == sessionConnection && !connection.isConnected()) {
            reset("network disconnected");
            sessionConnection = null;
        }
    }

    // 配置阶段断开时检查当前绑定的网络连接是否已关闭
    public static void onDisconnectedSession() {
        if (sessionConnection != null) onDisconnect(sessionConnection);
    }

    // 每客户端 tick 检测连接存活并驱动引擎更新
    public static void onClientTick(Minecraft client) {
        if (sessionConnection != null) onDisconnect(sessionConnection);
        else if (engine != null && client.getConnection() == null) reset("no active session");
        // 代理重配置间隙可能短时残留旧玩家引用，必须确认连接仍处于活跃状态
        if (client.getConnection() == null
                || !client.getConnection().getConnection().isConnected()
                || client.player == null
                || client.level == null) {
            return;
        }
        ensureEngine().tick(client);
    }
}
