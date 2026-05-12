package com.example.grafana;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * Разбор URL дашборда Grafana: учитывается подпуть (например {@code /grafana/d/{uid}/...}).
 */
public final class GrafanaUrlParser {

    private GrafanaUrlParser() {
    }

    public record ParsedGrafanaUrl(
            String apiBase,
            String dashboardUid,
            Optional<String> orgId
    ) {
    }

    public static ParsedGrafanaUrl parse(String dashboardUrl) {
        URI uri = URI.create(dashboardUrl.trim());
        String scheme = uri.getScheme();
        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            throw new IllegalArgumentException("Ожидается http(s) URL, получено: " + dashboardUrl);
        }
        String path = uri.getPath();
        if (path == null || path.isBlank()) {
            throw new IllegalArgumentException("В URL нет path с uid дашборда");
        }
        int dMarker = indexOfIgnoreCase(path, "/d/");
        if (dMarker < 0) {
            throw new IllegalArgumentException("В path нет сегмента /d/{uid}/...: " + path);
        }
        String prefix = dMarker == 0 ? "" : path.substring(0, dMarker);
        if (prefix.endsWith("/")) {
            prefix = prefix.substring(0, prefix.length() - 1);
        }
        String authority = uri.getRawAuthority();
        String apiBase = scheme + "://" + authority + prefix;
        String uid = extractUidAfterD(path.substring(dMarker));
        Map<String, String> query = parseQuery(uri.getRawQuery());
        Optional<String> orgId = Optional.ofNullable(query.get("orgid"));
        return new ParsedGrafanaUrl(apiBase, uid, orgId);
    }

    private static String extractUidAfterD(String pathFromD) {
        // pathFromD starts with /d/ or /D/
        String normalized = pathFromD.startsWith("/") ? pathFromD.substring(1) : pathFromD;
        String[] segments = normalized.split("/");
        if (segments.length >= 2 && "d".equalsIgnoreCase(segments[0])) {
            return segments[1];
        }
        throw new IllegalArgumentException("Не удалось извлечь uid из path: " + pathFromD);
    }

    private static int indexOfIgnoreCase(String s, String sub) {
        return s.toLowerCase(Locale.ROOT).indexOf(sub.toLowerCase(Locale.ROOT));
    }

    private static Map<String, String> parseQuery(String rawQuery) {
        Map<String, String> map = new LinkedHashMap<>();
        if (rawQuery == null || rawQuery.isBlank()) {
            return map;
        }
        for (String pair : rawQuery.split("&")) {
            if (pair.isBlank()) {
                continue;
            }
            int eq = pair.indexOf('=');
            String rawKey = eq < 0 ? pair : pair.substring(0, eq);
            String rawVal = eq < 0 ? "" : pair.substring(eq + 1);
            String key = URLDecoder.decode(rawKey, StandardCharsets.UTF_8);
            String value = URLDecoder.decode(rawVal, StandardCharsets.UTF_8);
            map.put(key.toLowerCase(Locale.ROOT), value);
        }
        return map;
    }
}
