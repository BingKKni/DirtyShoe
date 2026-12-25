package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.physics.SoilLayer;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeCodec;
import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import io.github.bingkkni.dirtyshoe.core.protocol.SyncFingerprint;
import io.github.bingkkni.dirtyshoe.server.DirtyShoeServer;
import java.io.IOException;
import java.util.Arrays;
import java.util.UUID;
import java.util.function.Predicate;
import net.minecraft.client.Minecraft;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.EquipmentSlot;

// 统一处理客户端状态去重、装备回显和集成服断线投递
final class ClientUpload {
    private byte[] lastUpload;
    private SyncFingerprint lastFingerprint;

    // 权威恢复后重新建立当前会话的发送基线
    void reset() {
        lastUpload = null;
        lastFingerprint = null;
    }

    // 在客户端线程捕获并编码，只有发送成功或确认线上内容相同才提交指纹
    void flush(Minecraft mc, DirtyShoeEngine engine, boolean force, Predicate<byte[]> send) throws IOException {
        byte[] bytes;
        String bootsId;
        String legsId;
        EquipmentTracker tracker = engine.equipment;
        EquipmentTracker.Piece boots = tracker.equipped(mc.player.getItemBySlot(EquipmentSlot.FEET));
        EquipmentTracker.Piece legs = tracker.equipped(mc.player.getItemBySlot(EquipmentSlot.LEGS));
        SoilLayer bootsSoil = tracker.upload(boots);
        SoilLayer legsSoil = tracker.upload(legs);
        SyncFingerprint fingerprint;

        bootsId = boots == null ? null : boots.id();
        legsId = legs == null ? null : legs.id();
        fingerprint = SyncFingerprint.capture(engine.soil, engine.climate.snapshot(), bootsId, bootsSoil, legsId, legsSoil);
        if (force || tracker.echoPending || !fingerprint.equals(lastFingerprint)) {
            bytes = DirtyShoeProtocol.encode(new DirtyShoeProtocol.SyncSelf(
                DirtyShoeCodec.PlayerPersistenceData.capture(engine.soil, engine.climate), bootsId, bootsSoil, legsId, legsSoil
            ));
            if (force || tracker.echoPending || !Arrays.equals(bytes, lastUpload)) {
                if (!send.test(bytes)) return;
                lastUpload = bytes;
            }
            lastFingerprint = fingerprint;
        }
        tracker.uploaded(bootsId);
        tracker.uploaded(legsId);
        tracker.echoPending = false;
    }

    // 在连接关闭前固定集成服和玩家身份，服务端任务不再读取客户端当前世界
    void submitFinal(Minecraft mc, DirtyShoeEngine engine, MinecraftServer server) throws IOException {
        UUID playerId = mc.player.getUUID();

        flush(mc, engine, false, bytes -> {
            server.execute(() -> {
                DirtyShoeServer adapter = DirtyShoeServer.get(server);

                if (adapter != null) adapter.core.onFinalPlayerSync(playerId, bytes);
            });
            return true;
        });
    }
}
