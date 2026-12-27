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

// Fabric 26.x 客户端入口与会话生命周期管理器，支持双模自适应与代理重入重置
public final class DirtyShoeClient implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("DirtyShoe"); // 客户端日志
    private static DirtyShoeEngine engine;
    private static GroundRules rules;
    private static Connection sessionConnection;

    // 获取当前活跃的客户端物理模拟引擎，未进入世界时返回 null
    public static DirtyShoeEngine engine() {
        return engine;
    }

    // 判断当前是否应启用客户端单边指令树（单人内置服、双端权威或协议不匹配时让位给服务端）
    public static boolean shouldUseClientCommands() {
        Minecraft client = Minecraft.getInstance();

        if (client.getSingleplayerServer() != null) return false;
        if (engine == null) return true;
        return !engine.session.serverSynced && !engine.session.protocolMismatch;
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
            if (sessionConnection != connection) {
                reset("new network connection");
                sessionConnection = connection;
            } else if (engine != null) {
                // 代理切换子服会在同一 Connection 重入 PLAY，须重置会话并主动敲门重新协商
                LOG.info("Resetting DirtyShoe session across PLAY re-entry on the same connection");
                engine.session.resetForPlayReentry();
            }
            ensureEngine().session.sendHello();
        });
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> disconnected(handler.getConnection()));
        ClientConfigurationConnectionEvents.DISCONNECT.register((handler, client) -> {
            if (sessionConnection != null) disconnected(sessionConnection);
        });
        ClientTickEvents.END_CLIENT_TICK.register(client -> {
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
