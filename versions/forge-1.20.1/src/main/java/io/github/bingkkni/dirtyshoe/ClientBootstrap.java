package io.github.bingkkni.dirtyshoe;

/** Loaded reflectively only on the physical client. */
public final class ClientBootstrap {
    private ClientBootstrap() {}
    public static void init() { DirtyShoeClient.init(); }
}
