package io.github.bingkkni.dirtyshoe;

import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.network.NetworkManager;
import net.minecraftforge.client.event.ClientChatEvent;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.fml.loading.FMLPaths;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

public final class DirtyShoeClient {
    public static final Logger LOG = LogManager.getLogger("DirtyShoe");
    private static volatile DirtyShoeEngine engine;
    private static GroundRules rules;
    private static NetworkManager sessionConnection;

    public static DirtyShoeEngine engine() { return engine; }
    public static Path configDir() { return FMLPaths.CONFIGDIR.get(); }

    public static DirtyShoeEngine ensureEngine() {
        if (engine == null) engine = new DirtyShoeEngine(rules);
        return engine;
    }

    public static void beforeDisconnect() {
        DirtyShoeEngine current = engine;
        if (current != null) current.session.beforeDisconnect();
    }

    public static void reset() { reset("explicit reset"); }
    public static void reset(final String reason) {
        final Minecraft client = Minecraft.getInstance();
        if (!client.isSameThread()) {
            client.execute(new Runnable() { @Override public void run() { reset(reason); } });
            return;
        }
        if (engine != null) {
            LOG.info("Clearing DirtyShoe state: {}", reason);
            engine.close();
            engine = null;
        }
    }

    private static void disconnected(NetworkManager connection) {
        if (connection == sessionConnection && !connection.isConnected()) {
            reset("network disconnected");
            sessionConnection = null;
        }
    }

    public static void onPayload(byte[] data) {
        Minecraft client = Minecraft.getInstance();
        if (client.getConnection() != null) {
            NetworkManager connection = client.getConnection().getConnection();
            if (sessionConnection != connection) {
                reset("new payload connection");
                sessionConnection = connection;
            }
        }
        ensureEngine().session.onPayload(data);
    }

    private static void onJvmShutdown() {
        DirtyShoeEngine current = engine;
        if (current != null) current.session.saveLocalOnShutdown();
    }

    public static void init() {
        rules = GroundRules.load();
        DirtyShoeNetwork.clientReceiver = DirtyShoeClient::onPayload;
        Runtime.getRuntime().addShutdownHook(new Thread(DirtyShoeClient::onJvmShutdown, "DirtyShoe-Shutdown"));
        MinecraftForge.EVENT_BUS.addListener((ClientChatEvent event) -> {
            if (DirtyCommands.tryExecute(event.getMessage())) {
                Minecraft.getInstance().gui.getChat().addRecentChat(event.getMessage());
                event.setCanceled(true);
            }
        });
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggedInEvent event) -> {
            NetworkManager connection = event.getNetworkManager();
            if (sessionConnection != connection) {
                reset("new network connection");
                sessionConnection = connection;
            } else if (engine != null) {
                LOG.info("Preserving DirtyShoe state across PLAY re-entry on the same connection");
                engine.teleport();
                engine.refreshTextures = true;
            }
            Minecraft client = Minecraft.getInstance();
            if (client.getConnection() != null) {
                DirtyCommands.registerSuggestions(client.getConnection().getCommands());
            }
        });
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggedOutEvent event) -> {
            if (event.getNetworkManager() != null) disconnected(event.getNetworkManager());
            else if (sessionConnection != null) disconnected(sessionConnection);
        });
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent event) -> {
            if (event.phase != TickEvent.Phase.END) return;
            Minecraft client = Minecraft.getInstance();
            if (sessionConnection != null) disconnected(sessionConnection);
            else if (engine != null && client.getConnection() == null) reset("no active session");
            if (client.getConnection() == null || !client.getConnection().getConnection().isConnected() || client.player == null || client.level == null) return;
            ensureEngine().tick(client);
        });
        LOG.info("物理灰尘 / DirtyShoe 1.0.1 initialized for Forge 1.16.5");
    }
}
