# sexp-xml — представление данных в S-выражениях

Учебно-прикладная библиотека на чистом Clojure, функциональный аналог экосистемы XML:

| XML-экосистема | Модуль `sexp-xml` | Назначение |
|---|---|---|
| DOM | `sexp-xml.core` | Hiccup-подобное дерево, геттеры, нормализация, EDN-сериализация |
| XPath | `sexp-xml.path` | выборка и модификация узлов по пути |
| XML Schema | `sexp-xml.schema` | декларативная валидация дерева по схеме |
| XSLT | `sexp-xml.xslt` | трансформация дерева в HTML/текст по правилам |
| SAX | `sexp-xml.sax` | потоковый разбор, валидация и трансформация по событиям |
| — | `sexp-xml.demo` | исполняемый сценарий «каталог интернет-магазина» |

Проект использует только `org.clojure/clojure` и стандартную библиотеку. Внешних зависимостей нет; прикладная логика чистая и не использует `atom`/`ref`/изменяемые коллекции, дерево не изменяется, а модификации возвращают новое дерево. В потоковом SAX-режиме для чтения символов применяется стандартный `PushbackReader`, а состояние валидации/рендеринга передаётся как неизменяемое значение.

Описание усложнений, распределения ответственности между Владиславом Пучковым и Александром Чеботарем и обоснование выбранных решений — в файле [`REPORT.md`](REPORT.md).

---

## Структура проекта

```
.
├── deps.edn
├── README.md
├── REPORT.md                       # пояснительная записка: усложнения, роли, обоснование
├── output.html                     # создаётся при запуске demo
├── src/sexp_xml/
│   ├── core.clj                    # формат дерева и базовые операции
│   ├── path.clj                    # язык путей, select / transform-nodes / remove-nodes
│   ├── schema.clj                  # валидатор по схеме (дерево и события)
│   ├── xslt.clj                    # правила рендеринга в HTML/текст
│   ├── sax.clj                     # потоковые события, разбор, validate/render
│   └── demo.clj                    # демонстрационный сценарий
└── test/sexp_xml/
    ├── core_test.clj
    ├── path_test.clj
    ├── schema_test.clj
    ├── xslt_test.clj
    ├── sax_test.clj
    ├── demo_test.clj
    └── test_runner.clj             # запускатор тестов без внешних зависимостей
```

---

## Быстрый старт

Требуется Clojure CLI (проверялось на `1.12.8.1686`) и JDK.

```bash
# Запустить все тесты
clojure -M:test

# Запустить демонстрационный сценарий (создаст output.html в текущей директории)
clojure -M:demo

# Запустить REPL с путями src
clojure
```

В `deps.edn` настроены алиасы:

```clojure
{:paths ["src"]
 :deps {org.clojure/clojure {:mvn/version "1.12.0"}}
 :aliases
 {:test {:extra-paths ["test"]
         :main-opts ["-m" "sexp-xml.test-runner"]}
  :demo {:main-opts ["-m" "sexp-xml.demo"]}}}
```

---

## Соглашения примеров

Во фрагментах кода ниже предполагаются стандартные алиасы пространств имён:

```clojure
(require '[sexp-xml.core :as core]
         '[sexp-xml.path :as path]
         '[sexp-xml.schema :as schema]
         '[sexp-xml.xslt :as xslt])
```

---

## 1. Формат дерева и модуль `sexp-xml.core`

### 1.1. Представление

Узел — вектор, первый элемент которого является тегом-ключевым словом:

```clojure
[:tag {:attr1 "value1" :attr2 42} child1 child2 ...]
```

- Атрибутная мапа **опциональна**: `[:tag child1 child2]` эквивалентен `[:tag {} child1 child2]` после нормализации.
- Дочерние элементы — либо вложенные узлы, либо примитивы: строки, числа, булевы значения, ключевые слова, символы, символы `char`.
- Если второй элемент узла — мапа, она всегда считается атрибутами, а не дочерним значением.
- Пустой узел: `[:br]` или `[:br {}]`.

Пример:

```clojure
(def book
  [:item {:id "b-1" :in-stock true}
   [:title "Clojure для практиков"]
   [:price 1290.0]
   [:tags [:tag "clojure"] [:tag "fp"]]])

(core/tag book)            ;=> :item
(core/attrs book)          ;=> {:id "b-1" :in-stock true}
(core/children book)       ;=> [[:title "Clojure для практиков"] [:price 1290.0] [:tags ...]]
(core/attr book :in-stock) ;=> true
(core/child book :price)   ;=> [:price 1290.0]
```

### 1.2. Нормализация

`(core/normalize node)` рекурсивно приводит все узлы к каноническому виду: у каждого узла явно присутствует мапа атрибутов (возможно, пустая). Примитивные листья не меняются. Функция идемпотентна.

```clojure
(core/normalize [:catalog [:category [:item "x"]]])
;;=> [:catalog {}
;;    [:category {}
;;     [:item {} "x"]]]
```

### 1.3. Функция `text`

`(core/text x)` возвращает текстовое содержимое с важной особенностью:

- если в поддереве **ровно один** примитивный лист, возвращается сам лист **с сохранением типа**;
- если листьев несколько — их конкатенация в строку;
- для пустого узла — `""`.

```clojure
(core/text [:title "Clojure"])          ;=> "Clojure"
(core/text [:price 349])                ;=> 349      ; число, а не строка!
(core/text [:flag true])                ;=> true
(core/text [:p "Hello " "world"])       ;=> "Hello world"
(core/text [:item [:a "a"] [:b "b" 12]]) ;=> "ab12"
(core/text [:empty])                    ;=> ""
```

Благодаря сохранению типа работают предикаты вида:

```clojure
(fn [node] (< (core/text node) 500))
```

`(core/text-str x)` всегда возвращает строку: `(core/text-str [:price 349]) ;=> "349"`.

### 1.4. API `sexp-xml.core`

| Функция | Описание |
|---|---|
| `node?` | `true`, если значение — узел `[:keyword ...]` |
| `scalar?` | `true`, если значение — примитивный лист |
| `tag` | тег узла (ключевое слово); на не-узле бросает `IllegalArgumentException` |
| `attrs` | мапа атрибутов или `{}` |
| `children` | вектор дочерних значений без тега и атрибутов |
| `attr` | `(attr node k)` / `(attr node k default)` — значение атрибута |
| `text` | текстовое содержимое с сохранением типа единственного листа |
| `text-str` | текстовое содержимое всегда строкой |
| `child` | первый дочерний узел с заданным тегом или `nil` |
| `children-by-tag` | вектор дочерних узлов с заданным тегом |
| `normalize` | рекурсивная нормализация узла |
| `with-text` | копия узла с заменой всех детей одним значением |
| `with-children` | копия узла с новыми детьми (дочерние узлы нормализуются) |
| `serialize` | дерево → EDN-строка (с нормализацией) |
| `parse` | EDN-строка → нормализованное дерево; ошибка, если это не узел |
| `save-edn!` | записать дерево в EDN-файл, вернуть дерево |
| `load-edn` | прочитать и нормализовать дерево из EDN-файла |

Пример сериализации:

```clojure
(def s (core/serialize [:catalog {:id "c"} [:item "x"]]))
;;=> "[:catalog {:id \"c\"} [:item {} \"x\"]]"

(= (core/parse s) (core/normalize [:catalog {:id "c"} [:item "x"]])) ;=> true

(core/save-edn! tree "catalog.edn")
(def loaded (core/load-edn "catalog.edn"))
```

---

## 2. Язык путей и модификация: `sexp-xml.path`

### 2.1. Путь как вектор шагов

Путь — вектор шагов, которые последовательно применяются к множеству текущих узлов (изначально это корень дерева).

| Шаг | Смысл |
|---|---|
| `:tag` | дочерние узлы с тегом `:tag` |
| `path/descendant` (он же `(keyword "//")`, `:descendant`, `:descendant-or-self`, `"//"`) | ось **descendant-or-self** для следующего шага |
| `:ancestor` | ось предков: родитель, дед, … до корня (от ближайшего к дальнему) |
| `:ancestor-or-self` | ось предков, включая сам узел (от узла к корню) |
| `:following-sibling` | ось следующих братьев-элементов в порядке документа |
| `:preceding-sibling` | ось предыдущих братьев-элементов от ближайшего к дальнему |
| `:..` | родительский узел (для корня — ничего) |
| `:.` | текущий узел |
| `:*` | все дочерние **элементы** (любые теги); после оси — все элементы-кандидаты оси |
| `{:a 1 :b 2}` | фильтр по атрибутам: у узла должны совпасть все пары |
| `(fn [node] ...)` | произвольный предикат; получает сам узел, а не локацию |
| `0`, `1`, ... | индекс (0-based) в текущем множестве узлов |
| `:first`, `:last` | первый / последний элемент текущего множества |

> **Важно про запись `://` в Clojure.** В языке путей эта ось концептуально обозначается как `://` (как в XPath). Однако читатель Clojure не принимает литерал `://` как ключевое слово. Поэтому в коде используйте один из эквивалентов:
>
> ```clojure
> path/descendant              ; константа (keyword "//")
> (keyword "//")               ; то же самое
> :descendant                  ; короткий синоним
> :descendant-or-self          ; полное имя оси
> "//"                         ; строковый синоним
> ```
>
> Например, `[:catalog :// :title]` в терминах XPath записывается как
> `[:catalog path/descendant :title]` или `[:catalog (keyword "//") :title]`,
> а `[:// :item]` — как `[path/descendant :item]`.

### 2.2. Семантика

- **Первый шаг-тег и корень.** Если первый шаг пути совпадает с тегом корня, выбирается сам корень. Поэтому для дерева с корнем `:catalog` путь `[:catalog :category :item]` выбирает все `:item` внутри `:category` внутри корня. Если первый тег не совпадает с корнем, выбираются подходящие дочерние узлы корня (относительный путь).
- **`://` / `path/descendant`.** Ось действует на следующий шаг: следующий шаг-тег ищет не только среди детей, но и среди всех потомков (включая сам текущий узел). Если ось стоит в конце пути, возвращаются все элементы-потомки вместе с текущим узлом.
- **Оси (`:ancestor`, `:ancestor-or-self`, `:following-sibling`, `:preceding-sibling`).** Ось — маркер, который задаёт множество кандидатов для следующего шага. Следующий шаг (тег, `:*`, фильтр, `:.`, индекс или `:first`/`:last`) применяется к кандидатам оси. Если ось стоит в конце пути, возвращаются все элементы оси. Обратные оси (`:ancestor`, `:ancestor-or-self`, `:preceding-sibling`) выдают узлы от ближайшего к дальнему, как в XPath. Оси можно комбинировать, например `[:ancestor :following-sibling]`.
- **`..` и `.`.** `:..` поднимает множество локаций к родителям; дубликаты удаляются. `:.` оставляет узлы без изменений (но после оси разворачивается во всё множество кандидатов).
- **Предикаты.** Мапа-фильтр и функция-предикат применяются к каждому узлу текущего множества (или кандидатам оси) и сужают его. Предикаты можно ставить после любого шага и комбинировать несколько подряд.
- **Индекс.** Целое число выбирает один элемент из **всего текущего множества** (0-based, в порядке документа). Отрицательный индекс или выход за границы даёт пустое множество.
- **`:first` и `:last`.** Позиционные шаги выбирают первый или последний элемент текущего множества (или кандидатов оси); для пустого множества возвращается `[]`.
- **`:*`.** Выбирает только узлы-элементы, не примитивные листья.
- **Порядок и дубликаты.** Результаты сохраняют порядок обхода дерева; при обходе осей от нескольких узлов дубликаты локаций удаляются. Братья-элементы (`:following-sibling`, `:preceding-sibling`) пропускают примитивные листья.
- **Неизменяемость.** `select` не меняет дерево и возвращает вектор узлов.

### 2.3. Примеры выборки

```clojure
(def tree
  [:catalog {:id "root"}
   [:category {:id "books"}
    [:item {:id "b1" :in-stock true}
     [:title "Clojure"] [:price 100] [:tags [:tag "fp"]]]
    [:item {:id "b2" :in-stock false}
     [:title "Java"] [:price 200]]]
   [:category {:id "electronics"}
    [:item {:id "e1" :in-stock true}
     [:title "Keyboard"] [:price 300]]]])

;; Прямой переход от корня
(path/select tree [:catalog :category :item])

;; Поиск на произвольной глубине
(path/select tree [path/descendant :item])
(path/select tree [:catalog path/descendant :title])

;; Фильтр по атрибутам
(path/select tree [path/descendant :item {:in-stock true}])
(path/select tree [path/descendant :item {:in-stock true :id "e1"}])

;; Произвольный предикат
(path/select tree [path/descendant :price (fn [n] (< (core/text n) 200))])

;; Индекс
(path/select tree [path/descendant :item 0])          ; первый item
(path/select tree [path/descendant :item {:in-stock true} 0])

;; Родительская ось и текущий узел
(path/select tree [path/descendant :title :..])       ; item'ы — родители title
(path/select tree [path/descendant :item :..])        ; category (дубликаты удалены)
(path/select tree [path/descendant :item :.])         ; сами item'ы

;; Дикие карты
(path/select tree [path/descendant :item :*])         ; все дочерние элементы item'ов
(path/select tree [path/descendant :* {:in-stock true}]) ; все элементы с атрибутом

;; Оси предков
(path/select tree [path/descendant :item {:id "b1"} :title :ancestor])
;;=> item b1, category books, catalog

(path/select tree [path/descendant :title :ancestor :category])
;;=> обе категории (дубликаты удалены)

(path/select tree [path/descendant :item {:id "b1"} :ancestor-or-self])
;;=> item b1, category books, catalog

;; Оси братьев
(path/select tree [path/descendant :item {:id "b1"} :following-sibling])
;;=> item b2

(path/select tree [path/descendant :item {:id "e2"} :preceding-sibling :item])
;;=> item e1

(path/select tree [path/descendant :category {:id "books"} :following-sibling])
;;=> category electronics

;; Позиционные шаги
(path/select tree [path/descendant :item :first])
(path/select tree [path/descendant :item :last])
(path/select tree [path/descendant :item {:in-stock true} :last])

;; Первый результат или nil
(path/select-one tree [path/descendant :item])
```

### 2.4. Модификация дерева

```clojure
(path/transform-nodes tree path update-fn)
(path/remove-nodes tree path)
```

- `transform-nodes` находит все узлы по пути `path` и для каждого вызывает `(update-fn node)`. Функция должна вернуть новое значение узла (узел или примитив). Возвращается новое нормализованное дерево; исходное дерево не меняется.
- Преобразования применяются **от более глубоких узлов к более поверхностным**. Если путь выбирает и родителя, и ребёнка, сначала обновляется ребёнок, затем родитель видит уже обновлённое поддерево.
- Если путь не нашёл совпадений, возвращается исходное дерево без изменений.
- `remove-nodes` удаляет все выбранные узлы. Если выбран корень, возвращается `nil`. Удаление также идёт от более глубоких узлов и от больших индексов к меньшим, чтобы не сбивать пути соседей.
- `update-fn` получает **нормализованный** узел (с явной мапой атрибутов), поэтому атрибуты всегда лежат в позиции `1`: `(assoc-in node [1 :in-stock] false)`.

Примеры:

```clojure
;; Скидка 10% на все цены
(path/transform-nodes
 tree [path/descendant :price]
 (fn [node] (core/with-text node (* 0.9 (double (core/text node))))))

;; Снять товар с продажи
(path/transform-nodes
 tree [path/descendant :item {:id "b1"}]
 #(assoc-in % [1 :in-stock] false))

;; Переименовать категорию
(path/transform-nodes
 tree [path/descendant :category {:id "books"}]
 #(assoc-in % [1 :title] "Книги и учебники"))

;; Удалить все товары не в наличии
(path/remove-nodes tree [path/descendant :item {:in-stock false}])

;; Удалить товары дороже 1000 (предикат по вложенному :price)
(path/remove-nodes
 tree [path/descendant :item
       (fn [n] (> (core/text (core/child n :price)) 1000))])
```

### 2.5. Ограничения языка путей

- Нет отдельной оси атрибутов: для проверки атрибутов используйте мапу-фильтр или `core/attr` внутри функции.
- Нет объединения множеств (`|`), булевых операторов и арифметики в путях; `:first`/`:last` — отдельные шаги, а не предикаты вида `[1]`/`[last()]` внутри одного шага.
- Индекс и `:first`/`:last` глобальны для текущего множества, а не «n-й ребёнок каждого родителя».
- Оси братьев работают с элементами; примитивные листья пропускаются.
- `:*` и `://` в конце пути возвращают только элементы-узлы, не примитивные листья.
- Строковые шаги, кроме `"//"`, запрещены и приводят к `ExceptionInfo`.

---

## 3. Валидация по схеме: `sexp-xml.schema`

### 3.1. Формат схемы

```clojure
{:root :catalog
 :tags
 {:catalog {:attrs {:id {:type :string :required true}}
            :children {:category {:min 1 :max 10}}
            :text-type :none}
  :category {:attrs {:id {:type :string :required true}
                     :title {:type :string :required false}}
             :children {:item {:min 1 :max 20}}
             :text-type :none}
  :item {:attrs {:id {:type :string :required true}
                 :in-stock {:type :bool :required true}}
         :children {:title {:min 1 :max 1}
                    :price {:min 1 :max 1}
                    :tags {:min 0 :max 1}}
         :text-type :none}
  :title {:children :none :text-type :string}
  :price {:children :none :text-type :float}
  :tags {:children {:tag {:min 0 :max 10}} :text-type :none}
  :tag {:children :none :text-type :string}}}
```

### 3.2. Описание тега

| Ключ | Значение |
|---|---|
| `:attrs` | мапа допустимых атрибутов; `:any` — разрешить любые; если ключ отсутствует, атрибуты у узла запрещены |
| `:children` | `:none` — дочерних элементов быть не должно; `:any` — разрешены любые теги (по умолчанию); вектор/множество тегов — белый список без ограничений количества; мапа `{:tag {:min n :max m}}` — белый список с ограничениями; `{:any {:min n :max m}}` — любые теги с ограничением общего количества |
| `:text-type` | ожидаемый тип примитивного содержимого: `:string`, `:int`, `:float`, `:bool`, `:keyword`, `:any`, `:none`; по умолчанию `:any` |

#### Атрибуты

Описание атрибута:

```clojure
:attrs {:id       {:type :string  :required true}
        :in-stock {:type :bool    :required false}
        :tag      :string}               ; краткая форма: required false, type :string
```

Типы атрибутов: `:string`, `:int`, `:float`, `:bool`, `:keyword`, `:any`.
- `:int` — `integer?`;
- `:float` — `number?` (целое число тоже допустимо);
- `:bool` — `boolean?`;
- `:keyword` — `keyword?`;
- `:any` — любое значение.

Неизвестные атрибуты являются ошибкой (`:unknown-attribute`), если `:attrs` не равен `:any`.

#### Дочерние элементы

```clojure
:children :none                              ; лист, дочерних элементов нет
:children :any                               ; любые теги
:children [:title :price]                    ; белый список без границ
:children {:title {:min 1 :max 1}            ; границы количества
           :price {:min 1 :max 1}
           :tags  {:min 0 :max 2}}
:children {:tag 2}                           ; ровно 2 элемента :tag
:children {:extra {}}                        ; без ограничений количества
:children {:any {:min 1 :max 5}}             ; любые теги, общее количество 1..5
```

- `:min` по умолчанию `0`; `:max` можно не указывать или указать `:any` — верхней границы нет.
- При `:children :any` теги, отсутствующие в `:tags`, разрешены; описанные в `:tags` — валидируются рекурсивно.
- При `:children :none` любой дочерний элемент — ошибка `:unexpected-child`.

#### Текст

- `:text-type :none` — примитивного текста в узле быть не должно.
- `:text-type :any` — допустим любой примитивный текст (значение по умолчанию).
- `:text-type :string | :int | :float | :bool | :keyword` — в узле должен быть хотя бы один примитивный ребёнок, и **все** примитивные дети должны соответствовать типу. Несколько примитивов одного типа допустимы.
- `nil`-дети игнорируются; мапы/векторы, не являющиеся узлами, дают ошибку `:invalid-child`.

### 3.3. Результат `validate`

```clojure
(schema/validate tree schema)
;;=> {:valid? true}
;; или
;;=> {:valid? false
;;    :errors [{:code :missing-attribute
;;              :path [:catalog :category :item]
;;              :index-path [0 0]
;;              :message "У <item> отсутствует обязательный атрибут in-stock"}]}
```

Каждая ошибка содержит:

| Ключ | Описание |
|---|---|
| `:code` | ключевое слово кода ошибки |
| `:path` | вектор тегов от корня к проблемному узлу |
| `:index-path` | вектор индексов дочерних значений от корня (для точной навигации) |
| `:message` | понятное описание проблемы на русском языке |

Коды ошибок:

| Код | Когда возникает |
|---|---|
| `:invalid-schema` | некорректна сама схема (не мапа, нет `:tags`, неизвестный тип, неверные границы и т. п.) |
| `:invalid-tree` | корень дерева не является узлом |
| `:root-tag` | тег корня не совпадает с `:root` |
| `:unknown-tag` | тег не описан в `:tags` (в режиме `:children :any` может быть допустим) |
| `:missing-attribute` | отсутствует обязательный атрибут |
| `:invalid-attribute-type` | значение атрибута не соответствует типу |
| `:unknown-attribute` | атрибут не описан в `:attrs` |
| `:unexpected-child` | дочерний тег не разрешён или запрещён при `:children :none` |
| `:child-count` | нарушены границы `:min` / `:max` количества детей |
| `:missing-text` | ожидается текст типа, но примитивных детей нет |
| `:invalid-text-type` | примитивный текст не соответствует `:text-type` |
| `:unexpected-text` | текст есть, но `:text-type :none` |
| `:invalid-child` | дочернее значение не является ни узлом, ни примитивом |

Схема проверяется до валидации дерева: при ошибках в схеме возвращается `:invalid-schema` с `:path []`. Если ошибок несколько, возвращаются все.

---

## 4. Трансформация в HTML: `sexp-xml.xslt`

### 4.1. Правила

`(xslt/render tree rules)` рекурсивно обходит дерево снизу вверх и возвращает строку.

`rules` — мапа вида:

```clojure
{:tag-name (fn [node rendered-children] string-or-raw)
 :default  (fn [node rendered-children] ...)}
```

- `node` — нормализованный узел (атрибуты всегда в позиции `1`).
- `rendered-children` — строка, полученная объединением результатов рендеринга детей.
- Правило может вернуть строку, число или `(xslt/raw "...")`.
- `:default` используется для тегов, отсутствующих в `rules`. Если `:default` не задан, по умолчанию возвращаются только отрисованные дети (pass-through).
- Все значения правил должны быть функциями; иначе бросается `ExceptionInfo`.

### 4.2. Экранирование и `raw`

Примитивные листья автоматически экранируются: `&`, `<`, `>`, `"`, `'`.

```clojure
(xslt/render [:p "<b> & \"q\""] {:p (fn [_ c] (str "<p>" c "</p>"))})
;;=> "<p>&lt;b&gt; &amp; &quot;q&quot;</p>"
```

Для вставки «сырого» HTML используйте `xslt/raw`:

- как возвращаемое значение правила: `(fn [_ _] (xslt/raw "<hr>"))`;
- как лист дерева: `[:div (xslt/raw "<em>raw</em>")]`.

`(xslt/attrs->string attrs)` детерминированно (по имени) рендерит атрибуты с экранированием значений и пропуском `nil`:

```clojure
(xslt/attrs->string {:href "/x?a=1&b=2" :title "\"q\""})
;;=> " href=\"/x?a=1&amp;b=2\" title=\"&quot;q&quot;\""
```

### 4.3. Пример

```clojure
(def rules
  {:catalog (fn [node c] (str "<section class=\"catalog\">" c "</section>"))
   :item    (fn [node c]
              (str "<article data-id=\"" (core/attr node :id) "\">" c "</article>"))
   :title   (fn [_ c] (str "<h3>" c "</h3>"))
   :price   (fn [_ c] (str "<p class=\"price\">" c " ₽</p>"))
   :default (fn [node c]
              (let [t (name (core/tag node))]
                (str "<" t ">" c "</" t ">")))})

(xslt/render
 [:catalog {}
  [:item {:id "b1"} [:title "Clojure & FP"] [:price 100.0]]]
 rules)
;;=> "<section class=\"catalog\"><article data-id=\"b1\"><h3>Clojure &amp; FP</h3><p class=\"price\">100.0 ₽</p></article></section>"
```

Недопустимые дочерние значения (например, мапа) и не-функции в `rules` приводят к `ExceptionInfo`.

---

## 5. Потоковый SAX-режим: `sexp-xml.sax`

Модуль `sexp-xml.sax` реализует модель разбора по аналогии с XML SAX: документ не обязан сначала превращаться в дерево, а читается как **ленивый поток событий**. Поверх событий работают потоковые разбор, валидация и XSLT-подобная трансформация.

```clojure
(require '[sexp-xml.core :as core]
         '[sexp-xml.sax :as sax]
         '[sexp-xml.schema :as schema]
         '[sexp-xml.xslt :as xslt])
```

### 5.1. События

| Событие | Поля |
|---|---|
| `:start-document` | — |
| `:start-element` | `:tag`, `:attrs` (всегда мапа), `:path`, `:index-path`, `:depth` |
| `:text` | `:value` (тип сохраняется), `:path` родителя, `:index-path` родителя, `:child-index`, `:depth` |
| `:end-element` | `:tag`, `:path`, `:index-path`, `:depth` |
| `:end-document` | — |

- `:path` — вектор тегов от корня к элементу.
- `:index-path` — путь из индексов среди **всех** детей (включая текст и `nil`); совпадает с `:index-path` ошибок `sexp-xml.schema`.
- `:child-index` у текстового события — позиция ребёнка в родителе (с 0).
- `:depth` корня — `0`.
- Текстовые события порождаются и для `nil` (значение `nil`), чтобы сохранять позиции детей и семантику обычного рендеринга.

Пример:

```clojure
(sax/events "[:root {:id \"r\"} \"hi\" [:child 42]]")
;;=> ({:event :start-document}
;;    {:event :start-element :tag :root :attrs {:id "r"}
;;     :path [:root] :index-path [] :depth 0}
;;    {:event :text :value "hi" :path [:root] :index-path []
;;     :depth 0 :child-index 0}
;;    {:event :start-element :tag :child :attrs {}
;;     :path [:root :child] :index-path [1] :depth 1}
;;    {:event :text :value 42 :path [:root :child]
;;     :index-path [1] :depth 1 :child-index 0}
;;    {:event :end-element :tag :child :path [:root :child]
;;     :index-path [1] :depth 1}
;;    {:event :end-element :tag :root :path [:root]
;;     :index-path [] :depth 0}
;;    {:event :end-document})
```

### 5.2. API

| Функция | Описание |
|---|---|
| `sax/events` | EDN-строка или `java.io.Reader` → ленивый поток событий |
| `sax/tree->events` | готовое дерево → поток событий без парсера |
| `sax/parse` | потоково собрать нормализованное дерево (как `core/parse`) |
| `sax/fold-events` | чистый аналог SAX-обработчика: `(reduce f init events)` |
| `sax/validate` | потоковая валидация по схеме; результат как у `schema/validate` |
| `sax/render` | потоковый рендеринг по правилам XSLT; результат как у `xslt/render` |
| `schema/validate-events` | валидация прямо по последовательности событий |

`parse`, `validate` и `render` принимают любой из источников:

- EDN-строку;
- `java.io.Reader` (например, `StringReader`, файловый `Reader`);
- последовательность событий из `sax/events` или `sax/tree->events`.

```clojure
(def edn (core/serialize tree))

(take 2 (sax/events edn))            ; первые два события, без чтения всего документа
(sax/parse edn)                      ; нормализованное дерево
(sax/validate edn catalog-schema)    ; {:valid? true} или {:valid? false :errors [...]}
(sax/render edn html-rules)          ; HTML-строка

(schema/validate-events (sax/events edn) catalog-schema) ; то же, что sax/validate
```

### 5.3. Ленивость и ошибки разбора

Парсер использует стандартный `PushbackReader` и читает документ по мере реализации событий:

```clojure
(def evs (sax/events "[:root [:broken"))

(doall (take 2 evs))
;;=> ({:event :start-document}
;;    {:event :start-element :tag :root :attrs {} :path [:root] :index-path [] :depth 0})
;; Ошибка в незакрытом :broken возникнет только при дальнейшем чтении потока.
```

Полное потребление потока (`doall`, `parse`, `validate`, `render`) проверяет корректность EDN и сообщает об ошибках через `ExceptionInfo`:

- пустой ввод;
- незакрытый узел или вектор;
- несовпадение/отсутствие скобок;
- тег узла не является ключевым словом;
- лишние данные после корневого S-выражения.

Корнем дерева для `sax/parse` должен быть узел. Скалярный корень (`42`, `"text"`) порождает текстовое событие: `sax/parse` его отклоняет, `sax/validate` возвращает `:invalid-tree`, а `sax/render` обрабатывает как обычный скалярный корень.

### 5.4. Валидация в потоковом режиме

Потоковый валидатор использует те же правила схемы, коды ошибок, `:path` и `:index-path`, что и `schema/validate`:

- ошибки схемы проверяются до чтения событий;
- атрибуты проверяются сразу на `:start-element`;
- текст и итоговые ограничения количества детей — на `:end-element`;
- для `:children :any` неизвестные теги пропускаются вместе с поддеревом, известные — валидируются рекурсивно.

```clojure
(let [result (sax/validate (core/serialize broken-tree) catalog-schema)]
  (:valid? result)
  (:errors result))
```

Набор ошибок и их поля совпадают с `schema/validate`. Порядок ошибок в потоке определяется порядком событий и при наличии нескольких ошибок у родителя и потомков может отличаться от порядка обхода дерева.

### 5.5. Трансформация в потоковом режиме

`sax/render` использует те же правила, что `xslt/render`: `{:tag (fn [node rendered-children] ...), :default ...}`, автоматическое экранирование и `xslt/raw`. На каждом `:end-element` из стека открытых элементов собирается нормализованный узел и строка уже отрисованных детей, после чего вызывается правило.

```clojure
(= (sax/render (core/serialize tree) html-rules)
   (xslt/render tree html-rules))
;;=> true
```

Документ не читается целиком предварительно: парсер и валидатор хранят только стек открытых элементов (плюс счётчики/текст для проверок). Потоковый рендерер также работает по стеку, но вынужден накапливать детей открытого элемента, так как правило по контракту `xslt/render` получает полный нормализованный узел.

---

## 6. Демонстрационный сценарий: `sexp-xml.demo`

Запуск:

```bash
clojure -M:demo
```

Сценарий `sexp-xml.demo`:

1. Создаёт каталог интернет-магазина: 4 уровня вложенности (`catalog → category → item → title/price/…`), 25 узлов, 2 категории, 4 товара.
2. Валидирует корректное дерево по схеме `catalog-schema` — `{:valid? true}`.
3. Строит намеренно испорченную копию:
   - удаляет обязательный атрибут `:in-stock` у товара `b-1`;
   - заменяет цену на строку `"дорого"`;
   - добавляет неразрешённый тег `:unknown` товару `e-2`.
   Валидирует её потоково (`sax/validate`) и сверяет результат с `schema/validate`; демонстрирует три ошибки с путями и сообщениями.
4. Выполняет запросы `path/select`:
   - товары в наличии (`[path/descendant :item {:in-stock true}]`);
   - цены дешевле 2000 (функция-предикат);
   - названия товаров первой категории (индекс `0`);
   - родители тегов (ось `:..`);
   - предки заголовка товара `b-1` (ось `:ancestor`);
   - следующий товар в категории (ось `:following-sibling`);
   - первый товар в наличии и последний товар (шаги `:first`/`:last`).
5. Выполняет модификации:
   - скидка 10% на все цены (`transform-nodes`);
   - возврат товара `b-2` в наличие (изменение атрибута);
   - переименование категории `books`;
   - удаление товаров дороже 4000 (`remove-nodes`).
6. Демонстрирует потоковый SAX-режим: первые события EDN-потока, потоковый разбор `sax/parse`, валидацию `sax/validate` и совпадение `sax/render` с `xslt/render`.
7. Рендерит итоговый HTML5-отчёт потоково через `sax/render`, проверяет совпадение с `xslt/render` и сохраняет его в `output.html` рядом с текущей директорией запуска.

Фрагмент вывода:

```
=== 3. Валидация намеренно испорченного дерева ===
valid? = false
  [missing-attribute] путь [:catalog :category :item]: У <item> отсутствует обязательный атрибут in-stock
  [invalid-text-type] путь [:catalog :category :item :price]: Текст узла <price> имеет значение "дорого", ожидается тип :float
  [unexpected-child] путь [:catalog :category :item :unknown]: Дочерний тег <unknown> не разрешён внутри <item>
...
=== 6. Потоковый SAX-режим ===
Первые события потока:
  {:event :start-document}
  {:event :start-element, :tag :catalog, :attrs {...}, :path [:catalog], :index-path [], :depth 0}
  ...
Разобрано узлов: 25 | дерево совпадает: true
Валидация через SAX: {:valid? true}
SAX-рендеринг совпадает с XSLT: true

=== 7. HTML-отчёт ===
Отчёт сохранён в .../output.html
Размер: 1801 символов
```

---

## 7. Тестирование

Тесты написаны на `clojure.test` и запускаются без внешних зависимостей через собственный раннер `sexp-xml.test-runner`:

```bash
clojure -M:test
```

Покрытие по модулям:

- **`core_test.clj`** — `node?`, `scalar?`, геттеры, `text` (включая сохранение типа единственного листа), `normalize`, `with-text`, `with-children`, EDN round-trip, ошибки парсинга, чтение/запись файла.
- **`path_test.clj`** — прямые переходы, `://`/`path/descendant`, `:descendant`, `:descendant-or-self`, `"//"`, `:*`, `:..`, `:.`, фильтры по атрибутам, функции-предикаты, индексы, вложенные и множественные фильтры, невалидные пути, оси `:ancestor`, `:ancestor-or-self`, `:following-sibling`, `:preceding-sibling`, позиционные шаги `:first`/`:last` (включая работу после осей и в модификациях), `transform-nodes` (включая вложенные совпадения, корень, примитивы), `remove-nodes` (соседи, индексы, родитель с детьми, корень), неизменяемость исходного дерева.
- **`schema_test.clj`** — валидное дерево, корень, все типы атрибутов, обязательные/неизвестные атрибуты, `:attrs :any`, краткая форма, дети (`:none`, `:any`, вектор, мапа, точное количество, `{:any {:min :max}}`), все типы текста, вложенные пути ошибок, сбор нескольких ошибок, валидация самой схемы (16 видов некорректных схем), некорректный корень дерева.
- **`xslt_test.clj`** — экранирование, вложенный рендеринг, `:default`, pass-through, `raw` из правил и листьев, `attrs->string`, числа/булевы/`nil`, ошибки недопустимых значений и правил, рендеринг корня-примитива, HTML-фрагмент.
- **`sax_test.clj`** — точная структура событий и путей/индексов, необязательные атрибуты, комментарии/запятые/экранирование, `Reader`, ленивость до некорректного хвоста, ошибки разбора, скалярный и не-узловой корень, round-trip `parse` из строки и событий, `tree->events`, `fold-events`, совпадение результатов `sax/validate` и `schema/validate` на валидных и испорченных деревьях (включая `:children :any`, `:none`, счётчики, `:invalid-child`, ошибки схемы), совпадение `sax/render` и `xslt/render` (экранирование, атрибуты, `:default`, `raw`, скаляры, ошибки, HTML-фрагмент).
- **`demo_test.clj`** — размер и глубина демо-дерева, валидность схемы, ошибки испорченного дерева, содержимое HTML-отчёта и экранирование в нём, совпадение SAX- и XSLT-рендеринга демо-отчёта.

Ожидаемый итог:

```
Ran 58 tests containing 603 assertions.
0 failures, 0 errors.
```

---

## 8. Проектные решения и ограничения

- **Чистота.** Модули не используют `atom`/`ref`/`volatile` и не мутируют входные структуры. Zipper (`clojure.zip`) применяется как функциональная структура для навигации и редактирования; для обхода дерева в `select`/`transform`/`remove` вычисляются пути локаций, а edits применяются от самых глубоких узлов.
- **Нормализация.** `transform-nodes`/`remove-nodes` возвращают нормализованное дерево, если были изменения; если совпадений нет — исходное дерево без изменений. `select` возвращает узлы в том виде, в каком они хранятся в дереве.
- **Первый шаг пути.** Сделан гибридным для удобства: `[:catalog ...]` на дереве с корнем `:catalog` адресует корень; если первый тег не совпадает с корнем, выбираются подходящие дети корня.
- **Индекс.** Глобальный 0-based индекс по текущему множеству узлов, а не позиция среди соседей конкретного родителя.
- **`:children :any`.** Разрешает неизвестные теги, но известные теги из `:tags` всё равно рекурсивно валидирует.
- **`:text-type` по умолчанию `:any`, `:children` по умолчанию `:any`.** Для строгой проверки указывайте `:none` или явные ограничения.
- **Clojure и `://`.** Литерал `://` невозможен в исходниках Clojure; используйте `path/descendant`, `(keyword "//")`, `:descendant`, `:descendant-or-self` или `"//"`.
- **Оси путей.** `:ancestor`, `:ancestor-or-self`, `:following-sibling`, `:preceding-sibling` и позиционные шаги `:first`/`:last` расширяют существующий механизм шагов, не меняя формат дерева и API `select`/`transform-nodes`/`remove-nodes`. Обратные оси выдают узлы от ближайшего к дальнему, дубликаты локаций удаляются.
- **`raw` в XSLT.** Реализован через `deftype Raw` и протокол `IRaw`, чтобы не быть мапой (иначе `core/children` принял бы его за атрибуты).
- **SAX-режим.** Поток событий ленивый и строится через стандартный `PushbackReader`; состояние валидации и рендеринга передаётся как неизменяемое значение через `reduce`, без `atom`/`ref`. `sax/validate` и `sax/render` семантически совпадают с `schema/validate` и `xslt/render`, но не требуют предварительного построения всего дерева.
- **Учебный характер.** Библиотека не претендует на полную совместимость с XPath/XSD/XSLT; это компактная функциональная модель ключевых идей.
