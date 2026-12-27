package io.github.bingkkni.dirtyshoe.client;

import io.github.bingkkni.dirtyshoe.core.protocol.DirtyShoeProtocol;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;

// 根据本机协议与服务端协议的先后关系构造原版聊天提示
final class ProtocolWarning {
    // 下载页仅允许替换游戏版本查询参数
    private static final class Const {
        private static final String FILES_URL = "https://www.curseforge.com/minecraft/mc-mods/dirtyshoe/files/all?page=1&pageSize=20&version=%s&showAlphaFiles=hide"; // 固定的模组文件列表

        private Const() {}
    }

    private ProtocolWarning() {}

    // 对本机游戏版本单独编码，避免特殊字符改变查询参数或片段
    static String downloadUrl(String minecraftVersion) {
        return Const.FILES_URL.formatted(URLEncoder.encode(minecraftVersion, StandardCharsets.UTF_8));
    }

    // 仅客户端较旧时附加可交互的下载文本，协议相同时不产生消息
    static Component message(int serverProtocol) {
        // 直接比较避免对端传入极值时差值溢出
        int order = Integer.compare(DirtyShoeProtocol.Const.PROTOCOL_VERSION, serverProtocol);
        Component hover;
        Component link;

        if (order == 0) return null;
        if (order > 0) return Component.translatable("dirtyshoe.protocol.client_newer").withStyle(ChatFormatting.RED);
        hover = Component.translatable("dirtyshoe.protocol.hover").withStyle(ChatFormatting.GREEN);
        link = Component.translatable("dirtyshoe.protocol.download").withStyle(ChatFormatting.YELLOW)
            .withStyle(style -> ProtocolEvents.withDownload(style, downloadUrl(ProtocolEvents.minecraftVersion()), hover));
        return Component.translatable("dirtyshoe.protocol.client_older").withStyle(ChatFormatting.RED).append(link);
    }
}
