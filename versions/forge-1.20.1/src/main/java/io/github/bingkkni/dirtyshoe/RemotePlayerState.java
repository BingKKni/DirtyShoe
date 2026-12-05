package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;
import java.util.Arrays;

/** Detached visual state updated in-place; never participates in local simulation or persistence. */
public final class RemotePlayerState {
    public final SoilState soil = new SoilState(0);
    private final SoilLayer bootsBuffer = new SoilLayer();
    private final SoilLayer leggingsBuffer = new SoilLayer();
    public String bootsId, leggingsId;

    public RemotePlayerState(DirtyShoeProtocol.RemoteVisual visual) {
        update(visual);
    }

    public void update(DirtyShoeProtocol.RemoteVisual visual) {
        soil.armorCheck = visual.armorCheck;
        soil.inner.copyVisualIfChanged(visual.innerVisual);
        soil.outer.copyVisualIfChanged(visual.outerVisual);
        bootsId = updateArmor(bootsId, visual.bootsId, bootsBuffer, visual.bootsVisual, true);
        leggingsId = updateArmor(leggingsId, visual.leggingsId, leggingsBuffer, visual.leggingsVisual, false);
    }

    private String updateArmor(String currentId, String nextId, SoilLayer buffer, SoilLayer incoming, boolean boots) {
        if (nextId == null || incoming == null) {
            if (boots) soil.boots = null;
            else soil.leggings = null;
            return null;
        }
        if (!nextId.equals(currentId)) {
            buffer.clear();
            Arrays.fill(buffer.original, 0xffb6a58d);
        }
        buffer.copyVisualIfChanged(incoming);
        if (boots) soil.boots = buffer;
        else soil.leggings = buffer;
        return nextId;
    }
}
