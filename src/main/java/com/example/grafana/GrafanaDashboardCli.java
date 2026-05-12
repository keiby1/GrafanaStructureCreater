package com.example.grafana;

import com.fasterxml.jackson.databind.JsonNode;

/**
 * Загружает JSON дашборда через HTTP API и печатает структуру row / панели.
 * <p>
 * Параметры {@code var-*} из URL используются для развёртывания панелей с {@code repeat} по числу
 * значений переменной; uid и {@code orgId} тоже из ссылки.
 * </p>
 * <pre>
 *   java -jar ... &lt;dashboardUrl&gt; [apiToken]
 *   set GRAFANA_API_TOKEN=...   (если токен не передан вторым аргументом)
 * </pre>
 * Токен: Service Account token или API key с правом чтения дашбордов.
 */
public final class GrafanaDashboardCli {

    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("""
                    Использование: java -cp ... com.example.grafana.GrafanaDashboardCli <URL_дашборда> [API_TOKEN]
                    Токен можно не указывать, если задана переменная окружения GRAFANA_API_TOKEN.
                    Пример URL: https://grafana.example.com/d/abc123/my-dash?orgId=1&var-env=prod
                    """);
            System.exit(1);
        }
        String url = args[0];
        String token = args.length >= 2 ? args[1] : System.getenv("GRAFANA_API_TOKEN");
        if (token == null || token.isBlank()) {
            System.err.println("Нужен API токен: второй аргумент или GRAFANA_API_TOKEN.");
            System.exit(2);
        }

        GrafanaUrlParser.ParsedGrafanaUrl parsed = GrafanaUrlParser.parse(url);
        GrafanaApiClient client = new GrafanaApiClient();
        JsonNode envelope = client.fetchDashboardByUid(
                parsed.apiBase(),
                parsed.dashboardUid(),
                token.trim(),
                parsed.orgId());

        JsonNode dashboard = envelope.get("dashboard");
        if (dashboard == null || dashboard.isNull()) {
            System.err.println("В ответе API нет поля dashboard.");
            System.exit(3);
        }

        String title = dashboard.path("title").asText("(без title)");
        System.out.println("Дашборд: " + title);
        System.out.println("UID: " + parsed.dashboardUid());
        System.out.println();
        System.out.println(DashboardStructureFormatter.format(dashboard, parsed.templateVarsFromUrl()));
    }

    private GrafanaDashboardCli() {
    }
}
