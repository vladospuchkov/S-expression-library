(ns sexp-xml.xslt
  "Трансформация дерева в HTML или текст по правилам (упрощённый XSLT).

  `rules` — мапа вида `{:tag (fn [node rendered-children] string)}`.
  Специальный ключ `:default` задаёт правило для тегов, которых нет в мапе.
  Если `:default` отсутствует, по умолчанию возвращаются только отрисованные
  дочерние элементы (pass-through).

  Текстовые листья автоматически экранируются. Для вставки «сырого» HTML
  используйте `raw`."
  (:require [clojure.string :as str]
            [sexp-xml.core :as core]))

;; ---------------------------------------------------------------------------
;; Экранирование и raw-вставки
;; ---------------------------------------------------------------------------

(defprotocol IRaw
  "Протокол для «сырых» HTML-фрагментов, не подлежащих экранированию."
  (raw-value [x]))

(deftype Raw [value]
  IRaw
  (raw-value [_] value)
  Object
  (toString [_] value))

(defn raw
  "Помечает строку как «сырой» HTML, который не нужно экранировать.
  Можно вернуть из правила или использовать как лист дерева."
  [s]
  (Raw. (str s)))

(defn raw?
  "Истина, если `x` — «сырое» HTML-значение, созданное функцией `raw`."
  [x]
  (instance? Raw x))

(defn escape-html
  "Экранирует спецсимволы HTML: `&`, `<`, `>`, `\"`, `'`."
  [s]
  (-> (str s)
      (str/replace "&" "&amp;")
      (str/replace "<" "&lt;")
      (str/replace ">" "&gt;")
      (str/replace "\"" "&quot;")
      (str/replace "'" "&#39;")))

(defn attrs->string
  "Рендерит мапу атрибутов в строку HTML-атрибутов.
  Значения экранируются; `nil`-атрибуты пропускаются.
  Порядок атрибутов детерминирован (по имени)."
  [attrs]
  (apply str
         (for [[k v] (sort-by (comp name key) attrs)
               :when (some? v)]
           (str " " (name k) "=\"" (escape-html (str v)) "\""))))

;; ---------------------------------------------------------------------------
;; Рендеринг
;; ---------------------------------------------------------------------------

(defn- render-node [x rules default-rule]
  (cond
    (raw? x)
    (raw-value x)

    (core/node? x)
    (let [node (core/normalize x)
          children (apply str (map #(render-node % rules default-rule)
                                   (core/children node)))
          rule (get rules (core/tag node) default-rule)
          out (rule node children)]
      (if (raw? out) (raw-value out) (str out)))

    (nil? x)
    ""

    (core/scalar? x)
    (escape-html (str x))

    :else
    (throw (ex-info "Невозможно отрисовать значение"
                    {:value x}))))

(defn- validate-rules [rules]
  (doseq [[k v] rules]
    (when-not (fn? v)
      (throw (ex-info (str "Правило " (pr-str k) " должно быть функцией")
                      {:rule k :value v}))))
  rules)

(defn prepare-rules
  "Проверяет правила и возвращает пару `[rules default-rule]`.
  Используется и деревом, и потоковым SAX-рендерером."
  [rules]
  (when-not (or (nil? rules) (map? rules))
    (throw (ex-info "Правила должны быть мапой" {:rules rules})))
  (let [rules (validate-rules (or rules {}))
        default-rule (or (:default rules)
                         (fn [_node children] children))]
    (when-not (fn? default-rule)
      (throw (ex-info "Правило :default должно быть функцией"
                      {:value default-rule})))
    [rules default-rule]))

(defn render
  "Рекурсивно отрисовывает дерево `tree` по правилам `rules`.

  Правила получают нормализованный узел и уже отрисованную строку детей.
  Текстовые листья экранируются автоматически. Правило может вернуть
  `(raw \"...\")`, чтобы вставить HTML без экранирования."
  [tree rules]
  (let [[rules default-rule] (prepare-rules rules)]
    (render-node tree rules default-rule)))
