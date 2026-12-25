package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.client.DirtyCommands;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.GroundRules;
import io.github.bingkkni.dirtyshoe.client.render.DustRenderTypes;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Fabric 26.x 客户端入口与会话生命周期管理器，跨代理服 PLAY 重配置保持状态连续
public final class DirtyShoeClient implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("DirtyShoe"); // 客户端日志
    private static DirtyShoeEngine engine;
    private static GroundRules rules;
    private static Connection sessionConnection;

    // 获取当前活跃的客户端物理模拟引擎，未进入世界时返回 null
    public static DirtyShoeEngine engine() {
        return engine;
    }

    // 断线前立即触发状态冲刷与落盘
    public static void beforeDisconnect() {
        if (engine != null) engine.session.beforeDisconnect();
    }

    // 尝试将原版断线流程挂载到断线确认屏障以等待服务端回执
    public static boolean deferDisconnect(Runnable close) {
        return engine != null && engine.session.deferDisconnect(close);
    }

    // 懒加载创建客户端模拟引擎实例
    private static DirtyShoeEngine ensureEngine() {
        if (engine == null) engine = new DirtyShoeEngine(rules);
        return engine;
    }

    // 死亡重生后在渲染主线程清空皮肤脏污与气候状态，保留穿戴外护甲记录
    public static void onRespawnAfterDeath() {
        Minecraft client = Minecraft.getInstance();

        if (!client.isSameThread()) {
            client.execute(DirtyShoeClient::onRespawnAfterDeath);
            return;
        }
        if (engine != null) {
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.teleport();
        }
    }

    // 在渲染主线程安全关闭并清空当前模拟引擎与显存贴图缓存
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

    // 仅当底层网络连接确实关闭时才重置会话，兼容代理服退出 PLAY 进入重配置阶段
    private static void disconnected(Connection connection) {
        if (connection == sessionConnection && !connection.isConnected()) {
            reset("network disconnected");
            sessionConnection = null;
        }
    }

    // 初始化渲染管线、地面规则配置、客户端命令与连接/tick 生命周期监听
    @Override
    public void onInitializeClient() {
        DustRenderTypes.init();
        rules = GroundRules.load();
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) -> dispatcher.register(DirtyCommands.buildCommandTree()));
        ClientPlayNetworking.registerGlobalReceiver(DirtyShoePayload.TYPE, (payload, context) -> {
            var handler = context.client().getConnection();
            Connection connection;

            if (handler == null) return;
            connection = handler.getConnection();
            if (sessionConnection != connection) {
                reset("new payload connection");
                sessionConnection = connection;
            }
            ensureEngine().session.receive(payload.data());
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> reset("client stopping"));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            Connection connection = handler.getConnection();
            if (rules != null) rules.invalidateCache();
            // 同一底层连接再次进入 PLAY 属于代理重配置，保留原脏污状态仅重置位移基准
            if (sessionConnection != connection) {
                reset("new network connection");
                sessionConnection = connection;
            } else if (engine != null) {
                LOG.info("Preserving DirtyShoe state across PLAY re-entry on the same connection");
                engine.teleport();
            }
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> disconnected(handler.getConnection()));
        ClientConfigurationConnectionEvents.DISCONNECT.register((handler, client) -> {
            if (sessionConnection != null) disconnected(sessionConnection);
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
            if (engine != null) {
                // 单人暂停屏会冻结集成服务端，26.x 需用 setScreenAndShow(null) 退出暂停以便完成断线同步
                if (engine.session.disconnectPending() && client.getSingleplayerServer() != null && client.isPaused()) {
                    client.setScreenAndShow(null);
                }
                engine.session.tickDisconnect();
            }
            if (sessionConnection != null) disconnected(sessionConnection);
            else if (engine != null && client.getConnection() == null) reset("no active session");
            // 代理重配置间隙可能短时残留失效玩家引用，必须先校验底层连接仍连通
            if (client.getConnection() == null
                    || !client.getConnection().getConnection().isConnected()
                    || client.player == null
                    || client.level == null) {
                return;
            }
            ensureEngine().tick(client);
        });
        LOG.info("物理灰尘 / DirtyShoe 1.0.2 initialized");
    }
}
