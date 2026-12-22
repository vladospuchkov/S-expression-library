(ns sexp-xml.sax
  "Потоковый разбор S-выражений по образцу XML SAX.

  Документ читается не целиком, а как ленивый поток событий:

      {:event :start-document}
      {:event :start-element :tag :catalog :attrs {...}
       :path [:catalog] :index-path [] :depth 0}
      {:event :text :value \"Hello\" :path [:catalog :title]
       :index-path [0 0] :child-index 0 :depth 1}
      {:event :end-element :tag :title :path [:catalog :title]
       :index-path [0 0] :depth 1}
      ...
      {:event :end-document}

  `path` — путь из тегов к узлу (для текста — путь к родителю),
  `index-path` — путь из индексов среди детей (совпадает с индексным путём
  ошибок `sexp-xml.schema`), `child-index` — позиция ребёнка в родителе.

  Поток событий ленивый: `(take 2 (events ...))` не читает документ целиком.
  Над событиями работают потоковые `parse`, `validate` и `render`."
  (:require [clojure.edn :as edn]
            [sexp-xml.core :as core]
            [sexp-xml.schema :as schema]
            [sexp-xml.xslt :as xslt])
  (:import [java.io PushbackReader Reader StringReader]))

;; ---------------------------------------------------------------------------
;; Чтение EDN-потока и порождение событий
;; ---------------------------------------------------------------------------

(def ^:private edn-eof (Object.))

(defn- parse-error
  "Создаёт ExceptionInfo с сообщением об ошибке потокового разбора."
  ([message] (parse-error message {}))
  ([message data]
   (ex-info (str "Ошибка разбора S-выражения: " message)
            (merge {:type :sax-parse-error} data))))

(defn- ->pushback-reader
  "Оборачивает строку или Reader в PushbackReader с буфером для заглядывания."
  ^PushbackReader [source]
  (cond
    (instance? PushbackReader source) source
    (instance? Reader source) (PushbackReader. ^Reader source 8)
    (string? source) (PushbackReader. (StringReader. source) 8)
    :else (throw (ex-info "Ожидалась EDN-строка или java.io.Reader"
                          {:source source}))))

(defn- whitespace? [c]
  (or (Character/isWhitespace (char c)) (= c (int \,))))

(defn- skip-line-comment [^PushbackReader rdr]
  (loop []
    (let [c (.read rdr)]
      (when (and (not= c -1)
                 (not= c (int \newline))
                 (not= c (int \return)))
        (recur)))))

(defn- next-non-ws
  "Читает и возвращает следующий значимый символ, пропуская пробелы и ;-комментарии."
  [^PushbackReader rdr]
  (loop []
    (let [c (.read rdr)]
      (cond
        (= c -1) nil
        (whitespace? c) (recur)
        (= c (int \;)) (do (skip-line-comment rdr) (recur))
        :else (char c)))))

(defn- peek-non-ws [^PushbackReader rdr]
  (when-let [c (next-non-ws rdr)]
    (.unread rdr (int c))
    c))

(defn- read-edn-form [^PushbackReader rdr]
  (edn/read {:eof edn-eof} rdr))

(defn- read-tag [^PushbackReader rdr]
  (let [v (read-edn-form rdr)]
    (when-not (keyword? v)
      (throw (parse-error (str "тег узла должен быть ключевым словом, получено: "
                               (pr-str v))
                          {:value v})))
    v))

(defn- read-optional-attrs [^PushbackReader rdr]
  (if (= \{ (peek-non-ws rdr))
    (let [v (read-edn-form rdr)]
      (when-not (map? v)
        (throw (parse-error "ожидалась мапа атрибутов" {:value v})))
      v)
    {}))

(defn- text-event [value path index-path depth child-index]
  {:event :text
   :value value
   :path path
   :index-path index-path
   :depth depth
   :child-index child-index})

(declare element-events)

(defn- children-events
  "Лениво порождает события детей узла до закрывающей `]`."
  [^PushbackReader rdr tag attrs path index-path depth i]
  (lazy-seq
   (let [c (next-non-ws rdr)]
     (cond
       (nil? c)
       (throw (parse-error "неожиданный конец ввода: узел не закрыт"
                           {:tag tag :path path}))

       (= c \])
       (list {:event :end-element
              :tag tag
              :path path
              :index-path index-path
              :depth depth})

       (= c \[)
       (let [nxt (peek-non-ws rdr)]
         (if (= nxt \:)
           (concat (element-events rdr path index-path (inc depth) i)
                   (children-events rdr tag attrs path index-path depth (inc i)))
           (do
             ;; Это вектор, но не узел (первый элемент не ключевое слово):
             ;; читаем его целиком как значение-ребёнка.
             (.unread rdr (int \[))
             (let [v (read-edn-form rdr)]
               (concat (list (text-event v path index-path depth i))
                       (children-events rdr tag attrs path index-path depth (inc i)))))))

       :else
       (do
         (.unread rdr (int c))
         (let [v (read-edn-form rdr)]
           (concat (list (text-event v path index-path depth i))
                   (children-events rdr tag attrs path index-path depth (inc i)))))))))

(defn- element-events
  "Порождает события элемента; вызывается после чтения `[`."
  [^PushbackReader rdr parent-path parent-index-path depth child-index]
  (let [tag (read-tag rdr)
        attrs (read-optional-attrs rdr)
        path (conj parent-path tag)
        index-path (if (zero? depth) [] (conj parent-index-path child-index))]
    (concat
     (list {:event :start-element
            :tag tag
            :attrs attrs
            :path path
            :index-path index-path
            :depth depth})
     (children-events rdr tag attrs path index-path depth 0))))

(defn- trailing-events [^PushbackReader rdr]
  (lazy-seq
   (when-let [c (next-non-ws rdr)]
     (throw (parse-error (str "лишние данные после корневого S-выражения: "
                              (pr-str c))
                         {:char c})))
   (list {:event :end-document})))

(defn- document-events [^PushbackReader rdr]
  (lazy-seq
   (let [c (next-non-ws rdr)]
     (when (nil? c)
       (throw (parse-error "пустой ввод: ожидалось S-выражение")))
     (cons
      {:event :start-document}
      (lazy-seq
       (cond
         (= c \[)
         (let [nxt (peek-non-ws rdr)]
           (if (= nxt \:)
             (concat (element-events rdr [] [] 0 0)
                     (trailing-events rdr))
             (do
               (.unread rdr (int \[))
               (let [v (read-edn-form rdr)]
                 (concat (list (text-event v [] [] 0 0))
                         (trailing-events rdr))))))

         :else
         (do
           (.unread rdr (int c))
           (let [v (read-edn-form rdr)]
             (concat (list (text-event v [] [] 0 0))
                     (trailing-events rdr))))))))))

(defn events
  "Возвращает ленивый поток SAX-событий из EDN-строки или `java.io.Reader`.

  События: `:start-document`, `:start-element`, `:text`, `:end-element`,
  `:end-document`. Ошибки ввода возникают при реализации соответствующей
  части потока."
  [source]
  (document-events (->pushback-reader source)))

;; ---------------------------------------------------------------------------
;; Преобразование готового дерева в поток событий (для тестов и интерполяции)
;; ---------------------------------------------------------------------------

(defn- tree-element-events [node path index-path depth]
  (let [tag (core/tag node)
        attrs (core/attrs node)
        node-path (conj path tag)
        children (core/children node)]
    (concat
     (list {:event :start-element
            :tag tag
            :attrs attrs
            :path node-path
            :index-path index-path
            :depth depth})
     (mapcat (fn [i child]
               (if (core/node? child)
                 (tree-element-events child node-path (conj index-path i) (inc depth))
                 (list (text-event child node-path index-path depth i))))
             (range)
             children)
     (list {:event :end-element
            :tag tag
            :path node-path
            :index-path index-path
            :depth depth}))))

(defn tree->events
  "Превращает готовое дерево в поток SAX-событий без обращения к парсеру.
  Удобно для проверки и для подачи деревьев с raw-листьями в `render`."
  [tree]
  (concat
   (list {:event :start-document})
   (if (core/node? tree)
     (tree-element-events tree [] [] 0)
     (list (text-event tree [] [] 0 0)))
   (list {:event :end-document})))

;; ---------------------------------------------------------------------------
;; Источники событий
;; ---------------------------------------------------------------------------

(defn- event-map? [x]
  (and (map? x) (contains? x :event)))

(defn- event-stream? [x]
  (and (sequential? x)
       (or (empty? x) (event-map? (first x)))))

(defn- ensure-events [source]
  (cond
    (string? source) (events source)
    (instance? Reader source) (events source)
    (event-stream? source) source
    :else (throw (ex-info
                  "Источник должен быть EDN-строкой, Reader или потоком событий"
                  {:source source}))))

(defn- update-top [state f & args]
  (update state :stack
          (fn [stack]
            (conj (pop stack) (apply f (peek stack) args)))))

;; ---------------------------------------------------------------------------
;; Потоковый разбор в дерево (обычно не нужен, но полезен для проверки)
;; ---------------------------------------------------------------------------

(defn- parse-step [state ev]
  (case (:event ev)
    :start-element
    (update state :stack conj
            {:tag (:tag ev)
             :attrs (or (:attrs ev) {})
             :children-rev []})

    :text
    (if (seq (:stack state))
      (update-top state update :children-rev conj (:value ev))
      (assoc state :top-level (:value ev)))

    :end-element
    (let [stack (:stack state)
          frame (peek stack)]
      (when-not frame
        (throw (parse-error "закрывающий тег без открывающего"
                            {:tag (:tag ev)})))
      (when-not (= (:tag ev) (:tag frame))
        (throw (parse-error "несовпадение открывающего и закрывающего тегов"
                            {:open (:tag frame) :close (:tag ev)})))
      (let [node (into [(:tag frame) (:attrs frame)]
                       (:children-rev frame))
            stack' (pop stack)]
        (if (seq stack')
          (assoc state :stack
                 (conj (pop stack')
                       (update (peek stack') :children-rev conj node)))
          (assoc state :stack stack' :root node))))

    state))

(defn parse
  "Потоково разбирает EDN-строку, Reader или поток событий в нормализованное
  дерево (как `sexp-xml.core/parse`). Бросает исключение, если корень не узел."
  [source]
  (let [state (reduce parse-step
                      {:stack [] :root nil :top-level nil}
                      (ensure-events source))]
    (when (seq (:stack state))
      (throw (parse-error "поток событий завершился с незакрытыми узлами")))
    (if (some? (:root state))
      (:root state)
      (throw (ex-info "EDN не содержит корректного узла дерева"
                      {:value (:top-level state)})))))

(defn fold-events
  "Чистый аналог push-обработчика SAX: сворачивает поток событий `source`
  функцией `(f state event)` слева направо. Начальное состояние — `init`."
  [f init source]
  (reduce f init (ensure-events source)))

;; ---------------------------------------------------------------------------
;; Потоковая валидация и трансформация
;; ---------------------------------------------------------------------------

(defn validate
  "Потоково валидирует документ `source` (EDN-строку, Reader или поток
  событий) по схеме. Результат и формат ошибок совпадают с
  `sexp-xml.schema/validate`."
  [source schema]
  (schema/validate-events (ensure-events source) schema))

(defn- render-leaf [v]
  (cond
    (xslt/raw? v) (xslt/raw-value v)
    (nil? v) ""
    (core/scalar? v) (xslt/escape-html (str v))
    :else (throw (ex-info "Невозможно отрисовать значение" {:value v}))))

(defn- render-step [state ev rules default-rule]
  (case (:event ev)
    :start-element
    (update state :stack conj
            {:tag (:tag ev)
             :attrs (or (:attrs ev) {})
             :items-rev []})

    :text
    (let [v (:value ev)
          rendered (render-leaf v)]
      (if (seq (:stack state))
        (update-top state update :items-rev conj [v rendered])
        (update state :out conj rendered)))

    :end-element
    (let [stack (:stack state)
          frame (peek stack)]
      (when-not frame
        (throw (parse-error "закрывающий тег без открывающего"
                            {:tag (:tag ev)})))
      (when-not (= (:tag ev) (:tag frame))
        (throw (parse-error "несовпадение открывающего и закрывающего тегов"
                            {:open (:tag frame) :close (:tag ev)})))
      (let [items (:items-rev frame)
            children (mapv first items)
            rendered-children (apply str (map second items))
            node (into [(:tag frame) (:attrs frame)] children)
            rule (get rules (:tag frame) default-rule)
            raw-out (rule node rendered-children)
            out-str (if (xslt/raw? raw-out) (xslt/raw-value raw-out) (str raw-out))
            stack' (pop stack)]
        (if (seq stack')
          (assoc state :stack
                 (conj (pop stack')
                       (update (peek stack') :items-rev conj [node out-str])))
          (assoc state :stack stack' :out (conj (:out state) out-str)))))

    state))

(defn render
  "Потоково трансформирует документ `source` (EDN-строку, Reader или поток
  событий) по правилам XSLT. Правила те же, что у `sexp-xml.xslt/render`;
  результат совпадает с обычным рендерингом дерева."
  [source rules]
  (let [[rules default-rule] (xslt/prepare-rules rules)
        state (reduce (fn [st ev] (render-step st ev rules default-rule))
                      {:stack [] :out []}
                      (ensure-events source))]
    (when (seq (:stack state))
      (throw (parse-error "поток событий завершился с незакрытыми узлами")))
    (apply str (reverse (:out state)))))
