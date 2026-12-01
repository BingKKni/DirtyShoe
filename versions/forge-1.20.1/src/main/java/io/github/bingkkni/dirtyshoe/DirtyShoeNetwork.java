package io.github.bingkkni.dirtyshoe;

import net.minecraft.network.Connection;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;

public final class DirtyShoeNetwork {
    public static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
        new ResourceLocation("dirtyshoe", "sync"), () -> "1", s -> true,
        s -> "1".equals(s) || NetworkRegistry.ABSENT.equals(s) || NetworkRegistry.ACCEPTVANILLA.equals(s));
    private DirtyShoeNetwork() {}
    public static void init() {
        CHANNEL.registerMessage(0, SyncPacket.class, SyncPacket::encode, SyncPacket::decode, (packet, supplier) -> {
            var context = supplier.get();
            context.enqueueWork(() -> {
                if (context.getDirection() == NetworkDirection.PLAY_TO_SERVER) {
                    ServerPlayer player = context.getSender();
                    if (player == null) return;
                    var adapter = DirtyShoeServer.get(player.server);
                    if (adapter != null) adapter.onPayload(player, packet.data());
                } else if (context.getDirection() == NetworkDirection.PLAY_TO_CLIENT) {
                    ClientPacketDispatch.receive(packet.data());
                }
            });
            context.setPacketHandled(true);
        });
    }
    public static boolean available(Connection connection) { return connection != null && CHANNEL.isRemotePresent(connection); }
    public static void sendToPlayer(ServerPlayer player, byte[] data) {
        CHANNEL.sendTo(new SyncPacket(data), player.connection.connection, NetworkDirection.PLAY_TO_CLIENT);
    }
}
