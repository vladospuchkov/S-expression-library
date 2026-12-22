(ns sexp-xml.core
  "Базовые функции для работы с деревом в Hiccup-подобном формате.

  Узел имеет вид `[:tag {:attr \"value\"} child1 child2 ...]`.
  Словарь атрибутов опционален; листовые значения — примитивы
  (строки, числа, булевы значения, ключевые слова и т. п.)."
  (:require [clojure.edn :as edn]))

;; ---------------------------------------------------------------------------
;; Предикаты и проверки
;; ---------------------------------------------------------------------------

(defn scalar?
  "Истина, если `x` — допустимое листовое (примитивное) значение."
  [x]
  (or (string? x)
      (number? x)
      (boolean? x)
      (keyword? x)
      (symbol? x)
      (char? x)))

(defn node?
  "Истина, если `x` похож на узел дерева: непустой вектор с ключевым словом
  в позиции тега."
  [x]
  (boolean
   (and (vector? x)
        (seq x)
        (keyword? (first x)))))

(defn- ensure-node
  "Возвращает `node`, если это узел, иначе бросает IllegalArgumentException."
  [node]
  (when-not (node? node)
    (throw (IllegalArgumentException.
            (str "Ожидался узел вида [:tag ...], получено: " (pr-str node)))))
  node)

;; ---------------------------------------------------------------------------
;; Геттеры
;; ---------------------------------------------------------------------------

(defn tag
  "Возвращает тег узла (ключевое слово)."
  [node]
  (first (ensure-node node)))

(defn attrs
  "Возвращает мапу атрибутов узла. Если атрибутов нет — пустую мапу."
  [node]
  (ensure-node node)
  (let [candidate (second node)]
    (if (map? candidate) candidate {})))

(defn children
  "Возвращает вектор дочерних значений узла (без тега и мапы атрибутов)."
  [node]
  (ensure-node node)
  (if (map? (second node))
    (vec (drop 2 node))
    (vec (rest node))))

(defn attr
  "Возвращает значение атрибута `k` у узла `node`.
  При наличии третьего аргумента возвращает `default`, если атрибут отсутствует."
  ([node k] (get (attrs node) k))
  ([node k default] (get (attrs node) k default)))

(defn- scalar-leaves
  "Лениво возвращает последовательность всех примитивных листьев поддерева."
  [x]
  (cond
    (node? x) (mapcat scalar-leaves (children x))
    (scalar? x) [x]
    :else []))

(defn text
  "Возвращает текстовое содержимое узла или значения.

  Если во всём поддереве ровно один примитивный лист, возвращается сам лист
  с сохранением типа (например, число для `[:price 349]`). Если листьев
  несколько — возвращается их конкатенация в строку. Для пустого узла — `\"\"`.

  Такое поведение позволяет писать предикаты вида
  `(fn [node] (< (core/text node) 500))`."
  [x]
  (cond
    (node? x)
    (let [leaves (scalar-leaves x)
          n (count leaves)]
      (cond
        (zero? n) ""
        (and (= 1 n) (not (string? (first leaves)))) (first leaves)
        :else (apply str leaves)))

    (scalar? x) x
    :else ""))

(defn text-str
  "Всегда возвращает текстовое содержимое в виде строки."
  [x]
  (let [v (text x)]
    (if (string? v) v (str v))))

(defn child
  "Возвращает первый дочерний узел с тегом `t` или `nil`."
  [node t]
  (first (filter #(and (node? %) (= t (tag %))) (children node))))

(defn children-by-tag
  "Возвращает вектор дочерних узлов с тегом `t`."
  [node t]
  (filterv #(and (node? %) (= t (tag %))) (children node)))

;; ---------------------------------------------------------------------------
;; Нормализация и конструкторы
;; ---------------------------------------------------------------------------

(defn normalize
  "Приводит узел (рекурсивно) к единому виду: атрибутная мапа всегда
  присутствует, даже если она пустая. Примитивные листья сохраняются как есть.

  Функция идемпотентна: `(normalize (normalize node))` равен
  `(normalize node)`."
  [node]
  (ensure-node node)
  (into [(tag node) (attrs node)]
        (map (fn [c] (if (node? c) (normalize c) c))
             (children node))))

(defn with-text
  "Возвращает нормализованную копию узла, у которой все дочерние значения
  заменены одним значением `value`."
  [node value]
  (ensure-node node)
  [(tag node) (attrs node) value])

(defn with-children
  "Возвращает нормализованную копию узла с новым списком дочерних значений.
  Дочерние узлы рекурсивно нормализуются."
  [node new-children]
  (ensure-node node)
  (into [(tag node) (attrs node)]
        (map (fn [c] (if (node? c) (normalize c) c)))
        new-children))

;; ---------------------------------------------------------------------------
;; Сериализация / десериализация EDN
;; ---------------------------------------------------------------------------

(defn serialize
  "Сериализует дерево в EDN-строку. Узлы перед сериализацией нормализуются."
  [tree]
  (pr-str (if (node? tree) (normalize tree) tree)))

(defn parse
  "Читает EDN-строку и возвращает нормализованное дерево.
  Бросает исключение, если строка не содержит корректного узла."
  [s]
  (let [value (edn/read-string s)]
    (when-not (node? value)
      (throw (ex-info "EDN не содержит корректного узла дерева"
                      {:value value})))
    (normalize value)))

(defn save-edn!
  "Записывает дерево в файл `path` в формате EDN (UTF-8) и возвращает само дерево."
  [tree path]
  (spit path (serialize tree) :encoding "UTF-8")
  tree)

(defn load-edn
  "Читает и нормализует дерево из EDN-файла `path` (UTF-8)."
  [path]
  (parse (slurp path :encoding "UTF-8")))
