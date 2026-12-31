package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.client.compat.extragore.BloodCommands;
import io.github.bingkkni.dirtyshoe.client.compat.extragore.ExtraGoreBridge;
import io.github.bingkkni.dirtyshoe.network.ClientPacketDispatch;
import net.minecraft.client.Minecraft;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterClientCommandsEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.GameShuttingDownEvent;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.loading.FMLPaths;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

// Forge 1.20.1 物理客户端生命周期适配
public final class DirtyShoeClient {
    public static final Logger LOG = LoggerFactory.getLogger("DirtyShoe"); // 客户端日志记录器
    private static GroundRules rules;
    private static final PlaySessions SESSIONS = new PlaySessions(() -> new DirtyShoeEngine(rules), LOG); // 按 PLAY 隔离的游戏会话

    private DirtyShoeClient() {}

    // 主菜单尚未创建会话时仍可编辑本地规则
    public static GroundRules configRules() {
        return rules;
    }

    // 获取当前游戏会话的引擎
    public static DirtyShoeEngine engine() {
        return SESSIONS.engine();
    }

    // 集成服与服务端已接管环境让位给服务端指令树
    public static boolean shouldUseClientCommands() {
        Minecraft client = Minecraft.getInstance();

        if (client == null || client.getSingleplayerServer() != null) return false;
        return engine() == null || !engine().session.isServerHandled();
    }

    // 死亡重生仅重置单边模式的皮肤脏污和气候
    public static void onRespawnAfterDeath() {
        SESSIONS.respawn();
    }

    // 在客户端主线程安全销毁当前引擎和动态贴图
    public static void reset(String reason) {
        SESSIONS.reset(reason);
    }

    // 在 Extra Gore 默认优先级 tick 结束后推进纯客户端独立血渍采样
    private static void tickBloodCompat(Minecraft mc) {
        DirtyShoeEngine engine = SESSIONS.engine();

        if (engine != null) engine.blood.tick(mc);
    }

    // 加载地表规则、挂接收包分发并向 Forge 事件总线注册客户端事件监听
    public static void init() {
        rules = new GroundRules(FMLPaths.CONFIGDIR.get(), LOG);
        ExtraGoreBridge.init();
        DirtyCommands.setExtension(BloodCommands.EXTENSION);
        ClientPacketDispatch.register(SESSIONS::receive);
        MinecraftForge.EVENT_BUS.addListener((GameShuttingDownEvent event) -> reset("client stopping"));
        MinecraftForge.EVENT_BUS.addListener((TagsUpdatedEvent event) -> Minecraft.getInstance().execute(rules::invalidateCache));
        MinecraftForge.EVENT_BUS.addListener((RegisterClientCommandsEvent event) ->
            event.getDispatcher().register(DirtyCommands.buildCommandTree()));
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn event) -> SESSIONS.join(event.getConnection()));
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut event) -> SESSIONS.disconnected(event.getConnection()));
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ClientTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END) SESSIONS.tick(Minecraft.getInstance());
        });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, (TickEvent.ClientTickEvent event) -> {
            if (event.phase == TickEvent.Phase.END) tickBloodCompat(Minecraft.getInstance());
        });
        LOG.info("物理灰尘 / DirtyShoe initialized for Forge 1.20.1");
    }
}
