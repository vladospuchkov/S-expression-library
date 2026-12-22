(ns sexp-xml.sax-test
  (:require [clojure.test :refer [deftest is testing]]
            [sexp-xml.core :as core]
            [sexp-xml.sax :as sax]
            [sexp-xml.schema :as schema]
            [sexp-xml.xslt :as xslt])
  (:import [java.io StringReader]))

(def schema
  {:root :catalog
   :tags
   {:catalog {:attrs {:id {:type :string :required true}
                      :version {:type :int :required false}
                      :active {:type :bool :required false}}
              :children {:category {:min 1 :max 2}}
              :text-type :none}
    :category {:attrs {:id {:type :string :required true}}
               :children {:item {:min 1 :max 3}}
               :text-type :none}
    :item {:attrs {:id {:type :string :required true}
                   :in-stock {:type :bool :required true}}
           :children {:title {:min 1 :max 1}
                      :price {:min 1 :max 1}
                      :tags {:min 0 :max 1}}
           :text-type :none}
    :title {:children :none :text-type :string}
    :price {:children :none :text-type :float}
    :tags {:children {:tag {:min 0 :max 5}} :text-type :none}
    :tag {:children :none :text-type :keyword}}})

(def valid-tree
  [:catalog {:id "c1" :version 2 :active true}
   [:category {:id "books"}
    [:item {:id "b1" :in-stock true}
     [:title "Clojure"] [:price 100.5] [:tags [:tag :fp] [:tag :lisp]]]
    [:item {:id "b2" :in-stock false}
     [:title "Java"] [:price 200]]]
   [:category {:id "misc"}
    [:item {:id "m1" :in-stock true}
     [:title "Note"] [:price 10.0] [:tags]]]])

(defn- error-multiset [result]
  (if (:valid? result)
    result
    (update result :errors frequencies)))

(defn- same-result? [a b]
  (= (error-multiset a) (error-multiset b)))

(deftest events-basic-test
  (let [evs (doall (sax/events
                    "[:root {:id \"r\"} \"hi\" [:child 42] nil [:empty]]"))]
    (is (= [:start-document :start-element :text :start-element :text
            :end-element :text :start-element :end-element :end-element
            :end-document]
           (mapv :event evs)))
    (is (= {:event :start-element :tag :root :attrs {:id "r"}
            :path [:root] :index-path [] :depth 0}
           (nth evs 1)))
    (is (= {:event :text :value "hi" :path [:root] :index-path []
            :depth 0 :child-index 0}
           (nth evs 2)))
    (is (= {:event :start-element :tag :child :attrs {}
            :path [:root :child] :index-path [1] :depth 1}
           (nth evs 3))
        "index-path учитывает и текстовых детей")
    (is (= {:event :text :value 42 :path [:root :child]
            :index-path [1] :depth 1 :child-index 0}
           (nth evs 4)))
    (is (= {:event :end-element :tag :child :path [:root :child]
            :index-path [1] :depth 1}
           (nth evs 5)))
    (is (= {:event :text :value nil :path [:root] :index-path []
            :depth 0 :child-index 2}
           (nth evs 6)))
    (is (= {:event :start-element :tag :empty :attrs {}
            :path [:root :empty] :index-path [3] :depth 1}
           (nth evs 7)))
    (is (= {:event :end-element :tag :root :path [:root]
            :index-path [] :depth 0}
           (nth evs 9)))
    (is (= {:event :end-document} (last evs)))))

(deftest events-syntax-and-laziness-test
  (testing "необязательная мапа атрибутов нормализуется в {}"
    (is (= {} (:attrs (second (sax/events "[:br]"))))))
  (testing "комментарии, запятые, строки с экранированием"
    (let [evs (doall (sax/events
                      "[:root ; комментарий\n , {:a \"x\\\"y\"} \n [:b]]"))]
      (is (= {:a "x\"y"} (:attrs (nth evs 1))))
      (is (= :b (:tag (nth evs 2))))))
  (testing "Reader как источник"
    (is (= (doall (sax/events "[:root {:a 1} [:x 2]]"))
           (doall (sax/events (StringReader. "[:root {:a 1} [:x 2]]"))))))
  (testing "поток ленивый: префикс доступен до чтения некорректного хвоста"
    (let [evs (sax/events "[:root [:broken")
          prefix (doall (take 2 evs))]
      (is (= [:start-document :start-element] (mapv :event prefix)))
      (is (= :root (:tag (second prefix))))
      (is (thrown? clojure.lang.ExceptionInfo
                   (doall (sax/events "[:root [:broken"))))))
  (testing "ошибки разбора"
    (is (thrown? Exception (doall (sax/events ""))))
    (is (thrown? Exception (doall (sax/events "[:root] лишнее"))))
    (is (thrown? Exception (doall (sax/events "[:root [1 2]")))))
  (testing "вектор-не-узел читается как значение-ребёнок"
    (let [evs (doall (sax/events "[:root [1 2]]"))]
      (is (= [1 2] (:value (nth evs 2))))
      (is (= [:root {} [1 2]] (sax/parse "[:root [1 2]]")))))
  (testing "скалярный корень допустим на уровне событий"
    (let [evs (doall (sax/events "42"))]
      (is (= [:start-document :text :end-document] (mapv :event evs)))
      (is (= 42 (:value (second evs))))
      (is (thrown? Exception (sax/parse "42")))
      (is (= :invalid-tree
             (:code (first (:errors (sax/validate "42" schema)))))))))

(deftest parse-round-trip-test
  (let [tree [:catalog {:id "c" :meta {:x [1 2]}}
              [:category [:item {:in-stock true}
                          "T" 42 3.5 nil true :kw \x] [:empty]]]
        normalized (core/normalize tree)]
    (is (= normalized (sax/parse (core/serialize tree))))
    (is (= normalized (sax/parse (sax/tree->events tree))))
    (is (= normalized (sax/parse (StringReader. (core/serialize tree)))))
    (is (= (doall (sax/events (core/serialize normalized)))
           (doall (sax/tree->events normalized))))
    (testing "поток событий можно передать напрямую"
      (is (= normalized (sax/parse (sax/events (core/serialize tree))))))
    (testing "fold-events — чистый SAX-подобный обработчик"
      (is (= 3 (sax/fold-events
                (fn [n ev]
                  (if (= :start-element (:event ev)) (inc n) n))
                0
                "[:root [:a] [:b]]"))))))

(defn- item-node [id in-stock children]
  (into [:item {:id id :in-stock in-stock}] children))

(def broken-cases
  [["неизвестный корень" [:shop {}]]
   ["несовпадение корневого тега" [:catalog {:id "c"} [:category {:id "x"}]]]
   ["отсутствует обязательный атрибут"
    [:catalog {:id "c"}
     [:category {:id "x"}
      [:item {:in-stock true} [:title "T"] [:price 1.0]]]]]
   ["несколько ошибок атрибутов"
    [:catalog {:version "bad" :bogus 1}
     [:category {:id "x"}
      (item-node "i" true [[:title "T"] [:price 1.0]])]]]
   ["неразрешённый дочерний тег"
    [:catalog {:id "c"}
     [:category {:id "x"}
      (item-node "i" true [[:title "T"] [:price 1.0] [:bogus 1]])]]]
   ["слишком мало детей"
    [:catalog {:id "c"} [:category {:id "empty"}]]]
   ["слишком много детей"
    [:catalog {:id "c"}
     [:category {:id "x"}
      (item-node "1" true [[:title "T1"] [:price 1.0]])
      (item-node "2" true [[:title "T2"] [:price 2.0]])
      (item-node "3" true [[:title "T3"] [:price 3.0]])
      (item-node "4" true [[:title "T4"] [:price 4.0]])]]]
   ["неверный тип текста и отсутствие текста"
    [:catalog {:id "c"}
     [:category {:id "x"}
      (item-node "i" true [[:title 123] [:price] [:tags [:tag :bad]]])]]]
   ["текст там, где :none"
    [:catalog {:id "c"}
     [:category {:id "x"}
      (item-node "i" true [[:title "T"] [:price 1.0] "лишний текст"])]]]
   ["дочерний элемент у листа"
    [:catalog {:id "c"}
     [:category {:id "x"}
      (item-node "i" true [[:title "T" [:b "bold"]] [:price 1.0]])]]]
   ["недопустимое значение-ребёнок"
    [:catalog {:id "c"}
     [:category {:id "x"}
      (item-node "i" true [[:title "T"] [:price 1.0] {:map 1}])]]]])

(deftest validate-valid-test
  (is (= {:valid? true} (schema/validate valid-tree schema)))
  (is (= {:valid? true} (sax/validate (core/serialize valid-tree) schema)))
  (is (= {:valid? true} (sax/validate (sax/tree->events valid-tree) schema)))
  (is (= {:valid? true} (sax/validate (StringReader. (core/serialize valid-tree)) schema)))
  (testing "nil-ребёнок игнорируется, как и в обычном валидаторе"
    (let [tree [:catalog {:id "c"}
                [:category {:id "x"}
                 (item-node "i" true [[:title "T" nil] [:price 1.0]])]]]
      (is (= {:valid? true} (schema/validate tree schema)))
      (is (= {:valid? true} (sax/validate (core/serialize tree) schema))))))

(deftest validate-equivalence-test
  (doseq [[label tree] broken-cases]
    (testing label
      (let [tree-result (schema/validate tree schema)
            sax-result (sax/validate (core/serialize tree) schema)
            event-result (sax/validate (sax/tree->events tree) schema)]
        (is (false? (:valid? tree-result)))
        (is (same-result? tree-result sax-result)
            (str "EDN-поток: " (pr-str sax-result)))
        (is (same-result? tree-result event-result)
            (str "поток из дерева: " (pr-str event-result)))
        (is (every? #(and (contains? % :code)
                          (vector? (:path %))
                          (vector? (:index-path %))
                          (string? (:message %)))
                    (:errors sax-result)))))))

(deftest validate-specific-errors-test
  (testing "точный путь и индекс вложенной ошибки"
    (let [tree [:catalog {:id "c"}
                [:category {:id "books"}
                 (item-node "b1" true [[:title "Clojure"] [:price 1.0]])
                 (item-node "b2" false [[:title "Java"] [:price "not-a-number"]])]]
          evs (sax/events (core/serialize tree))
          e (first (filter #(= :invalid-text-type (:code %))
                           (:errors (sax/validate evs schema))))]
      (is (= [:catalog :category :item :price] (:path e)))
      (is (= [0 1 1] (:index-path e)))))
  (testing "некорректная схема проверяется до чтения событий"
    (let [bad-schema {:root :catalog :tags {:catalog {:children :wat}}}]
      (is (= (schema/validate [] bad-schema)
             (sax/validate "это не EDN" bad-schema)))))
  (testing ":children :any пропускает неизвестные поддеревья, но валидирует известные"
    (let [s {:root :r
             :tags {:r {:children :any :text-type :any}
                    :known {:children :none :text-type :int}}}
          ok [:r [:known 1] [:unknown "x"] [:unknown [:known "bad"]]]
          bad [:r [:known "bad"]]]
      (is (= {:valid? true} (sax/validate (core/serialize ok) s)))
      (is (same-result? (schema/validate bad s)
                        (sax/validate (core/serialize bad) s)))))
  (testing "ошибки :children :none, :max и :invalid-child"
    (let [s {:root :r
             :tags {:r {:children {:x {:min 1 :max 2}} :text-type :none}
                    :x {:children :none :text-type :string}}}
          cases [[:r [:x "1"] [:y "2"] [:z "3"]]
                 [:r [:x "1"] [:x {:m 1}]]
                 [:r [:x "1"] [:x "2"] [:x "3"]]]]
      (doseq [tree cases]
        (is (same-result? (schema/validate tree s)
                          (sax/validate (core/serialize tree) s))
            (pr-str tree))))))

(defn- both-render [tree rules]
  [(xslt/render tree rules)
   (sax/render (core/serialize tree) rules)
   (sax/render (sax/tree->events tree) rules)])

(deftest render-equivalence-test
  (let [rules {:div (fn [_ c] (str "<div>" c "</div>"))
               :span (fn [_ c] (str "<span>" c "</span>"))
               :b (fn [_ c] (str "<strong>" c "</strong>"))}]
    (testing "базовый рендеринг и экранирование"
      (doseq [tree [[:p "Hello"]
                    [:div "Hello " [:span "world"]]
                    [:div "1 < 2 & \"q\" " [:b "x"]]]]
        (let [[expected from-string from-events] (both-render tree rules)]
          (is (= expected from-string))
          (is (= expected from-events)))))
    (testing "атрибуты и :default"
      (let [r {:a (fn [node c]
                    (str "<a" (xslt/attrs->string (core/attrs node)) ">" c "</a>"))
               :default (fn [node c]
                          (str "<" (name (core/tag node)) ">" c "</" (name (core/tag node)) ">"))}
            tree [:a {:href "/x?a=1&b=2" :title "\"q\""} [:em "link"]]]
        (let [[expected from-string from-events] (both-render tree r)]
          (is (= expected from-string from-events)))))
    (testing "правило получает нормализованный узел с детьми"
      (let [r {:default (fn [node c]
                          (str (if (= node [:x {} "y" [:z {} 1]]) "ok:" "bad:") c))}
            tree [:x "y" [:z 1]]]
        (let [[expected from-string from-events] (both-render tree r)]
          (is (= "ok:ybad:1" expected from-string from-events))))))
  (testing "raw-листья и raw-результаты правил"
    (let [r {:p (fn [_ c] (str "<p>" c "</p>"))}
          with-raw [:p (xslt/raw "<em>raw</em>")]
          raw-rule {:p (fn [_ _] (xslt/raw "<p class=\"raw\">safe</p>"))}]
      (is (= (xslt/render with-raw r) (sax/render (sax/tree->events with-raw) r)))
      (is (= (xslt/render [:p "x"] raw-rule)
             (sax/render "[:p \"x\"]" raw-rule)))))
  (testing "скалярные корни и nil"
    (doseq [v ["hello" 42 3.5 true :kw nil]]
      (is (= (xslt/render v {}) (sax/render (sax/tree->events v) {})))))
  (testing "пустой узел и pass-through без правил"
    (is (= "" (sax/render "[:empty]" {})))
    (is (= "Hello world" (sax/render "[:div \"Hello \" [:span \"world\"]]" {}))))
  (testing "ошибки недопустимых значений и правил"
    (is (thrown? clojure.lang.ExceptionInfo
                 (sax/render "[:p {} {:map 1}]" {})))
    (is (thrown? clojure.lang.ExceptionInfo
                 (sax/render "[:p {} [1 2 3]]" {})))
    (is (thrown? clojure.lang.ExceptionInfo
                 (sax/render "[:p \"x\"]" {:p "<p>"})))
    (is (thrown? clojure.lang.ExceptionInfo
                 (sax/render "[:p \"x\"]" {:default "x"})))
    (is (thrown? clojure.lang.ExceptionInfo
                 (sax/render "[:p \"x\"]" [:not-a-map]))))
  (testing "HTML-фрагмент"
    (let [tree [:catalog {:id "c1"}
                [:category {:id "b" :title "Books"}
                 [:item {:id "i1" :in-stock true}
                  [:title "Clojure & FP"] [:price 100.0]]]]
          rules {:catalog (fn [node c]
                            (str "<section class=\"catalog\" data-id=\""
                                 (core/attr node :id) "\">" c "</section>"))
                 :category (fn [node c]
                             (str "<section class=\"category\"><h2>"
                                  (core/attr node :title) "</h2>" c "</section>"))
                 :item (fn [node c]
                         (str "<article class=\""
                              (if (core/attr node :in-stock) "in-stock" "out")
                              "\">" c "</article>"))
                 :title (fn [_ c] (str "<h3>" c "</h3>"))
                 :price (fn [_ c] (str "<p class=\"price\">" c " ₽</p>"))
                 :default (fn [node c]
                            (let [t (name (core/tag node))]
                              (str "<" t ">" c "</" t ">")))}]
      (is (= (xslt/render tree rules)
             (sax/render (core/serialize tree) rules))))))

