(ns sexp-xml.path
  "Упрощённый язык путей (XPath-подобный) и функциональная модификация дерева.

  Путь — вектор шагов. Поддерживаются:

  * `:tag`      — переход к дочерним узлам с указанным тегом;
  * `path/descendant` (он же `(keyword \"//\")`, `:descendant`,
    `:descendant-or-self` и `\"//\"`) — ось descendant-or-self для следующего
    шага; в XPath ей соответствует `://`;
  * `:ancestor` — ось предков (родитель, дед, ... до корня);
  * `:ancestor-or-self` — ось предков, включая сам узел;
  * `:following-sibling` — ось следующих братьев-элементов;
  * `:preceding-sibling` — ось предыдущих братьев-элементов;
  * `:..`       — переход к родителю;
  * `:.`        — текущий узел;
  * `:*`        — все дочерние элементы (любые теги);
  * `{:a 1}`    — фильтр по совпадению атрибутов;
  * `(fn [node] ...)` — произвольный предикат по узлу;
  * `0, 1, ...` — выбор элемента по индексу (0-based) из текущего множества;
  * `:first`, `:last` — первый/последний элемент текущего множества.

  Оси — это маркеры, задающие множество кандидатов для следующего шага
  (тега, `:*`, фильтра, `:.`, индекса или `:first`/`:last`). Если ось стоит
  в конце пути, возвращаются все элементы оси. Обратные оси (`:ancestor`,
  `:ancestor-or-self`, `:preceding-sibling`) выдают узлы от ближайшего
  к дальнему, как в XPath.

  Все функции чистые: исходное дерево не изменяется."
  (:require [clojure.zip :as zip]
            [sexp-xml.core :as core]))

(def descendant
  "Ключ-маркер оси descendant-or-self (аналог записи `://` в XPath).

  В Clojure литерал `://` не читается как ключевое слово, поэтому используйте
  этот ключ: `[path/descendant :item]` или `[(keyword \"//\") :item]`.
  Также принимаются ключевое слово `:descendant` и строка `\"//\"`."
  (keyword "//"))

(def ^:private axis-steps
  {descendant :descendant-or-self
   :descendant :descendant-or-self
   :descendant-or-self :descendant-or-self
   "//" :descendant-or-self
   :ancestor :ancestor
   :ancestor-or-self :ancestor-or-self
   :following-sibling :following-sibling
   :preceding-sibling :preceding-sibling})

(defn- axis-of [step]
  (get axis-steps step))

;; ---------------------------------------------------------------------------
;; Zipper для узлов дерева
;; ---------------------------------------------------------------------------

(defn- branch? [x]
  (core/node? x))

(defn- children-fn [x]
  (if (core/node? x) (core/children x) []))

(defn- make-node [node children]
  (into [(core/tag node) (core/attrs node)] children))

(defn- tree-zip
  "Создаёт zipper, у которого корень — весь узел `tree`, а дочерние элементы —
  только семантические дети (без тега и мапы атрибутов)."
  [tree]
  (zip/zipper branch? children-fn make-node tree))

(defn- child-locs
  "Возвращает вектор zipper-локаций непосредственных детей локации `loc`."
  [loc]
  (loop [l (zip/down loc)
         acc []]
    (if (nil? l)
      acc
      (recur (zip/right l) (conj acc l)))))

(defn- subtree-locs
  "Возвращает все локации поддерева, начиная с `loc` (включая примитивы)."
  [loc]
  (cons loc (mapcat subtree-locs (child-locs loc))))

(defn- descendants-or-self
  "Все локации поддеревьев для каждой локации из `locs`."
  [locs]
  (mapcat subtree-locs locs))

(defn- ancestor-locs
  "Предки локации от ближайшего (родителя) к дальнему (корню)."
  [loc]
  (loop [l (zip/up loc)
         acc []]
    (if (nil? l)
      acc
      (recur (zip/up l) (conj acc l)))))

(defn- following-sibling-locs
  "Братья-элементы справа от локации в порядке документа."
  [loc]
  (loop [l (zip/right loc)
         acc []]
    (if (nil? l)
      acc
      (recur (zip/right l)
             (if (core/node? (zip/node l)) (conj acc l) acc)))))

(defn- preceding-sibling-locs
  "Братья-элементы слева от локации от ближайшего к дальнему."
  [loc]
  (loop [l (zip/left loc)
         acc []]
    (if (nil? l)
      acc
      (recur (zip/left l)
             (if (core/node? (zip/node l)) (conj acc l) acc)))))

(defn- axis-locs
  "Вычисляет множество локаций для оси `axis` от `locs`."
  [locs axis]
  (case axis
    :descendant-or-self (descendants-or-self locs)
    :ancestor (mapcat ancestor-locs locs)
    :ancestor-or-self (mapcat #(cons % (ancestor-locs %)) locs)
    :following-sibling (mapcat following-sibling-locs locs)
    :preceding-sibling (mapcat preceding-sibling-locs locs)))

(defn- index-path
  "Путь локации от корня в виде вектора индексов среди семантических детей."
  [loc]
  (loop [l loc
         acc ()]
    (if-let [p (zip/up l)]
      (recur p (cons (count (zip/lefts l)) acc))
      (vec acc))))

(defn- distinct-locs
  "Удаляет дубликаты локаций, сохраняя порядок. Сравнение — по index-path."
  [locs]
  (second
   (reduce (fn [[seen acc] loc]
             (let [p (index-path loc)]
               (if (contains? seen p)
                 [seen acc]
                 [(conj seen p) (conj acc loc)])))
           [#{} []]
           locs)))

(defn- loc-at
  "Находит локацию по `index-path` от корня заново построенного zipper."
  [root index-path]
  (loop [loc (tree-zip root)
         [i & more] index-path]
    (if (nil? i)
      loc
      (let [child (loop [c (zip/down loc)
                         n (long i)]
                    (cond
                      (nil? c) nil
                      (zero? n) c
                      :else (recur (zip/right c) (dec n))))]
        (if (nil? child)
          nil
          (recur child more))))))

;; ---------------------------------------------------------------------------
;; Предикаты и шаги
;; ---------------------------------------------------------------------------

(defn- attr-match?
  "Проверяет, что узел является узлом и все пары из `pred` совпадают с его
  атрибутами (сравнение через `=`)."
  [node pred]
  (and (core/node? node)
       (let [a (core/attrs node)]
         (every? (fn [[k v]] (= v (get a k))) pred))))

(defn- child-node-locs
  "Локации дочерних элементов (только узлы, без примитивов) для `locs`."
  [locs]
  (for [loc locs
        c (child-locs loc)
        :when (core/node? (zip/node c))]
    c))

(defn- apply-step
  "Применяет один шаг пути к состоянию `{:locs [...] :axis kw-or-nil :initial? bool}`.
  `:axis` — ожидающая ось (`:descendant-or-self`, `:ancestor` и т. п.):
  следующий шаг работает с её кандидатами, а не только с текущими локациями.
  `:initial?` означает, что это первый шаг пути: если он совпадает с тегом
  корня, выбирается сам корень (XPath-подобный абсолютный путь `[:catalog ...]`)."
  [{:keys [locs axis initial?]} step]
  (let [pool (if axis (distinct-locs (axis-locs locs axis)) locs)
        root-loc (first locs)]
    (cond
      (axis-of step)
      {:locs (if axis pool locs)
       :axis (axis-of step)
       :initial? false}

      (= step :..)
      {:locs (distinct-locs (keep zip/up pool)) :axis nil :initial? false}

      (= step :.)
      {:locs (distinct-locs pool) :axis nil :initial? false}

      (= step :*)
      {:locs (distinct-locs
              (if axis
                (filter #(core/node? (zip/node %)) pool)
                (child-node-locs locs)))
       :axis nil :initial? false}

      (or (= step :first) (= step :last))
      {:locs (let [v (vec pool)]
               (if (empty? v)
                 []
                 [(if (= step :first) (first v) (last v))]))
       :axis nil :initial? false}

      (keyword? step)
      (cond
        ;; Первый шаг может адресовать сам корневой узел.
        (and initial?
             (not axis)
             root-loc
             (core/node? (zip/node root-loc))
             (= step (core/tag (zip/node root-loc))))
        {:locs [root-loc] :axis nil :initial? false}

        :else
        {:locs (distinct-locs
                (if axis
                  (filter #(and (core/node? (zip/node %))
                                (= step (core/tag (zip/node %))))
                          pool)
                  (for [loc locs
                        c (child-locs loc)
                        :when (and (core/node? (zip/node c))
                                   (= step (core/tag (zip/node c))))]
                    c)))
         :axis nil :initial? false})

      (map? step)
      {:locs (distinct-locs (filter #(attr-match? (zip/node %) step) pool))
       :axis nil :initial? false}

      (fn? step)
      {:locs (distinct-locs (filter #(step (zip/node %)) pool))
       :axis nil :initial? false}

      (integer? step)
      {:locs (let [v (vec pool)
                   i (long step)]
               (if (and (<= 0 i) (< i (count v)))
                 [(nth v (int i))]
                 []))
       :axis nil :initial? false}

      :else
      (throw (ex-info (str "Недопустимый шаг пути: " (pr-str step))
                      {:step step})))))

(defn- normalize-path [path]
  (when-not (vector? path)
    (throw (ex-info "Путь должен быть вектором шагов" {:path path})))
  path)

(defn- run-path
  "Выполняет путь от корневой локации и возвращает вектор локаций."
  [root-loc path]
  (normalize-path path)
  (let [{:keys [locs axis]}
        (reduce apply-step {:locs [root-loc] :axis nil :initial? true} path)]
    (if axis
      (distinct-locs
       (filter #(core/node? (zip/node %)) (axis-locs locs axis)))
      locs)))

;; ---------------------------------------------------------------------------
;; Публичный API
;; ---------------------------------------------------------------------------

(defn select
  "Возвращает вектор узлов дерева `tree`, подходящих под путь `path`.

  Примеры:
      (select tree [:catalog :category :item])
      (select tree [path/descendant :item {:in-stock true}])
      (select tree [path/descendant :price (fn [n] (< (core/text n) 500))])
      (select tree [path/descendant :item 0])"
  [tree path]
  (let [root-loc (tree-zip tree)]
    (mapv zip/node (run-path root-loc path))))

(defn select-one
  "Возвращает первый узел, подходящий под `path`, или `nil`."
  [tree path]
  (first (select tree path)))

(defn- deepest-first
  "Сортирует index-path от самых глубоких к самым поверхностным; при равной
  глубине — в обратном лексикографическом порядке (удобно для удаления)."
  [paths]
  (sort (fn [a b]
          (let [c (compare (count b) (count a))]
            (if (zero? c)
              (compare b a)
              c)))
        paths))

(defn transform-nodes
  "Функционально преобразует все узлы, выбранные путём `path`.

  `update-fn` получает нормализованный узел и возвращает новое значение
  (узел или примитив). Преобразования применяются от более глубоких узлов
  к более поверхностным, поэтому вложенные совпадения не теряются.
  Исходное дерево не мутируется."
  [tree path update-fn]
  (when-not (fn? update-fn)
    (throw (ex-info "update-fn должен быть функцией" {:update-fn update-fn})))
  (let [root-loc (tree-zip tree)
        paths (mapv index-path (run-path root-loc path))]
    (if (empty? paths)
      tree
      (let [result (reduce (fn [current p]
                             (if-let [loc (loc-at current p)]
                               (zip/root (zip/edit loc update-fn))
                               current))
                           tree
                           (deepest-first paths))]
        (if (core/node? result)
          (core/normalize result)
          result)))))

(defn remove-nodes
  "Удаляет из дерева все узлы, выбранные путём `path`.

  Если путь указывает на корень, возвращается `nil`.
  Исходное дерево не мутируется."
  [tree path]
  (let [root-loc (tree-zip tree)
        paths (mapv index-path (run-path root-loc path))]
    (if (empty? paths)
      tree
      (let [result (reduce (fn [current p]
                             (if (empty? p)
                               nil
                               (if (nil? current)
                                 nil
                                 (if-let [loc (loc-at current p)]
                                   (zip/root (zip/remove loc))
                                   current))))
                           tree
                           (deepest-first paths))]
        (if (core/node? result)
          (core/normalize result)
          result)))))
