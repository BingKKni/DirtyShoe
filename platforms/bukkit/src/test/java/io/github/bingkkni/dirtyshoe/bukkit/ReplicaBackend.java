package io.github.bingkkni.dirtyshoe.bukkit;

import de.bwaldvogel.mongo.backend.memory.MemoryBackend;
import de.bwaldvogel.mongo.bson.Document;
import io.netty.channel.Channel;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

// 向真实驱动声明单成员副本集，仅模拟事务命令和写冲突响应
final class ReplicaBackend extends MemoryBackend {
    final List<String> commands = new CopyOnWriteArrayList<>();
    volatile boolean conflict;

    // 保留内存服务的查询和更新逻辑，在护甲更新落库前注入冲突
    @Override
    public Document handleCommand(Channel channel, String database, String command, Document query) {
        String host;
        String collection;
        Document reply;

        if (command.equalsIgnoreCase("isMaster") || command.equalsIgnoreCase("hello")) {
            host = "127.0.0.1:" + ((InetSocketAddress) channel.localAddress()).getPort();
            reply = super.handleCommand(channel, database, command, query);
            return reply.append("setName", "rs").append("hosts", List.of(host)).append("primary", host)
                    .append("logicalSessionTimeoutMinutes", 30).append("maxWireVersion", 13);
        }
        if (command.equalsIgnoreCase("endSessions")) return new Document("ok", 1);
        if (Boolean.FALSE.equals(query.get("autocommit"))) {
            if (command.equals("commitTransaction") || command.equals("abortTransaction")) {
                commands.add(command);
                return new Document("ok", 1);
            }
            collection = query.get(command).toString();
            commands.add(command + " " + collection);
            if (conflict && collection.equals("dirtyshoe_armor")) {
                return new Document("ok", 0).append("code", 112).append("errmsg", "write conflict")
                        .append("errorLabels", List.of("TransientTransactionError"));
            }
        }
        return super.handleCommand(channel, database, command, query);
    }
}
