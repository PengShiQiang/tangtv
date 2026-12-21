package com.github.catvod.utils;

import android.text.TextUtils;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonReader;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class Json {

    public static JsonElement parse(String json) {
        try {
            return JsonParser.parseString(json);
        } catch (Throwable e) {
            try {
                return new JsonParser().parse(json);
            } catch (Throwable ignored) {
                return parseLenient(json);
            }
        }
    }

    /**
     * 兼容第三方源里常见的脏 JSON：UTF-8 BOM、注释、尾随逗号、字符串里的裸换行/制表符等。
     */
    private static JsonElement parseLenient(String json) {
        String cleaned = sanitize(json);
        JsonReader reader = new JsonReader(new StringReader(cleaned));
        reader.setLenient(true);
        return JsonParser.parseReader(reader);
    }

    private static String sanitize(String json) {
        if (json == null) return "";
        if (!json.isEmpty() && json.charAt(0) == '\uFEFF') json = json.substring(1);
        StringBuilder out = new StringBuilder(json.length());
        boolean inString = false;
        boolean escape = false;
        int length = json.length();
        for (int i = 0; i < length; i++) {
            char c = json.charAt(i);
            if (inString) {
                if (escape) {
                    out.append(c);
                    escape = false;
                } else if (c == '\\') {
                    out.append(c);
                    escape = true;
                } else if (c == '"') {
                    out.append(c);
                    inString = false;
                } else if (c == '\n') {
                    out.append("\\n");
                } else if (c == '\r') {
                    out.append("\\r");
                } else if (c == '\t') {
                    out.append("\\t");
                } else if (c < 0x20) {
                    out.append(String.format("\\u%04x", (int) c));
                } else {
                    out.append(c);
                }
                continue;
            }
            if (c == '"') {
                inString = true;
                out.append(c);
            } else if (c == '/' && i + 1 < length && json.charAt(i + 1) == '/') {
                i += 2;
                while (i < length && json.charAt(i) != '\n') i++;
                if (i < length) out.append('\n');
            } else if (c == '/' && i + 1 < length && json.charAt(i + 1) == '*') {
                i += 2;
                while (i + 1 < length && !(json.charAt(i) == '*' && json.charAt(i + 1) == '/')) i++;
                i++;
            } else if (c == ',') {
                int next = i + 1;
                while (next < length) {
                    char n = json.charAt(next);
                    if (n == ' ' || n == '\t' || n == '\r' || n == '\n') {
                        next++;
                    } else if (n == '/' && next + 1 < length && json.charAt(next + 1) == '/') {
                        next += 2;
                        while (next < length && json.charAt(next) != '\n') next++;
                    } else if (n == '/' && next + 1 < length && json.charAt(next + 1) == '*') {
                        next += 2;
                        while (next + 1 < length && !(json.charAt(next) == '*' && json.charAt(next + 1) == '/')) next++;
                        next += 2;
                    } else {
                        break;
                    }
                }
                if (next < length && (json.charAt(next) == '}' || json.charAt(next) == ']')) {
                    // 丢弃尾随逗号
                } else {
                    out.append(c);
                }
            } else {
                out.append(c);
            }
        }
        return out.toString();
    }

    public static boolean isObj(String text) {
        try {
            if (TextUtils.isEmpty(text)) return false;
            new JSONObject(text);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isArray(String text) {
        try {
            if (TextUtils.isEmpty(text)) return false;
            new JSONArray(text);
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    public static boolean isEmpty(JsonObject obj, String key) {
        if (!obj.has(key)) return true;
        JsonElement element = obj.get(key);
        if (element.isJsonNull()) return true;
        if (element.isJsonArray()) return element.getAsJsonArray().isEmpty();
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isString()) return element.getAsString().trim().isEmpty();
        return true;
    }

    public static String safeString(JsonObject obj, String key) {
        try {
            return obj.getAsJsonPrimitive(key).getAsString().trim();
        } catch (Exception e) {
            return "";
        }
    }

    public static List<String> safeListString(JsonObject obj, String key) {
        List<String> result = new ArrayList<>();
        if (!obj.has(key)) return result;
        if (obj.get(key).isJsonObject()) result.add(safeString(obj, key));
        else for (JsonElement opt : obj.getAsJsonArray(key)) result.add(opt.getAsString());
        return result;
    }

    public static List<JsonElement> safeListElement(JsonObject obj, String key) {
        List<JsonElement> result = new ArrayList<>();
        if (!obj.has(key)) return result;
        if (obj.get(key).isJsonObject()) result.add(obj.get(key).getAsJsonObject());
        else for (JsonElement opt : obj.getAsJsonArray(key)) result.add(opt.getAsJsonObject());
        return result;
    }

    public static JsonObject safeObject(JsonElement element) {
        try {
            if (element.isJsonPrimitive()) element = parse(element.getAsJsonPrimitive().getAsString());
            return element.getAsJsonObject();
        } catch (Exception e) {
            return new JsonObject();
        }
    }

    public static Map<String, String> toMap(String json) {
        return TextUtils.isEmpty(json) ? null : toMap(parse(json));
    }

    public static Map<String, String> toMap(JsonElement element) {
        Map<String, String> map = new HashMap<>();
        JsonObject object = safeObject(element);
        for (Map.Entry<String, JsonElement> entry : object.entrySet()) map.put(entry.getKey(), safeString(object, entry.getKey()));
        return map;
    }
}