package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.client.ClientPlatform;
import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
import io.github.bingkkni.dirtyshoe.client.DirtyShoeConfigScreen;
import net.neoforged.fml.ModContainer;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import io.github.bingkkni.dirtyshoe.client.DirtyCommands;
import io.github.bingkkni.dirtyshoe.client.render.DustRenderTypes;
import io.github.bingkkni.dirtyshoe.network.ClientPacketDispatch;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import java.nio.file.Path;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterClientCommandsEvent;
import net.neoforged.neoforge.client.event.RegisterRenderPipelinesEvent;
import net.neoforged.neoforge.client.network.ClientPacketDistributor;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.GameShuttingDownEvent;
import net.neoforged.neoforge.event.TagsUpdatedEvent;

// NeoForge 1.21.11 仅在物理客户端加载的客户端模组入口
@Mod(value = "dirtyshoe", dist = Dist.CLIENT)
public final class DirtyShoeClient {
    private static final ClientPlatform PLATFORM = new ClientPlatform() { // NeoForge 客户端平台适配器实例
        // 返回 NeoForge FML 配置目录路径
        @Override
        public Path configDir() {
            return FMLPaths.CONFIGDIR.get();
        }

        // 返回 NeoForge FML 游戏运行根目录路径
        @Override
        public Path gameDir() {
            return FMLPaths.GAMEDIR.get();
        }

        // 检查当前客户端连接是否已协商 DirtyShoe 通道
        @Override
        public boolean canSendToServer() {
            var handler = Minecraft.getInstance().getConnection();
            return handler != null && handler.hasChannel(DirtyShoePayload.TYPE);
        }

        // 通过 NeoForge ClientPacketDistributor 向服务端发包
        @Override
        public void sendToServer(byte[] payload) {
            ClientPacketDistributor.sendToServer(new DirtyShoePayload(payload));
        }

        // 通过 NeoForge ClientHooks 解析兼容自定义扩展的模组护甲贴图路径
        @Override
        public Identifier resolveArmorTexture(
            ItemStack stack,
            EquipmentClientInfo.LayerType layerType,
            EquipmentClientInfo.Layer layer,
            Identifier defaultLocation
        ) {
            return ClientHooks.getArmorTexture(stack, layerType, layer, defaultLocation);
        }
    };

    // 注册护甲灰尘渲染管线、客户端命令、收包分发及网络连接和 tick 监听
    public DirtyShoeClient(IEventBus modBus, ModContainer container) {
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> new DirtyShoeConfigScreen(parent));
        modBus.addListener(RegisterRenderPipelinesEvent.class, event -> event.registerPipeline(DustRenderTypes.PIPELINE));
        ClientRuntime.init(PLATFORM);
        ClientPacketDispatch.register(ClientRuntime::onPayloadReceived);
        NeoForge.EVENT_BUS.addListener(GameShuttingDownEvent.class, event -> ClientRuntime.reset("client stopping"));
        NeoForge.EVENT_BUS.addListener(RegisterClientCommandsEvent.class, event -> event.getDispatcher().register(DirtyCommands.buildCommandTree()));
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingIn.class, event -> ClientRuntime.onJoin(event.getConnection()));
        NeoForge.EVENT_BUS.addListener(ClientPlayerNetworkEvent.LoggingOut.class, event -> {
            if (event.getConnection() != null) ClientRuntime.onDisconnect(event.getConnection());
            else ClientRuntime.onDisconnectedSession();
        });
        NeoForge.EVENT_BUS.addListener(TagsUpdatedEvent.class, event -> {
            if (event.getUpdateCause() == TagsUpdatedEvent.UpdateCause.CLIENT_PACKET_RECEIVED) ClientRuntime.onTagsLoaded();
        });
        NeoForge.EVENT_BUS.addListener(ClientTickEvent.Post.class, event -> ClientRuntime.onClientTick(Minecraft.getInstance()));
        ClientRuntime.LOG.info("物理灰尘 / DirtyShoe initialized for NeoForge 1.21.11");
    }
}
