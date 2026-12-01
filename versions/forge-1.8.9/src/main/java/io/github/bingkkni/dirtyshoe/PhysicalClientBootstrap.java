package io.github.bingkkni.dirtyshoe;

import net.minecraftforge.fml.common.event.*;
public final class PhysicalClientBootstrap extends CommonProxy {
    private final DirtyShoeClient client = new DirtyShoeClient();
    @Override public void preInit(FMLPreInitializationEvent event) { client.preInit(event); }
    @Override public void init(FMLInitializationEvent event) { client.init(event); }
    @Override public void postInit(FMLPostInitializationEvent event) { client.postInit(event); }
}
