package io.github.bingkkni.dirtyshoe;

import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;

@Mod("dirtyshoe")
public final class DirtyShoeMod {
    public DirtyShoeMod(IEventBus modBus) {
        modBus.addListener(DirtyShoeNetwork::register);
        DirtyShoeServer.register(NeoForge.EVENT_BUS);
    }
}
