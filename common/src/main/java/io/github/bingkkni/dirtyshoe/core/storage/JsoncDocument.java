package io.github.bingkkni.dirtyshoe.core.storage;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

// 严格迭代解析配置并记录原文本区间，编辑时保留区间外的用户注释
final class JsoncDocument {
    private static final Gson GSON = new Gson(); // 字符串转义与标量编码器

    // 按字段所在深度提供双语说明
    interface Description {
        // 返回当前字段的英文和中文说明
        String[] describe(String key, String parent, int depth);
    }

    // 容器解析状态
    private static final class State {
        static final int KEY_OR_END = 0; // 对象首键或结束
        static final int COLON = 1; // 键后冒号
        static final int VALUE = 2; // 对象值
        static final int COMMA_OR_END = 3; // 对象分隔或结束
        static final int KEY = 4; // 必须存在的对象键
        static final int ITEM_OR_END = 5; // 数组首项或结束
        static final int ARRAY_COMMA = 6; // 数组分隔或结束
        static final int ITEM = 7; // 必须存在的数组项
        static final int MAX_DEPTH = 128; // 配置容器嵌套上限，保护后续通用对象转换

        private State() {}
    }

    // 对象成员和值的精确区间
    private static final class Node {
        int start;
        int lineStart;
        int indentEnd;
        int end;
        int keyStart;
        int keyEnd;
        int comma = -1;
        JsonElement value;
        final Map<String, Node> members = new LinkedHashMap<>();
        final List<Node> elements = new ArrayList<>();

        // 固定值的起点与容器内容
        Node(int start, JsonElement value) {
            this.start = start;
            this.value = value;
        }
    }

    // 显式栈替代递归下降
    private static final class Frame {
        int state;
        int keyStart;
        int keyEnd;
        String key;
        Node last;
        final Node node;

        // 按容器类型选择起始状态
        Frame(Node node) {
            this.node = node;
            state = node.value.isJsonObject() ? State.KEY_OR_END : State.ITEM_OR_END;
        }
    }

    // 单次编辑及对象比较任务
    private record Edit(int start, int end, String text) {}

    // 待比较的对象与目标值
    private record Update(Node node, JsonObject target, String parent, int depth) {}

    // 待格式化的新增值及其缩进
    private record Render(JsonElement value, String indent, String parent, int depth) {}

    private int cursor;
    private int lineStart;
    private int indentEnd;
    private final String text;
    private final Node root;

    // 在同一份文本上完成严格语法解析和定位
    JsoncDocument(String text) throws IOException {
        this.text = text;
        root = parse();
        if (!root.value.isJsonObject()) throw invalid();
    }

    // 返回已经通过语法校验的根对象
    JsonObject values() {
        return root.value.getAsJsonObject();
    }

    // 仅允许标准空白与斜杠注释
    private void space() throws IOException {
        int end;
        char next;

        while (cursor < text.length()) {
            next = text.charAt(cursor);
            if (next == ' ' || next == '\t' || next == '\r' || next == '\n') {
                cursor++;
                if (next == '\n') {
                    lineStart = cursor;
                    indentEnd = cursor;
                } else if (indentEnd == cursor - 1 && (next == ' ' || next == '\t')) indentEnd = cursor;
            } else if (text.startsWith("//", cursor)) {
                while (cursor < text.length() && text.charAt(cursor) != '\n' && text.charAt(cursor) != '\r') cursor++;
            } else if (text.startsWith("/*", cursor)) {
                end = text.indexOf("*/", cursor + 2);
                if (end < 0) throw invalid();
                while (cursor < end + 2) {
                    next = text.charAt(cursor++);
                    if (next == '\n') {
                        lineStart = cursor;
                        indentEnd = cursor;
                    } else if (indentEnd == cursor - 1 && (next == ' ' || next == '\t')) indentEnd = cursor;
                }
            } else return;
        }
    }

    // 字符串逐字符校验，长字符串不消耗调用栈
    private String string() throws IOException {
        int start = cursor++;
        char next;
        char hex;

        while (cursor < text.length()) {
            next = text.charAt(cursor++);
            if (next == '"') return GSON.fromJson(text.substring(start, cursor), String.class);
            if (next < ' ') throw invalid();
            if (next != '\\') continue;
            if (cursor >= text.length()) throw invalid();
            next = text.charAt(cursor++);
            if (next == 'u') {
                for (int digit = 0; digit < 4; digit++) {
                    if (cursor >= text.length()) throw invalid();
                    hex = text.charAt(cursor++);
                    if (!(hex >= '0' && hex <= '9' || hex >= 'a' && hex <= 'f' || hex >= 'A' && hex <= 'F')) throw invalid();
                }
            } else if ("\"\\/bfnrt".indexOf(next) < 0) throw invalid();
        }
        throw invalid();
    }

    // 数字只接受标准十进制语法且禁止非有限值
    private JsonElement number() throws IOException {
        int start = cursor;
        BigDecimal value;

        if (take('-') && cursor >= text.length()) throw invalid();
        if (!take('0')) digits();
        if (take('.')) digits();
        if (take('e') || take('E')) {
            if (!take('+')) take('-');
            digits();
        }
        try {
            value = new BigDecimal(text.substring(start, cursor));
        } catch (NumberFormatException ex) {
            throw invalid();
        }
        if (!Double.isFinite(value.doubleValue())) throw invalid();
        return new JsonPrimitive(value);
    }

    // 消费至少一个数字
    private void digits() throws IOException {
        int start = cursor;

        while (cursor < text.length() && text.charAt(cursor) >= '0' && text.charAt(cursor) <= '9') cursor++;
        if (cursor == start) throw invalid();
    }

    // 精确消费单字符符号
    private boolean take(char token) {
        if (cursor >= text.length() || text.charAt(cursor) != token) return false;
        cursor++;
        return true;
    }

    // 构造统一的非法配置异常
    private IOException invalid() {
        return new IOException("Invalid JSONC at " + cursor);
    }

    // 标量立即解析，容器压栈后由主循环推进
    private Node value(Deque<Frame> frames) throws IOException {
        int start = cursor;
        Node node;
        JsonElement value;

        if (take('{')) value = new JsonObject();
        else if (take('[')) value = new JsonArray();
        else if (cursor < text.length() && text.charAt(cursor) == '"') value = new JsonPrimitive(string());
        else if (text.startsWith("true", cursor)) { cursor += 4; value = new JsonPrimitive(true); }
        else if (text.startsWith("false", cursor)) { cursor += 5; value = new JsonPrimitive(false); }
        else if (text.startsWith("null", cursor)) { cursor += 4; value = JsonNull.INSTANCE; }
        else value = number();
        node = new Node(start, value);
        node.lineStart = lineStart;
        node.indentEnd = indentEnd;
        node.end = cursor;
        if (value.isJsonObject() || value.isJsonArray()) {
            if (frames.size() >= State.MAX_DEPTH) throw invalid();
            frames.push(new Frame(node));
        }
        return node;
    }

    // 使用有限状态机拒绝重复键、尾逗号与根对象后的尾随内容
    private Node parse() throws IOException {
        Deque<Frame> frames = new ArrayDeque<>();
        Frame frame;
        Node result;
        Node child;

        space();
        result = value(frames);
        while (!frames.isEmpty()) {
            space();
            frame = frames.peek();
            switch (frame.state) {
                case State.KEY_OR_END, State.KEY -> {
                    if (frame.state == State.KEY_OR_END && take('}')) {
                        frame.node.end = cursor;
                        frames.pop();
                        continue;
                    }
                    frame.keyStart = cursor;
                    if (cursor >= text.length() || text.charAt(cursor) != '"') throw invalid();
                    frame.key = string();
                    frame.keyEnd = cursor;
                    if (frame.node.members.containsKey(frame.key)) throw invalid();
                    frame.state = State.COLON;
                }
                case State.COLON -> {
                    if (!take(':')) throw invalid();
                    frame.state = State.VALUE;
                }
                case State.VALUE -> {
                    child = value(frames);
                    child.keyStart = frame.keyStart;
                    child.keyEnd = frame.keyEnd;
                    frame.node.members.put(frame.key, child);
                    frame.node.value.getAsJsonObject().add(frame.key, child.value);
                    frame.last = child;
                    frame.state = State.COMMA_OR_END;
                }
                case State.COMMA_OR_END -> {
                    if (take('}')) {
                        frame.node.end = cursor;
                        frames.pop();
                    } else {
                        frame.last.comma = cursor;
                        if (!take(',')) throw invalid();
                        frame.state = State.KEY;
                    }
                }
                case State.ITEM_OR_END, State.ITEM -> {
                    if (frame.state == State.ITEM_OR_END && take(']')) {
                        frame.node.end = cursor;
                        frames.pop();
                    } else {
                        child = value(frames);
                        frame.node.elements.add(child);
                        frame.node.value.getAsJsonArray().add(child.value);
                        frame.last = child;
                        frame.state = State.ARRAY_COMMA;
                    }
                }
                case State.ARRAY_COMMA -> {
                    if (take(']')) {
                        frame.node.end = cursor;
                        frames.pop();
                    } else {
                        frame.last.comma = cursor;
                        if (!take(',')) throw invalid();
                        frame.state = State.ITEM;
                    }
                }
                default -> throw invalid();
            }
        }
        space();
        if (cursor != text.length()) throw invalid();
        return result;
    }

    // 根据对象所在行保留用户缩进
    private String indent(Node node) {
        return text.substring(node.lineStart, node.indentEnd);
    }

    // 新增对象的每个字段附带双语说明，显式栈避免深层对象递归
    private static String render(JsonElement value, String indent, String parent, int depth, Description description) {
        Deque<Object> pending = new ArrayDeque<>();
        List<Map.Entry<String, JsonElement>> entries;
        Object item;
        Render task;
        String prefix;
        String[] notes;
        StringBuilder output = new StringBuilder();

        pending.push(new Render(value, indent, parent, depth));
        while (!pending.isEmpty()) {
            item = pending.pop();
            if (item instanceof String literal) {
                output.append(literal);
                continue;
            }
            task = (Render) item;
            if (!task.value.isJsonObject() || task.value.getAsJsonObject().size() == 0) {
                output.append(GSON.toJson(task.value));
                continue;
            }
            entries = new ArrayList<>(task.value.getAsJsonObject().entrySet());
            prefix = task.indent + "  ";
            output.append("{\n");
            pending.push(task.indent + "}");
            for (int index = entries.size() - 1; index >= 0; index--) {
                notes = description.describe(entries.get(index).getKey(), task.parent, task.depth);
                pending.push(index + 1 < entries.size() ? ",\n" : "\n");
                pending.push(new Render(entries.get(index).getValue(), prefix, entries.get(index).getKey(), task.depth + 1));
                pending.push(prefix + "// " + notes[0] + "\n" + prefix + "// " + notes[1] + "\n"
                    + prefix + GSON.toJson(entries.get(index).getKey()) + ": ");
            }
        }
        return output.toString();
    }

    // 逐对象比较，仅替换变化的值、删除成员或追加缺失成员
    String update(JsonObject target, Description description) {
        int offset = 0;
        Deque<Update> pending = new ArrayDeque<>();
        List<Edit> edits = new ArrayList<>();
        Set<String> retained;
        Map<Node, Integer> retainedNodes;
        Update task;
        Node node;
        JsonElement next;
        String key;
        String prefix;
        String[] notes;
        StringBuilder additions;
        StringBuilder output;

        pending.push(new Update(root, target, "", 0));
        while (!pending.isEmpty()) {
            task = pending.pop();
            retained = new HashSet<>();
            retainedNodes = new IdentityHashMap<>();
            for (var entry : task.node.members.entrySet()) {
                node = entry.getValue();
                key = entry.getKey();
                next = task.target.get(key);
                if (next == null && task.depth == 1 && task.parent.equals("blockTags") && !key.startsWith("#")
                        && !task.node.members.containsKey("#" + key) && task.target.has("#" + key)) {
                    key = "#" + key;
                    next = task.target.get(key);
                    edits.add(new Edit(node.keyStart, node.keyEnd, GSON.toJson(key)));
                }
                if (next == null) edits.add(new Edit(node.keyStart, node.end, ""));
                else {
                    retained.add(key);
                    retainedNodes.put(node, retainedNodes.size());
                    if (node.value.isJsonObject() && next.isJsonObject()) pending.push(new Update(node, next.getAsJsonObject(), key, task.depth + 1));
                    else if (node.value.isJsonArray() && next.isJsonArray()) updateArray(node, next.getAsJsonArray(), edits);
                    else if (!next.equals(node.value)) edits.add(new Edit(node.start, node.end, GSON.toJson(next)));
                }
            }
            for (var entry : task.node.members.entrySet()) {
                node = entry.getValue();
                if (node.comma >= 0 && (!retainedNodes.containsKey(node) || retainedNodes.get(node) == retainedNodes.size() - 1)) {
                    edits.add(new Edit(node.comma, node.comma + 1, ""));
                }
            }
            additions = new StringBuilder();
            prefix = indent(task.node) + "  ";
            for (var entry : task.target.entrySet()) {
                if (retained.contains(entry.getKey())) continue;
                if (!retained.isEmpty() || additions.length() > 0) additions.append(',');
                notes = description.describe(entry.getKey(), task.parent, task.depth);
                additions.append('\n').append(prefix).append("// ").append(notes[0]).append('\n')
                    .append(prefix).append("// ").append(notes[1]).append('\n').append(prefix)
                    .append(GSON.toJson(entry.getKey())).append(": ").append(render(entry.getValue(), prefix, entry.getKey(), task.depth + 1, description));
            }
            if (additions.length() > 0) edits.add(new Edit(task.node.end - 1, task.node.end - 1,
                additions.append('\n').append(indent(task.node)).toString()));
        }
        edits.sort(Comparator.comparingInt(Edit::start));
        output = new StringBuilder();
        for (Edit edit : edits) {
            output.append(text, offset, edit.start).append(edit.text);
            offset = edit.end;
        }
        output.append(text, offset, text.length());
        return output.toString();
    }

    // 按值匹配保留数组元素的原文，逗号独立编辑以保住行尾与行间注释
    private void updateArray(Node array, JsonArray target, List<Edit> edits) {
        int count;
        Map<JsonElement, Integer> desired = new HashMap<>();
        Map<JsonElement, Integer> kept = new HashMap<>();
        Set<Node> retainedSet = Collections.newSetFromMap(new IdentityHashMap<>());
        List<Node> retained = new ArrayList<>();
        String prefix = indent(array) + "  ";
        StringBuilder additions = new StringBuilder();

        for (JsonElement value : target) desired.merge(value, 1, Integer::sum);
        for (Node element : array.elements) {
            count = desired.getOrDefault(element.value, 0);
            if (count > 0) {
                desired.put(element.value, count - 1);
                kept.merge(element.value, 1, Integer::sum);
                retained.add(element);
                retainedSet.add(element);
            } else edits.add(new Edit(element.start, element.end, ""));
        }
        for (Node element : array.elements) {
            if (element.comma >= 0 && (!retainedSet.contains(element) || element == retained.get(retained.size() - 1))) {
                edits.add(new Edit(element.comma, element.comma + 1, ""));
            }
        }
        for (JsonElement value : target) {
            count = kept.getOrDefault(value, 0);
            if (count > 0) {
                kept.put(value, count - 1);
                continue;
            }
            if (!retained.isEmpty() || additions.length() > 0) additions.append(',');
            additions.append('\n').append(prefix).append(GSON.toJson(value));
        }
        if (additions.length() > 0) edits.add(new Edit(array.end - 1, array.end - 1,
            additions.append('\n').append(indent(array)).toString()));
    }
}
