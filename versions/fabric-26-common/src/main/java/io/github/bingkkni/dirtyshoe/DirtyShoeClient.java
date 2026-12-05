package io.github.bingkkni.dirtyshoe;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.minecraft.network.Connection;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DirtyShoeClient implements ClientModInitializer {
    public static final Logger LOG = LoggerFactory.getLogger("DirtyShoe");
    private static DirtyShoeEngine engine;
    private static GroundRules rules;
    private static Connection sessionConnection;
    public static DirtyShoeEngine engine() { return engine; }
    public static void beforeDisconnect() { if (engine != null) engine.session.beforeDisconnect(); }
    public static boolean deferDisconnect(Runnable close) { return engine != null && engine.session.deferDisconnect(close); }
    private static DirtyShoeEngine ensureEngine() {
        if (engine == null) engine = new DirtyShoeEngine(rules);
        return engine;
    }
    public static void onRespawnAfterDeath() {
        var client = net.minecraft.client.Minecraft.getInstance();
        if (!client.isSameThread()) { client.execute(DirtyShoeClient::onRespawnAfterDeath); return; }
        if (engine != null) {
            engine.soil.clearSkinOnly();
            engine.climate.clear();
            engine.teleport();
        }
    }
    public static void reset() { reset("explicit reset"); }
    public static void reset(String reason) {
        var client = net.minecraft.client.Minecraft.getInstance();
        if (!client.isSameThread()) { client.execute(() -> reset(reason)); return; }
        if (engine != null) {
            LOG.info("Clearing DirtyShoe state: {}", reason);
            engine.close(); engine = null;
        }
    }
    private static void disconnected(Connection connection) {
        // Ending the PLAY phase is not necessarily the end of the network session.
        if (connection == sessionConnection && !connection.isConnected()) {
            reset("network disconnected");
            sessionConnection = null;
        }
    }
    @Override public void onInitializeClient() {
        DustRenderTypes.init();
        rules = GroundRules.load();
        DirtyCommands.register();
        ClientPlayNetworking.registerGlobalReceiver(DirtyShoePayload.TYPE, (payload, context) -> {
            var connection = context.client().getConnection().getConnection();
            if (sessionConnection != connection) { reset("new payload connection"); sessionConnection = connection; }
            ensureEngine().session.receive(payload.data());
        });
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> reset("client stopping"));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> {
            if (rules != null) rules.invalidateCache();
            Connection connection = handler.getConnection();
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
                if (engine.session.disconnectPending() && client.getSingleplayerServer() != null && client.isPaused()) client.setScreenAndShow(null);
                engine.session.tickDisconnect();
            }
            if (sessionConnection != null) disconnected(sessionConnection);
            else if (engine != null && client.getConnection() == null) reset("no active session");
            // Reconfiguration can leave an old, removed player temporarily accessible.
            if (client.getConnection() == null || !client.getConnection().getConnection().isConnected() || client.player == null || client.level == null) return;
            ensureEngine().tick(client);
        });
        LOG.info("物理灰尘 / DirtyShoe 1.0.1 initialized");
    }
}
