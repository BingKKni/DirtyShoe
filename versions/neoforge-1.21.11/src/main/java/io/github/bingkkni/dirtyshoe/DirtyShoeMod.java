package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.network.DirtyShoeNetwork;
import io.github.bingkkni.dirtyshoe.server.NeoForgeServerPlatform;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;

// NeoForge 1.21.11 公共与服务端模组入口，绝不引用客户端类以保证专用服务端安全启动
@Mod("dirtyshoe")
public final class DirtyShoeMod {
    // 挂接网络通道注册事件与服务端游戏总线监听
    public DirtyShoeMod(IEventBus modBus) {
        modBus.addListener(DirtyShoeNetwork::register);
        NeoForgeServerPlatform.registerEvents(NeoForge.EVENT_BUS);
    }
}
