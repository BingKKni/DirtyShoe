package io.github.bingkkni.dirtyshoe;

import java.util.Map;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.common.SidedProxy;
import net.minecraftforge.fml.common.event.*;
import net.minecraftforge.fml.common.network.NetworkCheckHandler;
import net.minecraftforge.fml.relauncher.Side;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.fml.common.FMLCommonHandler;

@Mod(modid = "dirtyshoe", name = "DirtyShoe", version = "1.0.1", acceptedMinecraftVersions = "[1.8.9]")
public final class DirtyShoeMod {
    @SidedProxy(clientSide = "io.github.bingkkni.dirtyshoe.PhysicalClientBootstrap", serverSide = "io.github.bingkkni.dirtyshoe.CommonProxy")
    public static CommonProxy proxy;
    @NetworkCheckHandler
    public boolean checkModLists(Map<String, String> mods, Side remoteSide) {
        if (remoteSide == Side.CLIENT) return mods.containsKey("dirtyshoe");
        return true;
    }
    @Mod.EventHandler public void preInit(FMLPreInitializationEvent event) {
        DirtyShoeNetwork.init();
        DirtyShoeServer.Events events = new DirtyShoeServer.Events();
        MinecraftForge.EVENT_BUS.register(events);
        FMLCommonHandler.instance().bus().register(events);
        if (event.getSide().isClient()) proxy.preInit(event);
    }
    @Mod.EventHandler public void init(FMLInitializationEvent event) { if (event.getSide().isClient()) proxy.init(event); }
    @Mod.EventHandler public void postInit(FMLPostInitializationEvent event) { if (event.getSide().isClient()) proxy.postInit(event); }
    @Mod.EventHandler public void starting(FMLServerStartingEvent event) { DirtyShoeServer.start(event.getServer()); }
    @Mod.EventHandler public void stopping(FMLServerStoppingEvent event) { DirtyShoeServer.stop(); }
}
