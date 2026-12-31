package io.github.bingkkni.dirtyshoe.api;

import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import net.minecraft.server.MinecraftServer;

// 面向其他服务端模组的 DirtyShoe 公开 API 获取入口
public final class DirtyShoeApiProvider {
    private DirtyShoeApiProvider() {}

    // 仅在服务端主线程获取指定服务端实例对应的公开 API，服务未就绪或已停止时返回空
    public static DirtyShoeApi get(MinecraftServer server) {
        DirtyShoeServer adapter;

        if (server == null) return null;
        if (!server.isSameThread()) {
            throw new IllegalStateException("DirtyShoeApiProvider.get must be called on the server main thread");
        }
        adapter = DirtyShoeServer.get(server);
        return adapter == null ? null : adapter.core.api();
    }
}
