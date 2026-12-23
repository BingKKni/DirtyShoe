package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.network.DirtyShoeNetwork;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLEnvironment;

// Forge 1.20.1 模组主入口，通过反射引导物理客户端初始化以保证专用服务端字节码隔离
@Mod("dirtyshoe")
public final class DirtyShoeMod {
    // 物理客户端反射引导类全名常量
    public static final class Const {
        public static final String CLIENT_BOOTSTRAP_CLASS = "io.github.bingkkni.dirtyshoe.client.ClientBootstrap"; // 客户端引导类路径

        private Const() {}
    }

    // 注册网络通道与服务端事件，仅在物理客户端环境下反射触发客户端初始化
    public DirtyShoeMod() {
        DirtyShoeNetwork.init();
        DirtyShoeServer.register(MinecraftForge.EVENT_BUS);
        if (FMLEnvironment.dist == Dist.CLIENT) {
            // 反射解耦客户端类引用，避免专用服务端验证类字节码时加载 net.minecraft.client 类
            try {
                Class.forName(Const.CLIENT_BOOTSTRAP_CLASS).getMethod("init").invoke(null);
            } catch (ReflectiveOperationException ex) {
                throw new IllegalStateException("Cannot initialize physical client", ex);
            }
        }
    }
}
