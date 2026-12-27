package io.github.bingkkni.dirtyshoe.server;

import io.github.bingkkni.dirtyshoe.core.server.ServerI18n;
import io.github.bingkkni.dirtyshoe.core.storage.DirtyShoeConfig;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

// 验证服务端独立提交配置和消息的边界
class ServerAdapterTest {
    // 消息损坏不阻断物理更新，配置损坏不丢失已生效的数值
    @Test
    void reloadFiles(@TempDir Path dir) throws IOException {
        Path rules = dir.resolve(DirtyShoeConfig.Const.FILE_NAME);
        Path messages = dir.resolve("dirtyshoe_messages.json");
        DirtyShoeConfig config = new DirtyShoeConfig();
        List<ServerI18n> published = new ArrayList<>();
        List<Throwable> warnings = new ArrayList<>();

        config.save(dir);
        assertTrue(ServerAdapter.reloadFiles(dir, config, published::add, (text, error) -> warnings.add(error)));
        assertTrue(warnings.isEmpty());
        Files.writeString(messages, "{");
        Files.writeString(rules, "{\"armorCheck\":false}");
        assertFalse(ServerAdapter.reloadFiles(dir, config, published::add, (text, error) -> warnings.add(error)));
        assertFalse(config.armorCheck);
        assertEquals(1, published.size());
        Files.writeString(messages, "{}");
        Files.writeString(rules, "{");
        assertFalse(ServerAdapter.reloadFiles(dir, config, published::add, (text, error) -> warnings.add(error)));
        assertFalse(config.armorCheck);
        assertEquals(2, published.size());
        assertEquals(2, warnings.size());
    }
}
