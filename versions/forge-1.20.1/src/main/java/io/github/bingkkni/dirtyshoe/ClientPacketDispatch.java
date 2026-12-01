package io.github.bingkkni.dirtyshoe;

import java.util.function.Consumer;

/** Registered by the physical client only; safe to load on dedicated servers. */
public final class ClientPacketDispatch {
    private static Consumer<byte[]> receiver = data -> {};
    private ClientPacketDispatch() {}
    public static void register(Consumer<byte[]> callback) { receiver = callback; }
    public static void receive(byte[] data) { receiver.accept(data); }
}
