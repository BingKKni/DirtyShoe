package io.github.bingkkni.dirtyshoe.client;

import net.minecraft.SharedConstants;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;

// 适配 1.20.1 和 1.21.1 的游戏版本与聊天事件接口
final class ProtocolEvents {
    private ProtocolEvents() {}

    // 读取正在运行的客户端游戏版本
    static String minecraftVersion() {
        return SharedConstants.getCurrentVersion().getName();
    }

    // 仅附加原版事件，由玩家点击后交给游戏处理网址
    static Style withDownload(Style style, String url, Component hover) {
        return style.withClickEvent(new ClickEvent(ClickEvent.Action.OPEN_URL, url))
            .withHoverEvent(new HoverEvent(HoverEvent.Action.SHOW_TEXT, hover));
    }
}
