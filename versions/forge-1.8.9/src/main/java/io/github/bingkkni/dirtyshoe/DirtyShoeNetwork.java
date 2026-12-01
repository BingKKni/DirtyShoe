package io.github.bingkkni.dirtyshoe;

import io.netty.buffer.ByteBuf;
import java.util.function.Consumer;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraftforge.fml.common.network.NetworkRegistry;
import net.minecraftforge.fml.common.network.simpleimpl.*;
import net.minecraftforge.fml.relauncher.Side;

public final class DirtyShoeNetwork {
    public static Consumer<byte[]> clientReceiver = bytes -> {};
    private static final SimpleNetworkWrapper CHANNEL = NetworkRegistry.INSTANCE.newSimpleChannel("dirtyshoe:sync");
    public static void init() {
        CHANNEL.registerMessage(ServerHandler.class, SyncMessage.class, 0, Side.SERVER);
        CHANNEL.registerMessage(ClientHandler.class, SyncMessage.class, 0, Side.CLIENT);
    }
    public static void sendToServer(byte[] data) { CHANNEL.sendToServer(new SyncMessage(data)); }
    public static void sendToPlayer(EntityPlayerMP player, byte[] data) { CHANNEL.sendTo(new SyncMessage(data), player); }
    public static final class SyncMessage implements IMessage {
        private byte[] data;
        public SyncMessage() {}
        public SyncMessage(byte[] data) { this.data = data; }
        @Override public void toBytes(ByteBuf buf) { buf.writeInt(data.length); buf.writeBytes(data); }
        @Override public void fromBytes(ByteBuf buf) {
            int length = buf.readInt();
            if (length < 0 || length > 1048576 || length != buf.readableBytes()) throw new IllegalArgumentException("Invalid DirtyShoe length");
            data = new byte[length]; buf.readBytes(data);
        }
    }
    public static final class ServerHandler implements IMessageHandler<SyncMessage, IMessage> {
        @Override public IMessage onMessage(SyncMessage message, MessageContext ctx) {
            final EntityPlayerMP player = ctx.getServerHandler().playerEntity;
            player.getServerForPlayer().addScheduledTask(() -> DirtyShoeServer.onPayload(player, message.data));
            return null;
        }
    }
    public static final class ClientHandler implements IMessageHandler<SyncMessage, IMessage> {
        @Override public IMessage onMessage(SyncMessage message, MessageContext ctx) {
            clientReceiver.accept(message.data); // Callback schedules onto the client main thread.
            return null;
        }
    }
}
