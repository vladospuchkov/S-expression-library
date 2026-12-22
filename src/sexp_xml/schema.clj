(ns sexp-xml.schema
  "Декларативный валидатор дерева по схеме (упрощённая XML Schema).

  Схема — Clojure-мапа:

      {:root :catalog
       :tags {:catalog {:attrs {:id {:type :string :required true}}
                        :children {:category {:min 1 :max 10}}
                        :text-type :none}
              :title   {:children :none
                        :text-type :string}}}

  Поддерживаемые типы значений: `:string`, `:int`, `:float`, `:bool`,
  `:keyword`, `:any`. Дополнительно для текста допустимо `:none`."
  (:require [sexp-xml.core :as core]))

;; ---------------------------------------------------------------------------
;; Константы и вспомогательные предикаты
;; ---------------------------------------------------------------------------

(def ^:private attr-types #{:string :int :float :bool :keyword :any})

(def ^:private text-types #{:none :any :string :int :float :bool :keyword})

(defn- error
  "Конструирует описание ошибки валидации."
  [code tag-path index-path message]
  {:code code
   :path (vec tag-path)
   :index-path (vec index-path)
   :message message})

(defn- value-of-type?
  "Проверяет, что значение `v` соответствует типу `t` схемы."
  [v t]
  (case t
    :string (string? v)
    :int (integer? v)
    :float (number? v)
    :bool (boolean? v)
    :keyword (keyword? v)
    :any true
    false))

(defn- type-name [t]
  (if (keyword? t) (name t) (pr-str t)))

;; ---------------------------------------------------------------------------
;; Нормализация описаний схемы
;; ---------------------------------------------------------------------------

(defn- attr-rule
  "Нормализует описание атрибута к виду `{:type ... :required bool}`.
  Краткая форма `:string` эквивалентна `{:type :string :required false}`."
  [spec]
  (cond
    (keyword? spec) {:type spec :required false}
    (map? spec) (merge {:type :any :required false} spec)
    :else nil))

(defn- normalize-count
  "Нормализует ограничение количества детей к виду `{:min n :max m-or-nil}`.
  `:max :any` или `nil` означают отсутствие верхней границы.
  Число `n` трактуется как точное количество."
  [c]
  (cond
    (nil? c) {}
    (map? c) (let [min-v (get c :min 0)
                   max-v (get c :max)]
               (cond
                 (and (integer? min-v) (neg? min-v)) {:invalid c}
                 (and (some? max-v) (not= max-v :any) (not (integer? max-v))) {:invalid c}
                 (and (integer? max-v) (integer? min-v) (> min-v max-v)) {:invalid c}
                 :else {:min min-v
                        :max (when (and (some? max-v) (not= max-v :any)) max-v)}))
    (and (integer? c) (not (neg? c))) {:min c :max c}
    :else {:invalid c}))

(defn- child-spec
  "Нормализует описание `:children` к одной из форм:

  * `{:mode :any :count ...}` — разрешены любые дочерние теги;
  * `{:mode :none}` — дочерних элементов быть не должно;
  * `{:mode :map :rules {tag count-rule}}` — белый список тегов;
  * `{:mode :invalid :value ...}` — некорректное описание."
  [spec]
  (cond
    (nil? spec) {:mode :any}
    (= spec :any) {:mode :any}
    (= spec :none) {:mode :none}
    (map? spec)
    (if (contains? spec :any)
      {:mode :any :count (normalize-count (:any spec))}
      {:mode :map
       :rules (into {} (map (fn [[tag c]] [tag (normalize-count c)])) spec)})
    (or (vector? spec) (set? spec) (sequential? spec))
    {:mode :map :rules (into {} (map (fn [tag] [tag {}])) spec)}
    :else {:mode :invalid :value spec}))

;; ---------------------------------------------------------------------------
;; Проверка корректности самой схемы
;; ---------------------------------------------------------------------------

(defn- count-schema-errors [count-rule tag-path context]
  (if (contains? count-rule :invalid)
    [(error :invalid-schema tag-path []
            (str "Некорректное ограничение количества для " context ": "
                 (pr-str (:invalid count-rule))))]
    []))

(defn- child-schema-errors [spec tag-path]
  (let [rule (child-spec spec)]
    (case (:mode rule)
      :invalid
      [(error :invalid-schema tag-path []
              (str "Некорректное описание :children у <" (name (first tag-path)) ">: "
                   (pr-str (:value rule))))]

      :any
      (count-schema-errors (:count rule) tag-path "любых дочерних элементов")

      :none
      []

      :map
      (mapcat (fn [[child-tag count-rule]]
                (concat
                 (when-not (keyword? child-tag)
                   [(error :invalid-schema tag-path []
                           (str "Тег в :children должен быть ключевым словом, получено: "
                                (pr-str child-tag)))])
                 (count-schema-errors count-rule tag-path
                                      (str "тега <" (if (keyword? child-tag) (name child-tag) child-tag) ">"))))
              (:rules rule)))))

(defn- attrs-schema-errors [attrs tag-path]
  (cond
    (nil? attrs) []
    (= attrs :any) []
    (not (map? attrs))
    [(error :invalid-schema tag-path [] ":attrs должен быть мапой или :any")]

    :else
    (mapcat (fn [[attr-name spec]]
              (let [rule (attr-rule spec)]
                (cond
                  (not (keyword? attr-name))
                  [(error :invalid-schema tag-path []
                          (str "Имя атрибута должно быть ключевым словом: " (pr-str attr-name)))]

                  (nil? rule)
                  [(error :invalid-schema tag-path []
                          (str "Некорректное описание атрибута " (name attr-name) ": " (pr-str spec)))]

                  (not (contains? attr-types (:type rule)))
                  [(error :invalid-schema tag-path []
                          (str "Неизвестный тип :" (type-name (:type rule))
                               " атрибута " (name attr-name)))]

                  (not (boolean? (:required rule)))
                  [(error :invalid-schema tag-path []
                          (str ":required атрибута " (name attr-name) " должен быть true/false"))]

                  :else [])))
            attrs)))

(defn- tag-schema-errors [tag spec]
  (let [tag-path [tag]]
    (cond
      (not (keyword? tag))
      [(error :invalid-schema [] [] (str "Тег схемы должен быть ключевым словом: " (pr-str tag)))]

      (not (map? spec))
      [(error :invalid-schema tag-path [] (str "Описание тега <" (name tag) "> должно быть мапой"))]

      :else
      (concat
       (attrs-schema-errors (:attrs spec) tag-path)
       (child-schema-errors (:children spec) tag-path)
       (when (and (contains? spec :text-type)
                  (not (contains? text-types (:text-type spec))))
         [(error :invalid-schema tag-path []
                 (str "Неизвестный :text-type у <" (name tag) ">: "
                      (pr-str (:text-type spec))))])))))

(defn- schema-errors
  "Возвращает вектор ошибок структуры самой схемы (пустой, если схема корректна)."
  [schema]
  (cond
    (not (map? schema))
    [(error :invalid-schema [] [] "Схема должна быть мапой")]

    (not (map? (:tags schema)))
    [(error :invalid-schema [] [] "Схема должна содержать мапу :tags")]

    (and (contains? schema :root) (not (keyword? (:root schema))))
    [(error :invalid-schema [] [] ":root схемы должен быть ключевым словом")]

    :else
    (vec (concat
          (when (and (contains? schema :root)
                     (not (contains? (:tags schema) (:root schema))))
            [(error :invalid-schema [] []
                    (str "Корневой тег <" (name (:root schema)) "> не описан в :tags"))])
          (mapcat (fn [[tag spec]] (tag-schema-errors tag spec)) (:tags schema))))))

;; ---------------------------------------------------------------------------
;; Валидация атрибутов
;; ---------------------------------------------------------------------------

(defn- validate-attrs [node tag-schema tag-path index-path]
  (let [actual (core/attrs node)
        spec (:attrs tag-schema)]
    (if (= spec :any)
      []
      (let [spec (or spec {})
            tag-name (name (core/tag node))]
        (concat
         ;; отсутствующие обязательные атрибуты
         (for [[k raw-rule] spec
               :let [rule (attr-rule raw-rule)]
               :when (and (:required rule) (not (contains? actual k)))]
           (error :missing-attribute tag-path index-path
                  (str "У <" tag-name "> отсутствует обязательный атрибут " (name k))))

         ;; неверные типы присутствующих атрибутов
         (for [[k raw-rule] spec
               :let [rule (attr-rule raw-rule)]
               :when (contains? actual k)
               :let [v (get actual k)]
               :when (not (value-of-type? v (:type rule)))]
           (error :invalid-attribute-type tag-path index-path
                  (str "Атрибут " (name k) " у <" tag-name "> имеет значение "
                       (pr-str v) ", ожидается тип :" (type-name (:type rule)))))

         ;; неизвестные атрибуты
         (for [k (keys actual)
               :when (not (contains? spec k))]
           (error :unknown-attribute tag-path index-path
                  (str "Неизвестный атрибут " (name k) " у <" tag-name ">"))))))))

;; ---------------------------------------------------------------------------
;; Валидация текста и дочерних элементов
;; ---------------------------------------------------------------------------

(defn- primitive-children [node]
  (filterv core/scalar? (core/children node)))

(defn- invalid-children [node]
  (filterv #(and (not (core/node? %))
                 (not (core/scalar? %))
                 (some? %))
           (core/children node)))

(defn- validate-text [node tag-schema tag-path index-path]
  (let [spec (get tag-schema :text-type :any)
        prims (primitive-children node)
        tag-name (name (core/tag node))]
    (case spec
      :any
      []

      :none
      (if (seq prims)
        [(error :unexpected-text tag-path index-path
                (str "Узел <" tag-name "> не должен содержать текст, найдено: "
                     (pr-str (mapv str prims))))]
        [])

      (:string :int :float :bool :keyword)
      (concat
       (when (empty? prims)
         [(error :missing-text tag-path index-path
                 (str "Узел <" tag-name "> должен содержать текст типа :" (name spec)))])
       (for [v prims
             :when (not (value-of-type? v spec))]
         (error :invalid-text-type tag-path index-path
                (str "Текст узла <" tag-name "> имеет значение " (pr-str v)
                     ", ожидается тип :" (name spec)))))

      [(error :invalid-schema tag-path index-path
              (str "Неизвестный :text-type у <" tag-name ">: " (pr-str spec)))])))

(defn- indexed-node-children
  "Возвращает пары `[индекс-в-children дочерний-узел]` только для узлов."
  [node]
  (keep-indexed (fn [i c] (when (core/node? c) [i c])) (core/children node)))

(defn- validate-counts [child-nodes tag-path index-path count-rule tag-name context]
  (when count-rule
    (let [n (count child-nodes)
          min-v (:min count-rule 0)
          max-v (:max count-rule)]
      (when (or (< n min-v) (and max-v (> n max-v)))
        [(error :child-count tag-path index-path
                (str "Узел <" tag-name "> содержит " n " " context
                     ", допустимо: от " min-v " до "
                     (if max-v (str max-v) "бесконечности")))]))))

(declare validate-node)

(defn- validate-children [node tag-schema tag-path index-path schema]
  (let [spec (child-spec (get tag-schema :children :any))
        tag-name (name (core/tag node))
        indexed (indexed-node-children node)
        child-nodes (mapv second indexed)]
    (case (:mode spec)
      :any
      (concat
       (validate-counts child-nodes tag-path index-path (:count spec) tag-name "дочерних элементов")
       (mapcat (fn [[i child]]
                 (let [ct (core/tag child)]
                   ;; При :children :any неизвестные теги допустимы;
                   ;; описанные в схеме — валидируются рекурсивно.
                   (if (contains? (:tags schema) ct)
                     (validate-node child schema (conj tag-path ct) (conj index-path i))
                     [])))
               indexed))

      :none
      (if (seq child-nodes)
        [(error :unexpected-child tag-path index-path
                (str "Листовой узел <" tag-name "> не должен иметь дочерних элементов, найдено: "
                     (pr-str (mapv core/tag child-nodes))))]
        [])

      :map
      (let [rules (:rules spec)
            counts (frequencies (map core/tag child-nodes))
            unexpected (for [[i child] indexed
                             :let [ct (core/tag child)]
                             :when (not (contains? rules ct))]
                         (error :unexpected-child (conj tag-path ct) (conj index-path i)
                                (str "Дочерний тег <" (name ct) "> не разрешён внутри <" tag-name ">")))
            count-errors (for [[ct rule] rules
                               :let [n (get counts ct 0)
                                     min-v (:min rule 0)
                                     max-v (:max rule)]
                               :when (or (< n min-v) (and max-v (> n max-v)))]
                           (error :child-count tag-path index-path
                                  (str "Узел <" tag-name "> содержит " n " элементов <" (name ct)
                                       ">, допустимо: от " min-v " до "
                                       (if max-v (str max-v) "бесконечности"))))
            recurse (mapcat (fn [[i child]]
                              (let [ct (core/tag child)]
                                (if (contains? rules ct)
                                  (validate-node child schema (conj tag-path ct) (conj index-path i))
                                  [])))
                            indexed)]
        (concat unexpected count-errors recurse))

      ;; Некорректная схема уже отловлена в schema-errors; здесь — защита.
      [(error :invalid-schema tag-path index-path
              (str "Некорректное описание :children у <" tag-name ">"))])))

;; ---------------------------------------------------------------------------
;; Валидация узла и дерева
;; ---------------------------------------------------------------------------

(defn- validate-node
  "Валидирует узел `node` и (при необходимости) его поддерево."
  [node schema tag-path index-path]
  (let [node-tag (core/tag node)
        tag-schema (get-in schema [:tags node-tag])]
    (concat
     ;; Некорректные (не примитивные и не узловые) дочерние значения.
     (for [v (invalid-children node)]
       (error :invalid-child tag-path index-path
              (str "Недопустимое дочернее значение у <" (name node-tag) ">: " (pr-str v))))

     (if (nil? tag-schema)
       [(error :unknown-tag tag-path index-path
               (str "Тег <" (name node-tag) "> не описан в схеме"))]
       (concat
        (validate-attrs node tag-schema tag-path index-path)
        (validate-text node tag-schema tag-path index-path)
        (validate-children node tag-schema tag-path index-path schema))))))

(defn- validate-tree [tree schema]
  (if-not (core/node? tree)
    [(error :invalid-tree [] [] "Корень дерева должен быть узлом вида [:tag ...]")]
    (let [root-tag (core/tag tree)
          expected (:root schema)
          root-error (when (and expected (not= expected root-tag))
                       [(error :root-tag [root-tag] []
                               (str "Ожидался корневой тег <" (name expected)
                                    ">, получен <" (name root-tag) ">"))])]
      (concat root-error (validate-node tree schema [root-tag] [])))))

(defn validate
  "Валидирует дерево `tree` по схеме `schema`.

  Возвращает:
  * `{:valid? true}` — если ошибок нет;
  * `{:valid? false :errors [...]}` — если есть ошибки.

  Каждая ошибка — мапа с ключами:
  * `:code`       — ключевое слово кода ошибки;
  * `:path`       — вектор тегов от корня к проблемному узлу;
  * `:index-path` — вектор индексов среди дочерних значений от корня;
  * `:message`    — понятное описание проблемы на русском языке."
  [tree schema]
  (let [schema-errs (schema-errors schema)]
    (if (seq schema-errs)
      {:valid? false :errors (vec schema-errs)}
      (let [errs (vec (validate-tree tree schema))]
        (if (seq errs)
          {:valid? false :errors errs}
          {:valid? true})))))

;; ---------------------------------------------------------------------------
;; Потоковая валидация по SAX-событиям
;; ---------------------------------------------------------------------------

(defn- update-top-frame [state f & args]
  (update state :stack
          (fn [stack]
            (conj (pop stack) (apply f (peek stack) args)))))

(defn- validate-child-end
  "Проверяет итоговые ограничения на количество детей закрытого узла."
  [frame]
  (let [rule (:child-rule frame)
        mode (:mode rule)
        tag-name (name (:tag frame))
        path (:path frame)
        index-path (:index-path frame)]
    (case mode
      :any
      (if-let [count-rule (:count rule)]
        (let [n (:child-count frame)
              min-v (:min count-rule 0)
              max-v (:max count-rule)]
          (if (or (< n min-v) (and max-v (> n max-v)))
            [(error :child-count path index-path
                    (str "Узел <" tag-name "> содержит " n " дочерних элементов, допустимо: от "
                         min-v " до " (if max-v (str max-v) "бесконечности")))]
            []))
        [])

      :none
      (if (seq (:child-tags frame))
        [(error :unexpected-child path index-path
                (str "Листовой узел <" tag-name "> не должен иметь дочерних элементов, найдено: "
                     (pr-str (vec (:child-tags frame)))))]
        [])

      :map
      (mapcat (fn [[ct count-rule]]
                (let [n (get (:counts frame) ct 0)
                      min-v (:min count-rule 0)
                      max-v (:max count-rule)]
                  (when (or (< n min-v) (and max-v (> n max-v)))
                    [(error :child-count path index-path
                            (str "Узел <" tag-name "> содержит " n " элементов <" (name ct)
                                 ">, допустимо: от " min-v " до "
                                 (if max-v (str max-v) "бесконечности")))])))
              (:rules rule))

      :invalid
      [(error :invalid-schema path index-path
              (str "Некорректное описание :children у <" tag-name ">"))])))

(defn- validate-start-element [state ev schema]
  (let [{:keys [stack errors root-seen?]} state
        tag (:tag ev)
        attrs (or (:attrs ev) {})
        root? (empty? stack)
        parent (peek stack)
        default-path (if parent (conj (:path parent) tag) [tag])
        default-index (if parent (conj (:index-path parent) (:child-index ev 0)) [])
        path (vec (or (:path ev) default-path))
        index-path (vec (or (:index-path ev) default-index))
        tag-schema (get-in schema [:tags tag])
        root-errors (when root?
                      (let [expected (:root schema)]
                        (if (and expected (not= expected tag))
                          [(error :root-tag [tag] []
                                  (str "Ожидался корневой тег <" (name expected)
                                       ">, получен <" (name tag) ">"))]
                          [])))
        [parent' parent-errors candidate-active?]
        (if (nil? parent)
          [nil [] true]
          (if-not (:active? parent)
            [parent [] false]
            (let [rule (:child-rule parent)
                  mode (:mode rule)
                  ct tag
                  parent-tag-name (name (:tag parent))]
              (case mode
                :any
                [(update parent :child-count inc)
                 []
                 (contains? (:tags schema) ct)]

                :none
                [(update parent :child-tags conj ct)
                 []
                 false]

                :map
                (if (contains? (:rules rule) ct)
                  [(update-in parent [:counts ct] (fnil inc 0))
                   []
                   true]
                  [parent
                   [(error :unexpected-child path index-path
                           (str "Дочерний тег <" (name ct)
                                "> не разрешён внутри <" parent-tag-name ">"))]
                   false])

                :invalid
                [parent [] false]))))
        node-active? (and candidate-active? (some? tag-schema))
        unknown-errors (when (and candidate-active? (nil? tag-schema))
                         [(error :unknown-tag path index-path
                                 (str "Тег <" (name tag) "> не описан в схеме"))])
        attr-errors (when node-active?
                      (validate-attrs [tag attrs] tag-schema path index-path))
        frame (if node-active?
                {:tag tag
                 :tag-schema tag-schema
                 :attrs attrs
                 :path path
                 :index-path index-path
                 :active? true
                 :child-rule (child-spec (get tag-schema :children :any))
                 :prims-rev []
                 :child-count 0
                 :child-tags []
                 :counts {}}
                {:tag tag :path path :index-path index-path :active? false})
        stack' (cond-> (if parent (conj (pop stack) parent') stack)
                 true (conj frame))]
    (-> state
        (assoc :stack stack'
               :root-seen? (or root-seen? root?)
               :errors (into errors
                             (concat root-errors parent-errors
                                     unknown-errors attr-errors))))))

(defn- validate-text-event [state ev]
  (if (empty? (:stack state))
    state
    (let [frame (peek (:stack state))
          v (:value ev)]
      (if-not (:active? frame)
        state
        (cond
          (nil? v) state

          (core/scalar? v)
          (update-top-frame state update :prims-rev conj v)

          :else
          (update state :errors conj
                  (error :invalid-child (:path frame) (:index-path frame)
                         (str "Недопустимое дочернее значение у <" (name (:tag frame)) ">: "
                              (pr-str v)))))))))

(defn- validate-end-element [state ev]
  (let [stack (:stack state)
        frame (peek stack)]
    (when-not frame
      (throw (ex-info "Закрывающий тег без открывающего в потоке событий"
                      {:event ev})))
    (when-not (= (:tag ev) (:tag frame))
      (throw (ex-info "Несовпадение тегов в потоке событий"
                      {:open (:tag frame) :close (:tag ev)})))
    (let [errors' (if (:active? frame)
                    (let [{:keys [tag tag-schema attrs path index-path prims-rev]} frame
                          prims (vec (reverse prims-rev))
                          text-errors (validate-text (into [tag attrs] prims)
                                                     tag-schema path index-path)
                          child-errors (validate-child-end frame)]
                      (concat text-errors child-errors))
                    [])]
      (-> state
          (assoc :stack (pop stack))
          (update :errors into errors')))))

(defn validate-events
  "Валидирует поток SAX-событий `events` по схеме `schema`.

  Возвращает тот же результат и те же описания ошибок, что и `validate`,
  но не требует построения дерева документа. Схема проверяется до чтения
  событий; ошибки в схеме возвращаются сразу."
  [events schema]
  (let [schema-errs (schema-errors schema)]
    (if (seq schema-errs)
      {:valid? false :errors (vec schema-errs)}
      (let [state (reduce (fn [st ev]
                            (case (:event ev)
                              :start-element (validate-start-element st ev schema)
                              :text (validate-text-event st ev)
                              :end-element (validate-end-element st ev)
                              (:start-document :end-document) st
                              (throw (ex-info "Неизвестное событие потока"
                                              {:event ev}))))
                          {:stack [] :errors [] :root-seen? false}
                          events)
            _ (when (seq (:stack state))
                (throw (ex-info "Поток событий завершился с незакрытыми узлами"
                                {:stack-depth (count (:stack state))})))
            errors (if (:root-seen? state)
                     (:errors state)
                     (conj (:errors state)
                           (error :invalid-tree [] []
                                  "Корень дерева должен быть узлом вида [:tag ...]")))]
        (if (seq errors)
          {:valid? false :errors (vec errors)}
          {:valid? true})))))
