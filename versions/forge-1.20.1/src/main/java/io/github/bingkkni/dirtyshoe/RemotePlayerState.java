package io.github.bingkkni.dirtyshoe;

import io.github.bingkkni.dirtyshoe.core.*;

/** Detached visual state; never participates in local simulation or persistence. */
public final class RemotePlayerState {
    public final SoilState soil = new SoilState(0);
    public final String bootsId, leggingsId;
    public RemotePlayerState(DirtyShoeProtocol.RemoteVisual visual) {
        soil.inner.copyFrom(visual.innerVisual); soil.outer.copyFrom(visual.outerVisual);
        soil.armorCheck = visual.armorCheck;
        soil.boots = visual.bootsVisual; soil.leggings = visual.leggingsVisual;
        bootsId = visual.bootsId; leggingsId = visual.leggingsId;
    }
}
