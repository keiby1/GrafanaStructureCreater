# SPEC: структура дашборда Grafana (Java 17)

Техническое описание поведения репозитория для разработчиков и агентов. Пользовательская инструкция для переноса логики: **`docs/AGENT-INSTRUCTION.md`**.

## 1. Назначение проекта

CLI / библиотека: по URL дашборда и API-токену загрузить модель дашборда и вывести иерархию **row → панели** в текстовом виде с учётом Grafana JSON, исключений `!`, `repeat` и переменных из URL.

## 2. Стек

- Java **17**
- Maven, зависимость **Jackson** (`jackson-databind`)
- HTTP: **`java.net.http.HttpClient`**

## 3. Точки входа

| Компонент | Роль |
|-----------|------|
| `GrafanaDashboardCli` | `main`: аргументы URL, токен (`GRAFANA_API_TOKEN` или 2-й аргумент), вызов API и `DashboardStructureFormatter.format` |
| `GrafanaUrlParser.parse` | Разбор URL → `ParsedGrafanaUrl` |
| `GrafanaApiClient` | `GET /api/dashboards/uid/{uid}` |
| `DashboardStructureFormatter.format` | Построение текста из `dashboard` JSON + карта переменных из URL |

## 4. Контракт `ParsedGrafanaUrl`

| Поле | Тип | Смысл |
|------|-----|--------|
| `apiBase` | `String` | `scheme://authority` + path-префикс до `/d/` (включая подпуть Grafana) |
| `dashboardUid` | `String` | Сегмент UID из `/d/{uid}/...` |
| `orgId` | `Optional<String>` | Из query-ключа `orgid` (без учёта регистра) |
| `templateVarsFromUrl` | `Map<String, List<String>>` | Ключ — **имя** переменной **в нижнем регистре**; значение — список из query `var-<имя>` (порядок как в URL; допускается несколько одноимённых параметров) |

Карта `templateVarsFromUrl` — **неизменяемая** снаружи; списки значений — `List.copyOf`.

## 5. HTTP API

- **URL**: `{apiBase}/api/dashboards/uid/{dashboardUid}` (без завершающего слэша у базы перед конкатенацией)
- **Заголовки**: `Accept: application/json`, `Authorization: Bearer <token>`; при наличии `orgId` — `X-Grafana-Org-Id: <orgId>`
- **Ошибки**: статус не 2xx → исключение с телом ответа
- **Таймаут**: 60 с (connect + request)

## 6. Входные данные форматтера

- **`format(dashboard)`** — без переменных URL (`Map.of()`).
- **`format(dashboard, templateVarsFromUrl)`** — основной режим; `null` карты трактуется как пустая.

Корневой узел — объект **`dashboard`** из ответа API (поле `panels` на верхнем уровне этого объекта).

## 7. Инварианты обхода `panels[]`

### 7.1 Типы узлов

- **`type == "row"`** → логика row (`handleRow`).
- Иначе → панель (не-row); row-панели внутри `emitPanelLine` игнорируются (не печатаются как `-панель`).

### 7.2 `indexAfterRow`

После обработки row индекс в родительском массиве сдвигается **за все подряд идущие не-row** до следующего `type == "row"` или конца массива. **Не** зависит от `collapsed` (важно для исключённого `!`row и для гибридного JSON).

### 7.3 «Сироты» на уровне

- Если встретился блок не-row **до первого** row (`rowSeq == 0`) — блок **пропускается** (ничего не печатается).
- Если `rowSeq > 0` — блок не-row печатается как **продолжение последнего row** (только строки `-панель`, без нового заголовка `Роу`).

### 7.4 Исключение `!`

Условие: `trim(title).length() > 0 && title.charAt(0) == '!'`.

- **Row**: не печатать заголовок и содержимое; `row.panels` и хвост не обрабатывать; позиция в массиве продвигается через `indexAfterRow`.
- **Панель**: проверка по **сырому** title из JSON; панель не печатается.

### 7.5 Свёрнутый row: nested + хвост + дедуп

1. Рекурсивный обход `row.panels` с тем же `emitIdCollector` / картой URL / `TitleSubstitutions`, что и на уровне родителя (см. ниже про множества id).
2. **`panelSeqInRow := 0`** перед хвостом.
3. Хвост: элементы родительского массива после row до следующего row. Панель из хвоста **не печатать**, если её числовой **`id`** уже в **`iterEmitted`** за эту копию row.

### 7.6 Развёрнутый row

Только последовательность не-row в родителе после row до следующего row (без сброса счётчика панелей между nested и хвостом — nested при `collapsed: false` отсутствует).

### 7.7 Множества `id` для дедупа

- На одну **физическую** копию row (в т.ч. одну итерацию **row repeat**) используется одно множество **`iterEmitted`** для nested + хвост.
- После обработки row родительское множество **`emitIdCollector`** (если не `null`) получает **`addAll(iterEmitted)`**.

При **row repeat** для каждой итерации создаётся **новое** `iterEmitted`; в родительское множество id попадают объединением по всем итерациям.

## 8. `TitleSubstitutions`

- Неизменяемый стек: списки имён и значений одинаковой длины.
- **`empty()`** — пустой стек.
- **`push(varName, value)`** — новый экземпляр с добавленной парой в конец.
- **`apply(title)`** — для каждой пары слева направо: `substituteVariableInTitle(title, name, value)` где подстановка = сначала все **`${name}`**, затем все **`$name`** (литеральная замена подстрок).

Контекст передаётся в `walkLevel`, `handleRow`, `emitRunOfNonRows`, `emitPanelLine`, рекурсивно в `walkLevel` для вложенных массивов.

## 9. Row `repeat`

- Источник имени: поле **`repeat`** у узла row (строка, не пустая после trim).
- Значения: `templateVarsFromUrl.get(lowerCase(name))`, иначе пустой список.
- **Пустой список**: одна итерация вывода; в заголовок row добавляется суффикс вида `| row-repeat=<name> (в URL нет var-<name>)`; стек подстановок для этой ветки **без** `push` для переменной repeat.
- **Непустой список**: цикл по значениям; на каждую итерацию — `rowSubs = subs.push(repeatVar, val)`, заголовок row = `rowSubs.apply(rawRowTitle)` (пустой результат → `(row без названия)`), затем `emitRowChildPanels` с `rowSubs`.

## 10. Панель `repeat`

- После проверки `!` на сыром title: **`baseTitle = subs.apply(rawTitle)`**.
- Если **`repeat`** задан:
  - нет значений в URL → одна строка `-панель`, title через `substituteVariableInTitle(baseTitle, repeatVar, "")`, суффикс `| repeat=... (в URL нет var-...)`.
  - есть значения → цикл: каждая строка с `substituteVariableInTitle(baseTitle, repeatVar, val)` и суффиксом `| repeat(var)=val`.
- Иначе одна строка с `baseTitle` (пусто → `(без названия)`).

Регистрация **`id`** в `iterEmitted` / `registerIds`: после всех строк одной логической панели с `repeat` — **один** вызов регистрации id (для дедупа хвоста).

## 11. Формат вывода (CLI)

- Заголовок: название дашборда, UID.
- Далее строки:
  - **`Роу N: <title>`**
  - **`-панель M: <title> | id=<id>`** (+ опциональные суффиксы `repeat` / `row-repeat` по правилам выше).

Нумерация `N` и `M` глобальна в рамках одного прогона `format` (счётчики в `Counters`).

## 12. Ограничения и известные упрощения

- Подстановки в title: только **`${var}`** и **`$var`**, без `:format` и без выражений.
- Не используется **`gridPos`** для привязки панелей к row.
- Переменные из URL не влияют на JSON из API; влияют только на развёртывание **`repeat`** и на **`TitleSubstitutions`**.

## 13. Файлы исходников

| Файл | Содержание |
|------|------------|
| `GrafanaUrlParser.java` | URL → `ParsedGrafanaUrl`, multi-value `var-*` |
| `GrafanaApiClient.java` | HTTP GET дашборда |
| `DashboardStructureFormatter.java` | Вся логика дерева, repeat, подстановок |
| `GrafanaDashboardCli.java` | Сборка URL + токен + вывод |

## 14. Сборка и запуск

```text
mvn package
java -jar target/grafana-dashboard-structure-1.0.0.jar "<dashboardUrl>" [apiToken]
```

Токен: переменная окружения **`GRAFANA_API_TOKEN`**, если второй аргумент не передан.
