package cn.genesis.editor.util;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.List;
import java.util.Map;

/** 统一的 JSON 工具：Jackson 单例、容错反序列化、常用转换。 */
public final class Json {
    private Json() {}

    public static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(SerializationFeature.FAIL_ON_EMPTY_BEANS, false)
            .setSerializationInclusion(JsonInclude.Include.NON_NULL);

    public static String write(Object value) {
        try {
            return MAPPER.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new JsonException("JSON 序列化失败", e);
        }
    }

    public static String pretty(Object value) {
        try {
            return MAPPER.writerWithDefaultPrettyPrinter().writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new JsonException("JSON 序列化失败", e);
        }
    }

    public static <T> T read(String json, Class<T> type) {
        try {
            return MAPPER.readValue(json, type);
        } catch (JsonProcessingException e) {
            throw new JsonException("JSON 解析失败: " + e.getOriginalMessage(), e);
        }
    }

    public static JsonNode tree(String json) {
        try {
            return MAPPER.readTree(json);
        } catch (JsonProcessingException e) {
            throw new JsonException("JSON 解析失败: " + e.getOriginalMessage(), e);
        }
    }

    public static JsonNode treeOrNull(String json) {
        try {
            return json == null ? null : MAPPER.readTree(json);
        } catch (Exception e) {
            return null;
        }
    }

    public static ObjectNode obj() { return MAPPER.createObjectNode(); }
    public static ArrayNode arr() { return MAPPER.createArrayNode(); }

    public static ObjectNode obj(Object... kv) {
        ObjectNode n = MAPPER.createObjectNode();
        for (int i = 0; i + 1 < kv.length; i += 2) {
            String k = String.valueOf(kv[i]);
            Object v = kv[i + 1];
            if (v == null) n.putNull(k);
            else if (v instanceof String s) n.put(k, s);
            else if (v instanceof Integer i2) n.put(k, i2);
            else if (v instanceof Long l) n.put(k, l);
            else if (v instanceof Double d) n.put(k, d);
            else if (v instanceof Boolean b) n.put(k, b);
            else if (v instanceof JsonNode jn) n.set(k, jn);
            else n.putPOJO(k, v);
        }
        return n;
    }

    public static String toJson(Map<String, ?> map) { return write(map); }

    public static <T> List<T> readList(String json, Class<T> type) {
        try {
            return MAPPER.readValue(json, MAPPER.getTypeFactory().constructCollectionType(List.class, type));
        } catch (JsonProcessingException e) {
            throw new JsonException("JSON 解析失败: " + e.getOriginalMessage(), e);
        }
    }

    /** JSON 序列化异常（受检异常包装为运行时异常，便于桥接层统一处理）。 */
    public static class JsonException extends RuntimeException {
        public JsonException(String msg, Throwable cause) { super(msg, cause); }
    }
}
