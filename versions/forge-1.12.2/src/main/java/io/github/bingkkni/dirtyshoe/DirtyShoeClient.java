package io.github.bingkkni.dirtyshoe;

import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import java.io.File;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.RenderPlayer;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourceManagerReloadListener;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.play.server.SPacketPlayerPosLook;
import net.minecraft.network.play.server.SPacketRespawn;
import net.minecraftforge.client.ClientCommandHandler;
import net.minecraftforge.client.event.GuiContainerEvent;
import net.minecraftforge.client.event.GuiScreenEvent;
import net.minecraftforge.client.event.RenderGameOverlayEvent;
import net.minecraftforge.client.event.RenderPlayerEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.entity.living.LivingEvent;
import net.minecraftforge.fml.common.event.FMLInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPostInitializationEvent;
import net.minecraftforge.fml.common.event.FMLPreInitializationEvent;
import net.minecraftforge.fml.common.eventhandler.SubscribeEvent;
import net.minecraftforge.fml.common.gameevent.TickEvent;
import net.minecraftforge.fml.common.network.FMLNetworkEvent;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;
import org.lwjgl.input.Mouse;

public final class DirtyShoeClient {
    public static final Logger LOG = LogManager.getLogger("DirtyShoe");
    private static volatile DirtyShoeEngine engine;
    private static GroundRules rules;
    private static File configDir;
    private static NetworkManager sessionConnection;
    private static boolean shutdownHookRegistered;

    public static DirtyShoeEngine engine() { return engine; }
    public static File configDir() { return configDir; }
    public static void onPayload(byte[] data) {
        if (engine == null) engine = new DirtyShoeEngine(rules);
        engine.session.onPayload(data);
    }
    public static void reset() { reset("explicit reset"); }
    public static void reset(final String reason) {
        final Minecraft client = Minecraft.getMinecraft();
        if (!client.isCallingFromMinecraftThread()) {
            client.addScheduledTask(new Runnable() { @Override public void run() { reset(reason); } });
            return;
        }
        if (engine != null) {
            LOG.info("Clearing DirtyShoe state: {}", reason);
            engine.close();
            engine = null;
        }
    }

    private static void disconnected(NetworkManager connection) {
        if (connection == sessionConnection && !connection.isChannelOpen()) {
            reset("network disconnected");
            sessionConnection = null;
        }
    }

    public void preInit(FMLPreInitializationEvent event) {
        configDir = event.getModConfigurationDirectory();
        rules = GroundRules.load(configDir);
    }

    public void init(FMLInitializationEvent event) {
        MinecraftForge.EVENT_BUS.register(this);
        DirtyShoeNetwork.clientReceiver = bytes -> Minecraft.getMinecraft().addScheduledTask(() -> onPayload(bytes));
        ClientCommandHandler.instance.registerCommand(new DirtyCommands());
        if (!shutdownHookRegistered) {
            shutdownHookRegistered = true;
            Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
                @Override
                public void run() {
                    DirtyShoeEngine current = engine;
                    if (current != null) {
                        try { current.session.saveLocal(); }
                        catch (Throwable ignored) {}
                    }
                }
            }, "DirtyShoe-ShutdownSave"));
        }
        if (Minecraft.getMinecraft().getResourceManager() instanceof IReloadableResourceManager) {
            ((IReloadableResourceManager) Minecraft.getMinecraft().getResourceManager()).registerReloadListener(new IResourceManagerReloadListener() {
                @Override public void onResourceManagerReload(IResourceManager resourceManager) {
                    if (engine != null) engine.refreshTextures = true;
                }
            });
        }
    }

    public void postInit(FMLPostInitializationEvent event) {
        for (RenderPlayer renderer : Minecraft.getMinecraft().getRenderManager().getSkinMap().values()) {
            renderer.addLayer(new DirtyTextures.ArmorLayer(renderer));
        }
        LOG.info("物理灰尘 / DirtyShoe 1.0.1 initialized for Forge 1.12.2");
    }

    @SubscribeEvent
    public void onConnected(FMLNetworkEvent.ClientConnectedToServerEvent event) {
        final NetworkManager manager = event.getManager();
        Minecraft.getMinecraft().addScheduledTask(new Runnable() {
            @Override public void run() {
                if (sessionConnection != manager) {
                    reset("new network connection");
                    sessionConnection = manager;
                } else if (engine != null) {
                    engine.teleport();
                    engine.refreshTextures = true;
                }
            }
        });
        try {
            if (manager.channel() != null && manager.channel().pipeline().get("dirtyshoe_packets") == null) {
                manager.channel().pipeline().addBefore("packet_handler", "dirtyshoe_packets", new PacketObserver());
            }
        } catch (Exception ignored) {}
    }

    @SubscribeEvent
    public void onDisconnected(FMLNetworkEvent.ClientDisconnectionFromServerEvent event) {
        final NetworkManager manager = event.getManager();
        Minecraft.getMinecraft().addScheduledTask(new Runnable() {
            @Override public void run() {
                if (manager != null) disconnected(manager);
                else if (sessionConnection != null) disconnected(sessionConnection);
            }
        });
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft client = Minecraft.getMinecraft();
        if (sessionConnection != null) disconnected(sessionConnection);
        else if (engine != null && client.getConnection() == null) reset("no active session");
        if (client.getConnection() == null || !client.getConnection().getNetworkManager().isChannelOpen() || client.player == null || client.world == null) return;
        if (client.player.isDead || client.player.getHealth() <= 0.0f) { if (engine != null) engine.session.death(); return; }
        if (engine == null) engine = new DirtyShoeEngine(rules);
        engine.tick(client);
    }

    @SubscribeEvent
    public void beforeMouse(GuiScreenEvent.MouseInputEvent.Pre event) {
        if (engine == null || (Mouse.getEventButton() < 0 && Mouse.getEventDWheel() == 0)) return;
        engine.session.flush();
    }

    @SubscribeEvent
    public void afterMouse(GuiScreenEvent.MouseInputEvent.Post event) {
        if (engine == null || (Mouse.getEventButton() < 0 && Mouse.getEventDWheel() == 0)) return;
        engine.session.equipmentChanged();
    }

    @SubscribeEvent public void beforeKey(GuiScreenEvent.KeyboardInputEvent.Pre event) { if (engine != null) engine.session.flush(); }
    @SubscribeEvent public void afterKey(GuiScreenEvent.KeyboardInputEvent.Post event) { if (engine != null) engine.session.equipmentChanged(); }
    @SubscribeEvent public void key(net.minecraftforge.fml.common.gameevent.InputEvent.KeyInputEvent event) { if (engine != null) engine.session.flush(); }

    @SubscribeEvent
    public void onJump(LivingEvent.LivingJumpEvent event) {
        if (event.getEntity() == Minecraft.getMinecraft().player && engine != null) engine.jump();
    }

    @SubscribeEvent(priority = net.minecraftforge.fml.common.eventhandler.EventPriority.LOWEST)
    public void onRenderPlayerPre(RenderPlayerEvent.Pre event) {
        if (engine != null) {
            engine.textures.beginLocalSkinSwap(event.getEntityPlayer());
        }
    }

    @SubscribeEvent
    public void onRenderPlayerPost(RenderPlayerEvent.Post event) {
        if (engine != null) {
            engine.textures.endLocalSkinSwap();
        }
    }

    @SubscribeEvent
    public void onRenderHud(RenderGameOverlayEvent.Post event) {
        if (event.getType() == RenderGameOverlayEvent.ElementType.POTION_ICONS && engine != null) {
            LocalEffects.renderHud(event.getResolution());
        }
    }

    @SubscribeEvent
    public void onInitGui(GuiScreenEvent.InitGuiEvent.Post event) {
        if (engine != null) {
            LocalEffects.onInitGui(event.getGui(), event.getButtonList());
        }
    }

    @SubscribeEvent
    public void onActionPerformed(GuiScreenEvent.ActionPerformedEvent.Post event) {
        if (engine != null && event.getButton() != null && event.getButton().id == 10) {
            LocalEffects.onInitGui(event.getGui(), event.getButtonList());
        }
    }

    @SubscribeEvent
    public void onDrawContainerForeground(GuiContainerEvent.DrawForeground event) {
        if (engine != null) {
            LocalEffects.renderInventory(event.getGuiContainer());
        }
    }

    @ChannelHandler.Sharable
    private static final class PacketObserver extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (msg instanceof SPacketRespawn) {
                Minecraft.getMinecraft().addScheduledTask(new Runnable() {
                    @Override public void run() {
                        Minecraft mc = Minecraft.getMinecraft();
                        if (mc.player != null && (mc.player.isDead || mc.player.getHealth() <= 0.0f)) {
                            if (engine != null) engine.session.death();
                        } else if (engine != null) {
                            engine.teleport();
                        }
                    }
                });
            } else if (msg instanceof SPacketPlayerPosLook) {
                Minecraft.getMinecraft().addScheduledTask(new Runnable() {
                    @Override public void run() {
                        if (engine != null) engine.teleport();
                    }
                });
            }
            super.channelRead(ctx, msg);
        }
    }
}
