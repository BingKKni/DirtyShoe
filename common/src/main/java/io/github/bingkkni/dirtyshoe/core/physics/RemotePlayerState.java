package io.github.bingkkni.dirtyshoe.core.physics;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import java.util.Arrays;

// 远端玩家的独立视觉脏污缓存，仅用于渲染展示，不参与本地模拟或存盘
public final class RemotePlayerState {
    public final SoilState soil = new SoilState(0L);
    private final SoilLayer bootsLayer = new SoilLayer();
    private final SoilLayer leggingsLayer = new SoilLayer();
    private int absentTicks;
    public int wetParticleLevel;
    public String bootsId;
    public String leggingsId;

    // 根据首次收到的远端视觉包构造远端玩家渲染状态
    public RemotePlayerState(DirtyShoeProtocol.RemoteVisual visual) {
        update(visual);
    }

    // 仅实体出现才重置缺席计时，重复视觉包不能延长滞留时间
    public boolean expired(boolean present, int graceTicks) {
        // 累计连续缺席的客户端刻数
        absentTicks = present ? 0 : absentTicks + 1;
        return absentTicks >= graceTicks;
    }

    // 按最新同步包就地刷新远端皮肤与护甲脏污缓存
    public void update(DirtyShoeProtocol.RemoteVisual visual) {
        wetParticleLevel = visual.wetParticleLevel();
        soil.armorCheck = visual.armorCheck();
        soil.inner.copyVisualIfChanged(visual.innerVisual());
        soil.outer.copyVisualIfChanged(visual.outerVisual());
        bootsId = updateArmor(bootsId, visual.bootsId(), bootsLayer, visual.bootsVisual(), true);
        leggingsId = updateArmor(leggingsId, visual.leggingsId(), leggingsLayer, visual.leggingsVisual(), false);
    }

    // 更新单个护甲槽位的视觉缓存，换件时重置占位底色防止旧透明遮罩残留
    private String updateArmor(String currentId, String nextId, SoilLayer buffer, SoilLayer incoming, boolean boots) {
        if (nextId == null || incoming == null) {
            if (!buffer.isEmpty()) buffer.clear();
            if (boots) soil.boots = null;
            else soil.leggings = null;
            return null;
        }
        if (!nextId.equals(currentId)) {
            buffer.clear();
            buffer.sampled = false;
            Arrays.fill(buffer.original, SoilLayer.Const.DEFAULT_ORIGINAL_ARGB);
        }
        buffer.copyVisualIfChanged(incoming);
        if (boots) soil.boots = buffer;
        else soil.leggings = buffer;
        return nextId;
    }
}
