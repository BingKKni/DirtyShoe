package io.github.bingkkni.dirtyshoe;

/** Loaded reflectively on the physical client only. */
public final class ClientBootstrap {
    private ClientBootstrap() {}
    public static void init() { DirtyShoeClient.init(); }
}
