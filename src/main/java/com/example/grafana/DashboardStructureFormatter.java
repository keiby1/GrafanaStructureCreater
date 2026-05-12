package com.example.grafana;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;

import java.util.HashSet;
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
 * </ul>
 */
public final class DashboardStructureFormatter {

    private DashboardStructureFormatter() {
    }

    public static String format(JsonNode rootDashboardNode) {
        JsonNode panels = rootDashboardNode.get("panels");
        if (panels == null || !panels.isArray()) {
            return "В JSON дашборда нет массива panels.";
        }
        StringBuilder out = new StringBuilder();
        Counters c = new Counters();
        walkLevel((ArrayNode) panels, out, c, null);
        String s = out.toString().trim();
        return s.isEmpty() ? "(нет панелей после фильтрации)" : s;
    }

    private static final class Counters {
        int rowSeq;
        int panelSeqInRow;
    }

    /**
     * @param emitIdCollector если не null, id каждой напечатанной панели добавляется (для дедупликации
     *                        хвоста после свёрнутого row)
     */
    private static void walkLevel(ArrayNode list, StringBuilder out, Counters c, Set<Integer> emitIdCollector) {
        int i = 0;
        while (i < list.size()) {
            JsonNode p = list.get(i);
            if (isRow(p)) {
                handleRow(list, out, c, i, emitIdCollector);
                i = indexAfterRow(list, i);
            } else if (c.rowSeq > 0) {
                // Панели без своего row в этом массиве — считаем продолжением последнего выведенного row
                i = emitRunOfNonRows(list, out, c, i, emitIdCollector);
            } else {
                // До первого row (при допущении «всё внутри row») — не выводим
                i = skipRunOfNonRows(list, i);
            }
        }
    }

    /**
     * Всегда пропускаем подряд идущие не-row после row: они обработаны в {@link #handleRow} или
     * относятся к скрытому {@code !}row и не должны стать «Без группы».
     */
    private static int indexAfterRow(ArrayNode list, int rowIndex) {
        int i = rowIndex + 1;
        while (i < list.size() && !isRow(list.get(i))) {
            i++;
        }
        return i;
    }

    private static void handleRow(
            ArrayNode list, StringBuilder out, Counters c, int rowIndex, Set<Integer> emitIdCollector) {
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
                walkLevel((ArrayNode) nested, out, c, emittedIds);
            }
            // Панели в хвосте родителя относятся к этому row — нумерация «-панель» с 1, не продолжая вложенные row
            c.panelSeqInRow = 0;
            int i = rowIndex + 1;
            while (i < list.size() && !isRow(list.get(i))) {
                JsonNode child = list.get(i);
                Integer pid = numericPanelId(child);
                if (pid != null && emittedIds.contains(pid)) {
                    i++;
                    continue;
                }
                emitPanelLine(out, c, child, emittedIds);
                i++;
            }
            if (emitIdCollector != null) {
                emitIdCollector.addAll(emittedIds);
            }
        } else {
            int i = rowIndex + 1;
            while (i < list.size() && !isRow(list.get(i))) {
                emitPanelLine(out, c, list.get(i), emitIdCollector);
                i++;
            }
        }
    }

    private static int emitRunOfNonRows(
            ArrayNode list, StringBuilder out, Counters c, int start, Set<Integer> emitIdCollector) {
        int i = start;
        while (i < list.size() && !isRow(list.get(i))) {
            emitPanelLine(out, c, list.get(i), emitIdCollector);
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

    private static void appendRowHeader(StringBuilder out, int rowSeq, String rowTitle) {
        if (!out.isEmpty()) {
            out.append(System.lineSeparator());
        }
        out.append("Роу ").append(rowSeq).append(": ").append(rowTitle);
    }

    private static void emitPanelLine(
            StringBuilder out, Counters c, JsonNode panel, Set<Integer> registerIds) {
        if (isRow(panel)) {
            return;
        }
        String title = panelTitle(panel);
        if (isExcludedByTitle(title)) {
            return;
        }
        c.panelSeqInRow++;
        String id = panel.path("id").isMissingNode() ? "?" : panel.get("id").asText();
        out.append(System.lineSeparator())
                .append("-панель ").append(c.panelSeqInRow).append(": ")
                .append(title.isEmpty() ? "(без названия)" : title)
                .append(" | id=")
                .append(id);
        if (registerIds != null) {
            Integer pid = numericPanelId(panel);
            if (pid != null) {
                registerIds.add(pid);
            }
        }
    }
}
