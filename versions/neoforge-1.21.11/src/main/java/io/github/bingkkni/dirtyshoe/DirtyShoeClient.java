package io.github.bingkkni.dirtyshoe;

import net.minecraft.client.Minecraft;
import net.minecraft.network.Connection;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(value = "dirtyshoe", dist = Dist.CLIENT)
public final class DirtyShoeClient {
    public static final Logger LOG = LoggerFactory.getLogger("DirtyShoe");
    private static DirtyShoeEngine engine;
    private static GroundRules rules;
    private static Connection sessionConnection;

    public static DirtyShoeEngine engine() { return engine; }
    public static void beforeDisconnect() { if (engine != null) engine.session.beforeDisconnect(); }
    public static boolean deferDisconnect(Runnable close) { return engine != null && engine.session.deferDisconnect(close); }
    public static void onRespawnAfterDeath() {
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
        var client = Minecraft.getInstance();
        if (!client.isSameThread()) { client.execute(() -> reset(reason)); return; }
        if (engine != null) {
            LOG.info("Clearing DirtyShoe state: {}", reason);
            engine.close(); engine = null;
        }
    }

    private static void disconnected(Connection connection) {
        if (connection == sessionConnection && !connection.isConnected()) {
            reset("network disconnected");
            sessionConnection = null;
        }
    }

    public DirtyShoeClient(IEventBus modBus) {
        modBus.addListener(RegisterRenderPipelinesEvent.class, event -> event.registerPipeline(DustRenderTypes.PIPELINE));
        rules = GroundRules.load();
        ClientPacketDispatch.register(data -> {
            var handler = Minecraft.getInstance().getConnection();
            if (handler == null) return;
            var connection = handler.getConnection();
            if (sessionConnection != connection) { reset("new payload connection"); sessionConnection = connection; }
            ensureEngine().session.receive(data);
        });
        NeoForge.EVENT_BUS.addListener(net.neoforged.neoforge.event.GameShuttingDownEvent.class, event -> reset("client stopping"));
        NeoForge.EVENT_BUS.addListener(RegisterClientCommandsEvent.class, event -> DirtyCommands.register(event.getDispatcher()));
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingIn.class, event -> {
            Connection connection = event.getConnection();
            if (sessionConnection != connection) {
                reset("new network connection");
                sessionConnection = connection;
            } else if (engine != null) {
                LOG.info("Preserving DirtyShoe state across PLAY re-entry on the same connection");
                engine.teleport();
            }
        });
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingOut.class, event -> {
            if (event.getConnection() != null) disconnected(event.getConnection());
            else if (sessionConnection != null) disconnected(sessionConnection);
        });
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event -> {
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
        LOG.info("物理灰尘 / DirtyShoe 1.0.1 initialized for NeoForge 1.21.11");
    }
}
