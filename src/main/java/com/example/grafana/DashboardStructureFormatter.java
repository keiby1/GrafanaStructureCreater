package com.example.grafana;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Обходит {@code panels[]} с учётом row и «гибридного» JSON Grafana:
 * <ul>
 *   <li>{@code collapsed: true} — дочерние часто в {@code row.panels}, но те же панели могут
 *       повторяться в родительском массиве сразу после row (до следующего row).</li>
 *   <li>{@code collapsed: false} — дочерние в родительском массиве после row до следующего row.</li>
 *   <li>Свёрнутый row: объединяем вложенное и хвост в родителе; дубликаты по {@code id} в хвосте не
 *       печатаем повторно.</li>
 *   <li>Исключённый по {@code !} row: дочерние не выводятся (ни из {@code row.panels}, ни из хвоста
 *       в родителе до следующего row).</li>
 *   <li>Допущение: все панели относятся к какому-то row. Не-row до первого row в массиве пропускаются;
 *       не-row после уже выведенного row (без нового заголовка) дописываются к этому же row в виде
 *       строк {@code -панель} — так учитывается «разъехавшийся» JSON Grafana.</li>
 *   <li>{@code repeat}: если у панели задано поле {@code repeat} (имя template-переменной), строк
 *       столько, сколько значений этой переменной в URL ({@code var-&lt;name&gt;=...}); в заголовке
 *       подставляются {@code $name} и {@code ${name}}.</li>
 * </ul>
 */
public final class DashboardStructureFormatter {

    private DashboardStructureFormatter() {
    }

    public static String format(JsonNode rootDashboardNode) {
        return format(rootDashboardNode, Map.of());
    }

    public static String format(JsonNode rootDashboardNode, Map<String, List<String>> templateVarsFromUrl) {
        JsonNode panels = rootDashboardNode.get("panels");
        if (panels == null || !panels.isArray()) {
            return "В JSON дашборда нет массива panels.";
        }
        Map<String, List<String>> urlVars =
                templateVarsFromUrl != null ? templateVarsFromUrl : Map.of();
        StringBuilder out = new StringBuilder();
        Counters c = new Counters();
        walkLevel((ArrayNode) panels, out, c, null, urlVars);
        String s = out.toString().trim();
        return s.isEmpty() ? "(нет панелей после фильтрации)" : s;
    }

    private static final class Counters {
        int rowSeq;
        int panelSeqInRow;
    }

    private static void walkLevel(
            ArrayNode list,
            StringBuilder out,
            Counters c,
            Set<Integer> emitIdCollector,
            Map<String, List<String>> urlVars) {
        int i = 0;
        while (i < list.size()) {
            JsonNode p = list.get(i);
            if (isRow(p)) {
                handleRow(list, out, c, i, emitIdCollector, urlVars);
                i = indexAfterRow(list, i);
            } else if (c.rowSeq > 0) {
                i = emitRunOfNonRows(list, out, c, i, emitIdCollector, urlVars);
            } else {
                i = skipRunOfNonRows(list, i);
            }
        }
    }

    private static int indexAfterRow(ArrayNode list, int rowIndex) {
        int i = rowIndex + 1;
        while (i < list.size() && !isRow(list.get(i))) {
            i++;
        }
        return i;
    }

    private static void handleRow(
            ArrayNode list,
            StringBuilder out,
            Counters c,
            int rowIndex,
            Set<Integer> emitIdCollector,
            Map<String, List<String>> urlVars) {
        JsonNode row = list.get(rowIndex);
        String title = panelTitle(row);
        if (isExcludedByTitle(title)) {
            return;
        }
        c.rowSeq++;
        c.panelSeqInRow = 0;
        appendRowHeader(out, c.rowSeq, title.isEmpty() ? "(row без названия)" : title);

        boolean collapsed = row.path("collapsed").asBoolean(false);
        if (collapsed) {
            Set<Integer> emittedIds = new HashSet<>();
            JsonNode nested = row.get("panels");
            if (nested != null && nested.isArray() && !nested.isEmpty()) {
                walkLevel((ArrayNode) nested, out, c, emittedIds, urlVars);
            }
            c.panelSeqInRow = 0;
            int i = rowIndex + 1;
            while (i < list.size() && !isRow(list.get(i))) {
                JsonNode child = list.get(i);
                Integer pid = numericPanelId(child);
                if (pid != null && emittedIds.contains(pid)) {
                    i++;
                    continue;
                }
                emitPanelLine(out, c, child, emittedIds, urlVars);
                i++;
            }
            if (emitIdCollector != null) {
                emitIdCollector.addAll(emittedIds);
            }
        } else {
            int i = rowIndex + 1;
            while (i < list.size() && !isRow(list.get(i))) {
                emitPanelLine(out, c, list.get(i), emitIdCollector, urlVars);
                i++;
            }
        }
    }

    private static int emitRunOfNonRows(
            ArrayNode list,
            StringBuilder out,
            Counters c,
            int start,
            Set<Integer> emitIdCollector,
            Map<String, List<String>> urlVars) {
        int i = start;
        while (i < list.size() && !isRow(list.get(i))) {
            emitPanelLine(out, c, list.get(i), emitIdCollector, urlVars);
            i++;
        }
        return i;
    }

    private static int skipRunOfNonRows(ArrayNode list, int start) {
        int i = start;
        while (i < list.size() && !isRow(list.get(i))) {
            i++;
        }
        return i;
    }

    private static Integer numericPanelId(JsonNode panel) {
        if (isRow(panel) || !panel.has("id") || !panel.get("id").canConvertToInt()) {
            return null;
        }
        return panel.get("id").asInt();
    }

    private static boolean isRow(JsonNode p) {
        return "row".equals(p.path("type").asText(""));
    }

    private static String panelTitle(JsonNode p) {
        return p.path("title").asText("").trim();
    }

    private static boolean isExcludedByTitle(String title) {
        return !title.isEmpty() && title.charAt(0) == '!';
    }

    /** Имя переменной из {@code repeat}, без {@code $}; пусто — репита нет */
    private static String repeatVariableName(JsonNode panel) {
        if (!panel.has("repeat") || panel.get("repeat").isNull()) {
            return null;
        }
        String s = panel.get("repeat").asText("").trim();
        return s.isEmpty() ? null : s;
    }

    private static List<String> urlValuesForRepeatVar(
            Map<String, List<String>> urlVars, String repeatVarName) {
        List<String> list = urlVars.get(repeatVarName.toLowerCase(Locale.ROOT));
        return list != null ? list : List.of();
    }

    /**
     * Подстановка как в заголовках Grafana: {@code ${name}} затем {@code $name}.
     */
    private static String substituteVariableInTitle(String title, String varName, String value) {
        if (title.isEmpty()) {
            return title;
        }
        String t = title.replace("${" + varName + "}", value);
        t = t.replace("$" + varName, value);
        return t;
    }

    private static void appendRowHeader(StringBuilder out, int rowSeq, String rowTitle) {
        if (!out.isEmpty()) {
            out.append(System.lineSeparator());
        }
        out.append("Роу ").append(rowSeq).append(": ").append(rowTitle);
    }

    private static void emitPanelLine(
            StringBuilder out,
            Counters c,
            JsonNode panel,
            Set<Integer> registerIds,
            Map<String, List<String>> urlVars) {
        if (isRow(panel)) {
            return;
        }
        String title = panelTitle(panel);
        if (isExcludedByTitle(title)) {
            return;
        }
        String id = panel.path("id").isMissingNode() ? "?" : panel.get("id").asText();
        String repeatVar = repeatVariableName(panel);
        if (repeatVar != null) {
            List<String> values = urlValuesForRepeatVar(urlVars, repeatVar);
            if (values.isEmpty()) {
                c.panelSeqInRow++;
                String shown = substituteVariableInTitle(title, repeatVar, "");
                if (shown.isEmpty()) {
                    shown = "(без названия)";
                }
                out.append(System.lineSeparator())
                        .append("-панель ")
                        .append(c.panelSeqInRow)
                        .append(": ")
                        .append(shown)
                        .append(" | id=")
                        .append(id)
                        .append(" | repeat=")
                        .append(repeatVar)
                        .append(" (в URL нет var-")
                        .append(repeatVar)
                        .append(")");
                registerPanelId(registerIds, panel);
                return;
            }
            for (String val : values) {
                c.panelSeqInRow++;
                String shown = substituteVariableInTitle(title, repeatVar, val);
                if (shown.isEmpty()) {
                    shown = "(без названия)";
                }
                out.append(System.lineSeparator())
                        .append("-панель ")
                        .append(c.panelSeqInRow)
                        .append(": ")
                        .append(shown)
                        .append(" | id=")
                        .append(id)
                        .append(" | repeat(")
                        .append(repeatVar)
                        .append(")=")
                        .append(val);
            }
            registerPanelId(registerIds, panel);
            return;
        }

        c.panelSeqInRow++;
        out.append(System.lineSeparator())
                .append("-панель ")
                .append(c.panelSeqInRow)
                .append(": ")
                .append(title.isEmpty() ? "(без названия)" : title)
                .append(" | id=")
                .append(id);
        registerPanelId(registerIds, panel);
    }

    private static void registerPanelId(Set<Integer> registerIds, JsonNode panel) {
        if (registerIds == null) {
            return;
        }
        Integer pid = numericPanelId(panel);
        if (pid != null) {
            registerIds.add(pid);
        }
    }
}
