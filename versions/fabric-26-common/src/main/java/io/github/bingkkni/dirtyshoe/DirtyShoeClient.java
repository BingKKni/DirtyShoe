package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.client.DirtyCommands;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeEngine;
import io.github.bingkkni.dirtyshoe.client.GroundRules;
import io.github.bingkkni.dirtyshoe.client.PlaySessions;
import io.github.bingkkni.dirtyshoe.client.render.DustRenderTypes;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.lifecycle.v1.CommonLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Fabric 26.x 客户端入口与会话生命周期适配
public final class DirtyShoeClient implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("DirtyShoe"); // 客户端日志
    private static GroundRules rules;
    private static final PlaySessions SESSIONS = new PlaySessions(() -> new DirtyShoeEngine(rules), LOG); // 按 PLAY 隔离的游戏会话

    // 主菜单尚未创建会话时仍可编辑本地规则
    public static GroundRules configRules() {
        return rules;
    }

    // 获取当前游戏会话的引擎
    public static DirtyShoeEngine engine() {
        return SESSIONS.engine();
    }

    // 单人内置服、双端权威或协议不匹配时让位给服务端指令树
    public static boolean shouldUseClientCommands() {
        return Minecraft.getInstance().getSingleplayerServer() == null && (engine() == null || !engine().session.isServerHandled());
    }

    // 死亡重生后仅清空单边模式的皮肤脏污和气候
    public static void onRespawnAfterDeath() {
        SESSIONS.respawn();
    }

    // 在渲染主线程安全关闭当前引擎
    public static void reset(String reason) {
        SESSIONS.reset(reason);
    }

    // 初始化渲染管线、地面规则配置、客户端命令与连接生命周期监听
    @Override
    public void onInitializeClient() {
        DustRenderTypes.init();
        rules = new GroundRules(FabricLoader.getInstance().getConfigDir(), LOG);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) -> dispatcher.register(DirtyCommands.buildCommandTree()));
        // 本次 PLAY 的监听器早于玩家创建，可在 JOIN 前可靠归属握手包
        ClientPlayConnectionEvents.INIT.register((handler, client) ->
            ClientPlayNetworking.registerReceiver(DirtyShoePayload.TYPE, (payload, context) -> {
                if (handler.getConnection().getPacketListener() == handler) {
                    SESSIONS.receive(handler.getConnection(), payload.data());
                }
            }));
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> reset("client stopping"));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> SESSIONS.join(handler.getConnection()));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> SESSIONS.disconnected(handler.getConnection()));
        ClientConfigurationConnectionEvents.DISCONNECT.register((handler, client) -> SESSIONS.disconnected(null));
        CommonLifecycleEvents.TAGS_LOADED.register((registries, client) -> {
            if (client) Minecraft.getInstance().execute(rules::invalidateCache);
        });
        ClientTickEvents.END_CLIENT_TICK.register(SESSIONS::tick);
        LOG.info("物理灰尘 / DirtyShoe initialized");
    }
}
