(ns sexp-xml.path-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [sexp-xml.core :as core]
            [sexp-xml.path :as path]))

(def tree
  [:catalog {:id "root"}
   [:category {:id "books" :title "Books"}
    [:item {:id "b1" :in-stock true}
     [:title "Clojure"]
     [:price 100]
     [:tags [:tag "fp"] [:tag "clojure"]]]
    [:item {:id "b2" :in-stock false}
     [:title "Java"]
     [:price 200]]]
   [:category {:id "electronics" :title "Electronics"}
    [:item {:id "e1" :in-stock true}
     [:title "Keyboard"]
     [:price 300]]
    [:item {:id "e2" :in-stock true}
     [:title "Mouse"]
     [:price 50]]]])

(defn- ids [nodes]
  (mapv #(core/attr % :id) nodes))

(deftest select-direct-children-test
  (is (= [tree] (path/select tree [])))
  (is (= [tree] (path/select tree [:catalog])))
  (is (= ["books" "electronics"] (ids (path/select tree [:catalog :category]))))
  (is (= ["b1" "b2" "e1" "e2"] (ids (path/select tree [:catalog :category :item]))))
  (is (= ["Clojure" "Java" "Keyboard" "Mouse"]
         (mapv core/text (path/select tree [:catalog :category :item :title]))))
  (testing "несуществующие теги и пустые результаты"
    (is (= [] (path/select tree [:catalog :missing])))
    (is (= [] (path/select tree [:catalog :category :item :missing])))
    (is (= [] (path/select tree [:catalog :category :item :title :too-deep])))))

(deftest select-descendant-test
  (is (= ["b1" "b2" "e1" "e2"] (ids (path/select tree [path/descendant :item]))))
  (is (= ["Clojure" "Java" "Keyboard" "Mouse"]
         (mapv core/text (path/select tree [:catalog path/descendant :title]))))
  (is (= ["fp" "clojure"] (mapv core/text (path/select tree [path/descendant :tag]))))
  (is (= ["b1" "b2" "e1" "e2"]
         (ids (path/select tree [path/descendant :category :item]))))
  (testing "descendant-or-self включает корень, если он совпадает по тегу"
    (let [item-tree [:item {:id "root-item"} [:title "T"]]]
      (is (= [item-tree] (path/select item-tree [path/descendant :item])))))
  (testing "path/descendant в конце пути возвращает все элементы-потомки"
    (let [res (path/select [:a [:b [:c]]] [path/descendant])]
      (is (= [:a :b :c] (mapv core/tag res)))))
  (testing "пустой корень и примитивы"
    (is (= [] (path/select [:a] [path/descendant :missing])))
    (is (= [] (path/select 42 [path/descendant :a])))
    (is (= [42] (path/select 42 [])))))

(deftest select-parent-and-self-test
  (is (= ["b1" "b2" "e1" "e2"]
         (ids (path/select tree [path/descendant :title :..]))))
  (is (= ["books" "electronics"]
         (ids (path/select tree [path/descendant :item :..])))
      "дубликаты родителей удаляются")
  (is (= ["b1" "b2" "e1" "e2"]
         (ids (path/select tree [path/descendant :item :.]))))
  (is (= [] (path/select tree [:..])))
  (is (= [tree] (path/select tree [:. ])))
  (testing "несколько шагов :.."
    (is (= ["books" "electronics"] (ids (path/select tree [path/descendant :title :.. :..]))))
    (is (= ["root"] (ids (path/select tree [path/descendant :title :.. :.. :..])))))
  (testing "текущий узел после фильтра"
    (is (= ["b1" "e1" "e2"]
           (ids (path/select tree [path/descendant :item {:in-stock true} :.]))))))

(deftest select-attribute-filters-test
  (is (= ["b1" "e1" "e2"] (ids (path/select tree [path/descendant :item {:in-stock true}]))))
  (is (= ["b2"] (ids (path/select tree [path/descendant :item {:in-stock false}]))))
  (is (= ["e1"] (ids (path/select tree [path/descendant :item {:in-stock true :id "e1"}]))))
  (is (= [] (ids (path/select tree [path/descendant :item {:in-stock true :id "b2"}]))))
  (is (= ["root"] (ids (path/select tree [path/descendant {:id "root"}]))))
  (is (= [] (ids (path/select tree [path/descendant :item {:missing "x"}]))))
  (testing "пустой фильтр-мапа пропускает только узлы"
    (is (every? core/node? (path/select tree [path/descendant :* {}])))))

(deftest select-function-filters-test
  (is (= [100 50]
         (mapv core/text
               (path/select tree [path/descendant :price (fn [n] (< (core/text n) 200))]))))
  (is (= ["e1"]
         (ids (path/select tree
                           [path/descendant :item {:in-stock true}
                            (fn [n] (> (core/text (core/child n :price)) 100))]))))
  (is (= ["b1" "e1" "e2"]
         (ids (path/select tree [path/descendant :item (fn [n] (core/attr n :in-stock))]))))
  (testing "предикат получает сам узел, а не локацию"
    (is (= ["b1" "b2" "e1" "e2"]
           (ids (path/select tree [path/descendant :item
                                   (fn [n] (and (core/node? n)
                                                (= :item (core/tag n))))]))))))

(deftest select-index-test
  (is (= ["b1"] (ids (path/select tree [path/descendant :item 0]))))
  (is (= ["b2"] (ids (path/select tree [path/descendant :item 1]))))
  (is (= ["e2"] (ids (path/select tree [path/descendant :item 3]))))
  (is (= [] (ids (path/select tree [path/descendant :item 4]))))
  (is (= [] (ids (path/select tree [path/descendant :item -1]))))
  (is (= ["b1"] (ids (path/select tree [path/descendant :item {:in-stock true} 0]))))
  (is (= ["e1"] (ids (path/select tree [path/descendant :item {:in-stock true} 1]))))
  (testing "индекс после прямого перехода"
    (is (= ["books"] (ids (path/select tree [:catalog :category 0]))))
    (is (= ["e2"] (ids (path/select tree [:catalog :category 1 :item 1]))))))

(deftest select-wildcard-test
  (is (= [:title :price :tags :title :price :title :price :title :price]
         (mapv core/tag (path/select tree [path/descendant :item :*]))))
  (is (every? core/node? (path/select tree [path/descendant :*])))
  (testing "wildcard с последующим фильтром"
    (is (= ["b1" "e1" "e2"]
           (ids (path/select tree [path/descendant :* {:in-stock true}]))))))

(deftest select-select-one-and-immutability-test
  (is (= "b1" (core/attr (path/select-one tree [path/descendant :item]) :id)))
  (is (nil? (path/select-one tree [path/descendant :missing])))
  (let [before (pr-str tree)]
    (path/select tree [path/descendant :item {:in-stock true}])
    (is (= before (pr-str tree)) "select не меняет исходное дерево"))
  (is (vector? (path/select tree [path/descendant :item]))))

(deftest select-invalid-path-test
  (is (thrown? clojure.lang.ExceptionInfo (path/select tree :catalog)))
  (is (thrown? clojure.lang.ExceptionInfo (path/select tree "catalog")))
  (is (thrown? clojure.lang.ExceptionInfo (path/select tree [:catalog nil])))
  (is (thrown? clojure.lang.ExceptionInfo (path/select tree [:catalog "category"]))))

(deftest descendant-aliases-test
  (testing "константа path/descendant"
    (is (= ["b1" "b2" "e1" "e2"]
           (ids (path/select tree [path/descendant :item])))))
  (testing "синоним :descendant"
    (is (= ["b1" "b2" "e1" "e2"]
           (ids (path/select tree [:descendant :item])))))
  (testing "строка \"//\""
    (is (= ["b1" "b2" "e1" "e2"]
           (ids (path/select tree ["//" :item])))))
  (testing "эквивалентность (keyword \"//\")"
    (is (= ["b1" "b2" "e1" "e2"]
           (ids (path/select tree [(keyword "//") :item])))))
  (testing "синоним :descendant-or-self"
    (is (= ["b1" "b2" "e1" "e2"]
           (ids (path/select tree [:descendant-or-self :item]))))))

(deftest transform-root-primitive-test
  (is (= 42 (path/transform-nodes [:a [:b]] [] (constantly 42))))
  (testing "удаление единственного ребёнка оставляет пустой узел"
    (is (= [:a {}] (path/remove-nodes [:a [:b]] [path/descendant :b])))))

(deftest transform-nodes-basic-test
  (testing "изменение текста всех заголовков"
    (let [out (path/transform-nodes tree [path/descendant :title]
                                    #(core/with-text % (str/upper-case (core/text %))))]
      (is (= ["CLOJURE" "JAVA" "KEYBOARD" "MOUSE"]
             (mapv core/text (path/select out [path/descendant :title]))))
      (is (= "Clojure" (core/text (first (path/select tree [path/descendant :title]))))
          "исходное дерево не изменилось")
      (is (= [tree] (path/select tree [])))))
  (testing "изменение атрибута"
    (let [out (path/transform-nodes tree [path/descendant :item {:id "b1"}]
                                    #(assoc-in % [1 :in-stock] false))]
      (is (= ["b1" "b2"] (ids (path/select out [path/descendant :item {:in-stock false}]))))))
  (testing "изменение корня"
    (let [out (path/transform-nodes tree [:catalog]
                                    #(assoc-in % [1 :id] "new-root"))]
      (is (= "new-root" (core/attr out :id)))))
  (testing "путь без совпадений возвращает исходное дерево"
    (is (= tree (path/transform-nodes tree [path/descendant :missing] identity))))
  (testing "преобразование по индексу"
    (let [out (path/transform-nodes tree [path/descendant :price 0]
                                    #(core/with-text % 999))]
      (is (= [999 200 300 50]
             (mapv core/text (path/select out [path/descendant :price]))))))
  (testing "преобразование через родительскую ось"
    (let [out (path/transform-nodes tree [path/descendant :title :..]
                                    #(assoc-in % [1 :touched] true))]
      (is (= 4 (count (path/select out [path/descendant :item {:touched true}])))))))

(deftest transform-nodes-nested-and-normalization-test
  (testing "вложенные совпадения: обновляются и родитель, и ребёнок"
    (let [out (path/transform-nodes
               tree
               [path/descendant :item {:id "b1"} :title]
               #(core/with-text % "CHANGED"))
          out2 (path/transform-nodes
                out
                [path/descendant :item {:id "b1"}]
                #(assoc-in % [1 :flagged] true))]
      (is (= "CHANGED" (core/text (first (path/select out2 [path/descendant :item {:id "b1"} :title])))))
      (is (true? (core/attr (first (path/select out2 [path/descendant :item {:id "b1"}])) :flagged)))))
  (testing "результат нормализован"
    (let [out (path/transform-nodes [:a [:b "x"]] [path/descendant :b] #(core/with-text % "y"))]
      (is (= [:a {} [:b {} "y"]] out))))
  (testing "преобразование самого корня"
    (let [out (path/transform-nodes [:a [:b]] [] #(core/with-text % "root"))]
      (is (= [:a {} "root"] out))))
  (testing "update-fn может вернуть примитив"
    (let [out (path/transform-nodes [:a [:b "x"]] [path/descendant :b] (constantly 42))]
      (is (= [:a {} 42] out))))
  (testing "ошибка при не-функции"
    (is (thrown? clojure.lang.ExceptionInfo
                 (path/transform-nodes tree [path/descendant :item] :not-a-fn)))))

(deftest select-ancestor-axes-test
  (testing "ось :ancestor возвращает предков от ближайшего к корню"
    (let [nodes (path/select tree [path/descendant :item {:id "b1"} :title :ancestor])]
      (is (= [:item :category :catalog] (mapv core/tag nodes)))
      (is (= ["b1" "books" "root"] (ids nodes)))))
  (testing "ось :ancestor как фильтр по тегу"
    (is (= ["books" "electronics"]
           (ids (path/select tree [path/descendant :title :ancestor :category]))))
    (is (= ["root"]
           (ids (path/select tree [path/descendant :title :ancestor :catalog]))))
    (is (= ["root"]
           (ids (path/select tree [path/descendant :item {:id "b1"}
                                   :ancestor {:id "root"}])))))
  (testing "у корня нет предков"
    (is (= [] (path/select tree [:catalog :ancestor])))
    (is (= [] (path/select tree [path/descendant :root-missing :ancestor]))))
  (testing "ось :ancestor-or-self включает сам узел"
    (let [nodes (path/select tree [path/descendant :item {:id "b1"}
                                   :ancestor-or-self])]
      (is (= [:item :category :catalog] (mapv core/tag nodes)))
      (is (= ["b1" "books" "root"] (ids nodes))))
    (is (= ["b1"]
           (ids (path/select tree [path/descendant :item {:id "b1"}
                                   :ancestor-or-self :item]))))
    (is (= ["root"] (ids (path/select tree [:catalog :ancestor-or-self])))))
  (testing "несколько предков и фильтр-предикат"
    (is (= ["root"]
           (ids (path/select tree
                             [path/descendant :title :ancestor
                              (fn [n] (= :catalog (core/tag n)))]))))))

(deftest select-sibling-axes-test
  (testing "следующие братья-элементы"
    (is (= ["b2"]
           (ids (path/select tree [path/descendant :item {:id "b1"}
                                   :following-sibling]))))
    (is (= ["b2"]
           (ids (path/select tree [path/descendant :item {:id "b1"}
                                   :following-sibling :item]))))
    (is (= ["e2"]
           (ids (path/select tree [path/descendant :item {:id "e1"}
                                   :following-sibling]))))
    (is (= [] (ids (path/select tree [path/descendant :item {:id "b2"}
                                      :following-sibling]))))
    (is (= [] (path/select tree [:catalog :following-sibling])))
    (is (= ["electronics"]
           (ids (path/select tree [path/descendant :category {:id "books"}
                                   :following-sibling])))))
  (testing "предыдущие братья-элементы в порядке от ближайшего к дальнему"
    (is (= ["b1"]
           (ids (path/select tree [path/descendant :item {:id "b2"}
                                   :preceding-sibling]))))
    (is (= ["e1"]
           (ids (path/select tree [path/descendant :item {:id "e2"}
                                   :preceding-sibling :item]))))
    (is (= ["books"]
           (ids (path/select tree [path/descendant :category {:id "electronics"}
                                   :preceding-sibling])))))
  (testing "порядок братьев и пропуск примитивных детей"
    (let [siblings-tree [:root
                         [:a {:id "a1"}]
                         [:b {:id "b"}]
                         [:a {:id "a2"}]
                         [:a {:id "a3"}]]]
      (is (= ["b" "a2" "a3"]
             (ids (path/select siblings-tree [path/descendant :a {:id "a1"}
                                              :following-sibling]))))
      (is (= ["a2" "b" "a1"]
             (ids (path/select siblings-tree [path/descendant :a {:id "a3"}
                                              :preceding-sibling]))))
      (is (= ["a2" "a1"]
             (ids (path/select siblings-tree [path/descendant :a {:id "a3"}
                                              :preceding-sibling :a])))))
    (let [mixed [:p "text1" [:b "bold"] "text2" [:i "ital"]]]
      (is (= [:i] (mapv core/tag
                        (path/select mixed [path/descendant :b :following-sibling]))))
      (is (= [:b] (mapv core/tag
                        (path/select mixed [path/descendant :i :preceding-sibling])))))))

(deftest select-first-and-last-test
  (testing ":first и :last на текущем множестве"
    (is (= ["b1"] (ids (path/select tree [path/descendant :item :first]))))
    (is (= ["e2"] (ids (path/select tree [path/descendant :item :last]))))
    (is (= ["b1"] (ids (path/select tree [path/descendant :item {:in-stock true} :first]))))
    (is (= ["e2"] (ids (path/select tree [path/descendant :item {:in-stock true} :last]))))
    (is (= ["electronics"] (ids (path/select tree [:catalog :category :last]))))
    (is (= ["e2"] (ids (path/select tree [:catalog :category :last :item :last]))))
    (is (= [] (ids (path/select tree [path/descendant :missing :first]))))
    (is (= [] (ids (path/select tree [path/descendant :missing :last]))))
    (is (= [tree] (path/select tree [:first])))
    (is (= [tree] (path/select tree [:last]))))
  (testing ":first и :last после осей"
    (is (= ["b1"]
           (ids (path/select tree [path/descendant :item {:id "b1"}
                                   :title :ancestor :first]))))
    (is (= ["root"]
           (ids (path/select tree [path/descendant :item {:id "b1"}
                                   :title :ancestor :last]))))
    (is (= ["b1"]
           (ids (path/select tree [path/descendant :item {:id "b1"}
                                   :ancestor-or-self :first]))))
    (is (= ["root"]
           (ids (path/select tree [path/descendant :item {:id "b1"}
                                   :ancestor-or-self :last]))))
    (is (= ["a3"]
           (ids (let [t [:root [:a {:id "a1"}] [:a {:id "a2"}] [:a {:id "a3"}]]]
                  (path/select t [path/descendant :a {:id "a1"}
                                  :following-sibling :last]))))))
  (testing "новые оси работают в transform-nodes и remove-nodes"
    (let [renamed (path/transform-nodes
                   tree [path/descendant :item {:id "b1"} :ancestor :category]
                   #(assoc-in % [1 :title] "Changed"))]
      (is (= "Changed"
             (core/attr (first (path/select renamed [:catalog :category {:id "books"}]))
                        :title))))
    (let [out (path/transform-nodes tree [path/descendant :item {:id "b1"}
                                          :following-sibling :item]
                                    #(core/with-text % "Next"))]
      (is (= "Next" (core/text (first (path/select out [path/descendant :item {:id "b2"}]))))))
    (let [out (path/remove-nodes tree [path/descendant :item :last])]
      (is (= ["b1" "b2" "e1"] (ids (path/select out [path/descendant :item])))))
    (let [out (path/remove-nodes tree [path/descendant :item {:id "b1"}
                                       :following-sibling :item])]
      (is (= ["b1" "e1" "e2"] (ids (path/select out [path/descendant :item])))))))

(deftest remove-nodes-basic-test
  (testing "удаление всех товаров не в наличии"
    (let [out (path/remove-nodes tree [path/descendant :item {:in-stock false}])]
      (is (= ["b1" "e1" "e2"] (ids (path/select out [path/descendant :item]))))
      (is (= 4 (count (path/select tree [path/descendant :item])))
          "исходное дерево не изменилось")))
  (testing "удаление всех заголовков"
    (let [out (path/remove-nodes tree [path/descendant :title])]
      (is (= [] (path/select out [path/descendant :title])))
      (is (= 4 (count (path/select out [path/descendant :item]))))))
  (testing "удаление нескольких соседних узлов"
    (let [out (path/remove-nodes tree [path/descendant :price])]
      (is (= [] (path/select out [path/descendant :price])))
      (is (= 4 (count (path/select out [path/descendant :item]))))))
  (testing "удаление по индексу и предикату"
    (let [out (path/remove-nodes tree [path/descendant :item 0])]
      (is (= ["b2" "e1" "e2"] (ids (path/select out [path/descendant :item])))))
    (let [out (path/remove-nodes tree [path/descendant :item (fn [n] (= "e2" (core/attr n :id)))])]
      (is (= ["b1" "b2" "e1"] (ids (path/select out [path/descendant :item]))))))
  (testing "удаление родителя вместе с детьми"
    (let [out (path/remove-nodes tree [path/descendant :category {:id "books"}])]
      (is (= ["electronics"] (ids (path/select out [path/descendant :category]))))
      (is (= ["e1" "e2"] (ids (path/select out [path/descendant :item]))))))
  (testing "вложенные совпадения: удаляются и контейнер, и вложенный узел"
    (let [out (path/remove-nodes tree [path/descendant :tags :tag])]
      (is (= [] (path/select out [path/descendant :tag])))
      (is (= 1 (count (path/select out [path/descendant :tags]))))))
  (testing "путь без совпадений возвращает исходное дерево"
    (is (= tree (path/remove-nodes tree [path/descendant :missing]))))
  (testing "удаление корня даёт nil"
    (is (nil? (path/remove-nodes tree [:catalog])))
    (is (nil? (path/remove-nodes tree []))))
  (testing "удаление корня вместе с потомками"
    (is (nil? (path/remove-nodes tree [path/descendant :item :.. :..])))))
