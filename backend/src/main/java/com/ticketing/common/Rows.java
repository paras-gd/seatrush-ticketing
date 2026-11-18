package com.ticketing.common;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Helpers to turn snake_case JDBC rows into camelCase JSON-friendly maps. */
public final class Rows {
    private Rows() {}

    public static String camel(String s) {
        StringBuilder sb = new StringBuilder();
        boolean up = false;
        for (char c : s.toCharArray()) {
            if (c == '_') { up = true; continue; }
            sb.append(up ? Character.toUpperCase(c) : c);
            up = false;
        }
        return sb.toString();
    }

    public static Map<String, Object> camel(Map<String, Object> row) {
        Map<String, Object> out = new LinkedHashMap<>();
        row.forEach((k, v) -> out.put(camel(k), v));
        return out;
    }

    public static List<Map<String, Object>> camel(List<Map<String, Object>> rows) {
        return rows.stream().map(Rows::camel).toList();
    }
}
