package io.github.bingkkni.dirtyshoe;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.Connection;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.TickEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public final class DirtyShoeClient {
    public static final Logger LOG = LoggerFactory.getLogger("DirtyShoe");
    private static DirtyShoeEngine engine;
    private static GroundRules rules;
    private static Connection sessionConnection;
    private static Screen pendingPostDisconnectScreen;
    private static boolean completingDisconnect;

    public static DirtyShoeEngine engine() { return engine; }
    public static void beforeDisconnect() { if (engine != null) engine.session.beforeDisconnect(); }
    public static boolean deferDisconnect(Runnable close) { return engine != null && engine.session.deferDisconnect(close); }
    public static boolean isDisconnectPending() { return engine != null && engine.session.disconnectPending(); }
    public static boolean isDisconnectCompleting() { return completingDisconnect; }
    public static void setPendingPostDisconnectScreen(Screen screen) { pendingPostDisconnectScreen = screen; }

    public static void runDisconnectCompletion(Minecraft client, Runnable action) {
        completingDisconnect = true;
        try {
            action.run();
            if (pendingPostDisconnectScreen != null) {
                Screen target = pendingPostDisconnectScreen;
                pendingPostDisconnectScreen = null;
                client.setScreen(target);
            }
        } finally {
            completingDisconnect = false;
        }
    }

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

    private static DirtyShoeEngine ensureEngine() {
        if (engine == null) engine = new DirtyShoeEngine(rules);
        return engine;
    }

    public static void reset() { reset("explicit reset"); }
    public static void reset(String reason) {
        Minecraft client = Minecraft.getInstance();
        if (!client.isSameThread()) { client.execute(() -> reset(reason)); return; }
        if (rules != null) rules.clearCache();
        if (engine != null) {
            LOG.info("Clearing DirtyShoe state: {}", reason);
            engine.close();
            engine = null;
        }
    }

    private static void disconnected(Connection connection) {
        if (connection == sessionConnection && !connection.isConnected()) {
            reset("network disconnected");
            sessionConnection = null;
        }
    }

    public static void init() {
        rules = GroundRules.load();
        ClientPacketDispatch.register(data -> {
            var handler = Minecraft.getInstance().getConnection();
            if (handler == null) return;
            var connection = handler.getConnection();
            if (sessionConnection != connection) {
                pendingPostDisconnectScreen = null;
                reset("new payload connection");
                sessionConnection = connection;
            }
            ensureEngine().session.receive(data);
        });
        MinecraftForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> {
            pendingPostDisconnectScreen = null;
            reset("client stopping");
        });
        MinecraftForge.EVENT_BUS.addListener((TagsUpdatedEvent event) -> {
            if (rules != null) rules.clearCache();
        });
        MinecraftForge.EVENT_BUS.addListener((RegisterClientCommandsEvent event) -> DirtyCommands.register(event.getDispatcher()));
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn event) -> {
            Connection connection = event.getConnection();
            if (sessionConnection != connection) {
                pendingPostDisconnectScreen = null;
                reset("new network connection");
                sessionConnection = connection;
            } else if (engine != null) {
                LOG.info("Preserving DirtyShoe state across PLAY re-entry on the same connection");
                engine.teleport();
            }
        });
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> {
            if (event.getConnection() != null) disconnected(event.getConnection());
            else if (sessionConnection != null) disconnected(sessionConnection);
        });
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent event) -> {
            if (event.phase != TickEvent.Phase.END) return;
            Minecraft client = Minecraft.getInstance();
            if (engine != null) {
                if (engine.session.disconnectPending() && client.getSingleplayerServer() != null) client.setScreen(null);
                engine.session.tickDisconnect();
            }
            if (sessionConnection != null) disconnected(sessionConnection);
            else if (engine != null && client.getConnection() == null) reset("no active session");
            if (client.getConnection() == null || !client.getConnection().getConnection().isConnected() || client.player == null || client.level == null) return;
            ensureEngine().tick(client);
        });
        LOG.info("物理灰尘 / DirtyShoe 1.0.1 initialized for Forge 1.20.1");
    }
}
