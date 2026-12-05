package io.github.bingkkni.dirtyshoe;

import java.util.function.Consumer;
import net.minecraft.entity.player.ServerPlayerEntity;
import net.minecraft.network.NetworkManager;
import net.minecraft.util.ResourceLocation;
import net.minecraftforge.fml.network.*;
import net.minecraftforge.fml.network.simple.SimpleChannel;

/** Client callback installed only by the client entry point. No client classes in packet handlers. */
public final class DirtyShoeNetwork {
    public static Consumer<byte[]> clientReceiver = bytes -> {};
    private static final SimpleChannel CHANNEL = NetworkRegistry.newSimpleChannel(
        new ResourceLocation("dirtyshoe", "sync"), () -> "1", s -> true,
        s -> "1".equals(s) || NetworkRegistry.ABSENT.equals(s) || NetworkRegistry.ACCEPTVANILLA.equals(s));
    public static void init() {
        CHANNEL.registerMessage(0, SyncPacket.class, (p, b) -> b.writeByteArray(p.data),
            b -> new SyncPacket(b.readByteArray(1048576)), (p, supplier) -> {
                NetworkEvent.Context ctx = supplier.get();
                ctx.enqueueWork(() -> {
                    if (ctx.getDirection() == NetworkDirection.PLAY_TO_SERVER) {
                        if (ctx.getSender() != null) DirtyShoeServer.onPayload(ctx.getSender(), p.data);
                    } else if (ctx.getDirection() == NetworkDirection.PLAY_TO_CLIENT) clientReceiver.accept(p.data);
                });
                ctx.setPacketHandled(true);
            });
    }
    public static boolean available(NetworkManager connection) {
        return connection != null && CHANNEL.isRemotePresent(connection);
    }
    public static void sendToServer(byte[] data) { CHANNEL.sendToServer(new SyncPacket(data)); }
    public static void sendToPlayer(ServerPlayerEntity player, byte[] data) {
        CHANNEL.send(PacketDistributor.PLAYER.with(() -> player), new SyncPacket(data));
    }
    public static final class SyncPacket {
        final byte[] data;
        public SyncPacket(byte[] data) { this.data = data; }
    }
}
