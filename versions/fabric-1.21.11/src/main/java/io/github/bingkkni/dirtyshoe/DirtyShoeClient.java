package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.client.ClientPlatform;
import io.github.bingkkni.dirtyshoe.client.ClientRuntime;
import io.github.bingkkni.dirtyshoe.client.DirtyCommands;
import io.github.bingkkni.dirtyshoe.client.render.DustRenderTypes;
import io.github.bingkkni.dirtyshoe.network.DirtyShoePayload;
import java.nio.file.Path;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.command.v2.ClientCommandRegistrationCallback;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientLifecycleEvents;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientConfigurationConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.event.lifecycle.v1.CommonLifecycleEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.resources.Identifier;
import net.minecraft.world.item.ItemStack;

// Fabric 1.21.11 客户端入口，负责注册渲染管线、客户端命令、网络收包及连接生命周期回调
public final class DirtyShoeClient implements ClientModInitializer {
    private static final ClientPlatform PLATFORM = new ClientPlatform() { // Fabric 客户端平台适配器实例
        // 返回 Fabric 提供的 config 目录路径
        @Override
        public Path configDir() {
            return FabricLoader.getInstance().getConfigDir();
        }

        // 返回 Fabric 提供的游戏运行根目录路径
        @Override
        public Path gameDir() {
            return FabricLoader.getInstance().getGameDir();
        }

        // 检查当前服务端是否声明支持 DirtyShoe 同步通道
        @Override
        public boolean canSendToServer() {
            return ClientPlayNetworking.canSend(DirtyShoePayload.TYPE);
        }

        // 通过 Fabric 客户端网络通道向服务端发送协议字节
        @Override
        public void sendToServer(byte[] payload) {
            ClientPlayNetworking.send(new DirtyShoePayload(payload));
        }

        // Fabric 直接使用原版装备层解析出的默认贴图路径
        @Override
        public Identifier resolveArmorTexture(
            ItemStack stack,
            EquipmentClientInfo.LayerType layerType,
            EquipmentClientInfo.Layer layer,
            Identifier defaultLocation
        ) {
            return defaultLocation;
        }
    };

    // 初始化护甲灰尘渲染管线、共享客户端运行时与 Fabric 客户端事件监听
    @Override
    public void onInitializeClient() {
        RenderPipelines.register(DustRenderTypes.PIPELINE);
        ClientRuntime.init(PLATFORM);
        ClientCommandRegistrationCallback.EVENT.register((dispatcher, registry) -> dispatcher.register(DirtyCommands.buildCommandTree()));
        // 用本次 PLAY 的监听器接收早到握手，旧监听器排队的消息不能进入新会话
        ClientPlayConnectionEvents.INIT.register((handler, client) ->
            ClientPlayNetworking.registerReceiver(DirtyShoePayload.TYPE, (payload, context) -> {
                if (handler.getConnection().getPacketListener() == handler) {
                    ClientRuntime.onPayloadReceived(handler.getConnection(), payload.data());
                }
            }));
        ClientLifecycleEvents.CLIENT_STOPPING.register(client -> ClientRuntime.reset("client stopping"));
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> ClientRuntime.onJoin(handler.getConnection()));
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> ClientRuntime.onDisconnect(handler.getConnection()));
        ClientConfigurationConnectionEvents.DISCONNECT.register((handler, client) -> ClientRuntime.onDisconnectedSession());
        CommonLifecycleEvents.TAGS_LOADED.register((registries, client) -> {
            if (client) ClientRuntime.onTagsLoaded();
        });
        ClientTickEvents.END_CLIENT_TICK.register(ClientRuntime::onClientTick);
        ClientRuntime.LOG.info("物理灰尘 / DirtyShoe initialized for Fabric 1.21.11");
    }
}
