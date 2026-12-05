package io.github.bingkkni.dirtyshoe;

import io.netty.channel.ChannelHandler;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.RenderPlayer;
import net.minecraft.client.resources.IReloadableResourceManager;
import net.minecraft.client.resources.IResourceManager;
import net.minecraft.client.resources.IResourceManagerReloadListener;
import net.minecraft.network.NetworkManager;
import net.minecraft.network.play.server.S07PacketRespawn;
import net.minecraft.network.play.server.S08PacketPlayerPosLook;
import net.minecraftforge.client.ClientCommandHandler;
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
import java.io.File;

public final class DirtyShoeClient {
    public static final Logger LOG = LogManager.getLogger("DirtyShoe");
    private static DirtyShoeEngine engine;
    private static GroundRules rules;
    private static File configDir;
    private static NetworkManager sessionConnection;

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
        Runtime.getRuntime().addShutdownHook(new Thread(new Runnable() {
            @Override public void run() {
                DirtyShoeEngine current = engine;
                if (current != null) {
                    try { current.session.saveLocal(); }
                    catch (Throwable ignored) {}
                }
            }
        }, "DirtyShoe-LocalSave"));
    }

    public void init(FMLInitializationEvent event) {
        MinecraftForge.EVENT_BUS.register(this);
        net.minecraftforge.fml.common.FMLCommonHandler.instance().bus().register(this);
        DirtyShoeNetwork.clientReceiver = bytes -> Minecraft.getMinecraft().addScheduledTask(() -> onPayload(bytes));
        ClientCommandHandler.instance.registerCommand(new DirtyCommands());
        if (Minecraft.getMinecraft().getResourceManager() instanceof IReloadableResourceManager) {
            ((IReloadableResourceManager) Minecraft.getMinecraft().getResourceManager()).registerReloadListener(new IResourceManagerReloadListener() {
                @Override public void onResourceManagerReload(IResourceManager resourceManager) {
                    if (rules != null) rules.clearCache();
                    if (engine != null) engine.refreshTextures = true;
                }
            });
        }
    }

    public void postInit(FMLPostInitializationEvent event) {
        for (RenderPlayer renderer : Minecraft.getMinecraft().getRenderManager().getSkinMap().values()) {
            renderer.addLayer(new DirtyTextures.ArmorLayer(renderer));
        }
        LOG.info("物理灰尘 / DirtyShoe 1.0.1 initialized for Forge 1.8.9");
    }

    @SubscribeEvent
    public void onConnected(FMLNetworkEvent.ClientConnectedToServerEvent event) {
        final NetworkManager manager = event.manager;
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
        final NetworkManager manager = event.manager;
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
        else if (engine != null && client.getNetHandler() == null) reset("no active session");
        if (client.getNetHandler() == null || !client.getNetHandler().getNetworkManager().isChannelOpen() || client.thePlayer == null || client.theWorld == null) return;
        if (client.thePlayer.isDead || client.thePlayer.getHealth() <= 0.0f) { if (engine != null) engine.session.death(); return; }
        if (engine == null) engine = new DirtyShoeEngine(rules);
        engine.tick(client);
    }

    @SubscribeEvent
    public void beforeMouse(GuiScreenEvent.MouseInputEvent.Pre event) {
        if (org.lwjgl.input.Mouse.getEventButton() == -1 && org.lwjgl.input.Mouse.getEventDWheel() == 0) return;
        if (engine != null) engine.session.flush();
    }

    @SubscribeEvent
    public void afterMouse(GuiScreenEvent.MouseInputEvent.Post event) {
        if (org.lwjgl.input.Mouse.getEventButton() == -1 && org.lwjgl.input.Mouse.getEventDWheel() == 0) return;
        if (engine != null) engine.session.equipmentChanged();
    }

    @SubscribeEvent public void beforeKey(GuiScreenEvent.KeyboardInputEvent.Pre event) { if (engine != null) engine.session.flush(); }
    @SubscribeEvent public void afterKey(GuiScreenEvent.KeyboardInputEvent.Post event) { if (engine != null) engine.session.equipmentChanged(); }
    @SubscribeEvent public void key(net.minecraftforge.fml.common.gameevent.InputEvent.KeyInputEvent event) { if (engine != null) engine.session.flush(); }

    @SubscribeEvent
    public void onJump(LivingEvent.LivingJumpEvent event) {
        if (event.entity == Minecraft.getMinecraft().thePlayer && engine != null) engine.jump();
    }

    @SubscribeEvent(priority = net.minecraftforge.fml.common.eventhandler.EventPriority.LOWEST)
    public void onRenderPlayerPre(RenderPlayerEvent.Pre event) {
        if (engine != null) {
            engine.textures.beginLocalSkinSwap(event.entityPlayer);
        }
    }

    @SubscribeEvent(priority = net.minecraftforge.fml.common.eventhandler.EventPriority.HIGHEST)
    public void onRenderPlayerPost(RenderPlayerEvent.Post event) {
        if (engine != null) {
            engine.textures.endLocalSkinSwap();
        }
    }

    @SubscribeEvent
    public void onRenderTick(TickEvent.RenderTickEvent event) {
        if (event.phase == TickEvent.Phase.END && engine != null) {
            engine.textures.drainSkinSwaps();
        }
    }

    @SubscribeEvent
    public void onRenderHud(RenderGameOverlayEvent.Post event) {
        if (event.type == RenderGameOverlayEvent.ElementType.ALL && engine != null) {
            LocalEffects.renderHud(event.resolution);
        }
    }

    @SubscribeEvent(priority = net.minecraftforge.fml.common.eventhandler.EventPriority.HIGHEST)
    public void onInitGuiPost(GuiScreenEvent.InitGuiEvent.Post event) {
        if (engine != null) {
            LocalEffects.onInitGuiPost(event.gui, event.buttonList);
        }
    }

    @SubscribeEvent
    public void onBackgroundDrawn(GuiScreenEvent.BackgroundDrawnEvent event) {
        if (engine != null) {
            LocalEffects.renderInventory(event.gui);
        }
    }

    @ChannelHandler.Sharable
    private static final class PacketObserver extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext ctx, Object msg) throws Exception {
            if (msg instanceof S07PacketRespawn) {
                Minecraft.getMinecraft().addScheduledTask(new Runnable() {
                    @Override public void run() {
                        Minecraft mc = Minecraft.getMinecraft();
                        if (mc.thePlayer != null && (mc.thePlayer.isDead || mc.thePlayer.getHealth() <= 0.0f)) {
                            if (engine != null) engine.session.death();
                        } else if (engine != null) {
                            engine.teleport();
                        }
                    }
                });
            } else if (msg instanceof S08PacketPlayerPosLook) {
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
