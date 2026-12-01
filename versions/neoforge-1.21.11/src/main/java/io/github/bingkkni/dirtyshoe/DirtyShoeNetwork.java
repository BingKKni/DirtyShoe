package io.github.bingkkni.dirtyshoe;

import net.minecraft.server.level.ServerPlayer;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Optional transport permits client-only use; the server core enforces the PLAY handshake. */
public final class DirtyShoeNetwork {
    private DirtyShoeNetwork() {}
    public static void register(RegisterPayloadHandlersEvent event) {
        event.registrar("1").optional().playBidirectional(DirtyShoePayload.TYPE, DirtyShoePayload.CODEC,
            (payload, context) -> context.enqueueWork(() -> {
                if (context.player() instanceof ServerPlayer player) {
                    var adapter = DirtyShoeServer.get(player.level().getServer());
                    if (adapter != null) adapter.onPayload(player, payload.data());
                }
            }),
            (payload, context) -> context.enqueueWork(() -> ClientPacketDispatch.receive(payload.data())));
    }
}
