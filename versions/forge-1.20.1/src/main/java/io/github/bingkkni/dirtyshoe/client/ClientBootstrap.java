package io.github.bingkkni.dirtyshoe.client;

// 物理客户端反射引导类，隔离 DirtyShoeMod 与客户端类的直接字节码依赖
public final class ClientBootstrap {
    private ClientBootstrap() {}

    // 由 DirtyShoeMod 仅在物理客户端环境下反射调用，启动客户端全部事件与配置初始化
    public static void init() {
        DirtyShoeClient.init();
    }
}
