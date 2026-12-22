(ns sexp-xml.schema-test
  (:require [clojure.test :refer [deftest is testing]]
            [sexp-xml.core :as core]
            [sexp-xml.schema :as schema]))

(def schema
  {:root :catalog
   :tags
   {:catalog {:attrs {:id {:type :string :required true}
                      :version {:type :int :required false}
                      :ratio {:type :float :required false}
                      :active {:type :bool :required false}
                      :kind {:type :keyword :required false}
                      :meta {:type :any :required false}}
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
  [:catalog {:id "c1" :version 2 :ratio 1.5 :active true :kind :store :meta {:x 1}}
   [:category {:id "books"}
    [:item {:id "b1" :in-stock true}
     [:title "Clojure"]
     [:price 100.5]
     [:tags [:tag :fp] [:tag :lisp]]]
    [:item {:id "b2" :in-stock false}
     [:title "Java"]
     [:price 200]]]
   [:category {:id "misc"}
    [:item {:id "m1" :in-stock true}
     [:title "Note"]
     [:price 10.0]
     [:tags]]]])

(defn- errors-of [tree sch]
  (schema/validate tree sch))

(defn- find-error [result code]
  (first (filter #(= code (:code %)) (:errors result))))

(defn- error-codes [result]
  (set (map :code (:errors result))))

(deftest validate-valid-tree-test
  (is (= {:valid? true} (schema/validate valid-tree schema)))
  (testing "необязательные атрибуты могут отсутствовать"
    (let [tree [:catalog {:id "c"}
                [:category {:id "x"}
                 [:item {:id "i" :in-stock true}
                  [:title "T"] [:price 1.0]]]]]
      (is (= {:valid? true} (schema/validate tree schema)))))
  (testing "число в поле :float допустимо"
    (is (= {:valid? true}
           (schema/validate [:catalog {:id "c"}
                             [:category {:id "x"}
                              [:item {:id "i" :in-stock true}
                               [:title "T"] [:price 42]]]] schema)))))

(deftest root-validation-test
  (let [res (schema/validate [:shop {}] schema)]
    (is (false? (:valid? res)))
    (is (contains? (error-codes res) :root-tag))
    (is (= [:shop] (:path (find-error res :root-tag)))))
  (testing "некорректный корень дерева"
    (doseq [bad [nil 42 "x" []]]
      (let [res (schema/validate bad schema)]
        (is (false? (:valid? res)))
        (is (contains? (error-codes res) :invalid-tree))))))

(deftest attribute-validation-test
  (testing "отсутствие обязательного атрибута"
    (let [tree2 [:catalog {:version 2}
                 [:category {:id "books"}
                  [:item {:id "b1" :in-stock true}
                   [:title "Clojure"] [:price 100.5]]]]
          res (schema/validate tree2 schema)
          e (find-error res :missing-attribute)]
      (is (false? (:valid? res)))
      (is (some? e))
      (is (= [:catalog] (:path e)))
      (is (= [] (:index-path e)))
      (is (re-find #"id" (:message e)))))
  (testing "отсутствие обязательного атрибута у вложенного узла"
    (let [tree [:catalog {:id "c"}
                [:category {:id "books"}
                 [:item {:in-stock true}
                  [:title "Clojure"] [:price 100.5]]]]
          res (schema/validate tree schema)
          e (find-error res :missing-attribute)]
      (is (false? (:valid? res)))
      (is (= [:catalog :category :item] (:path e)))
      (is (= [0 0] (:index-path e)))
      (is (re-find #"id" (:message e)))))
  (testing "неизвестный атрибут"
    (let [tree [:catalog {:id "c" :bogus 1}
                [:category {:id "books"}
                 [:item {:id "i" :in-stock true}
                  [:title "T"] [:price 1.0]]]]
          res (schema/validate tree schema)
          e (find-error res :unknown-attribute)]
      (is (false? (:valid? res)))
      (is (some? e))
      (is (re-find #"bogus" (:message e)))))
  (testing "неверные типы атрибутов"
    (let [base {:id "c" :version 1 :ratio 1.5 :active true :kind :k :meta []}
          cases [[:id 123 "string"]
                 [:version "1" "int"]
                 [:ratio "1.5" "float"]
                 [:active "true" "bool"]
                 [:kind "store" "keyword"]]]
      (doseq [[attr bad _] cases]
        (let [attrs (assoc base attr bad)
              tree [:catalog attrs
                    [:category {:id "books"}
                     [:item {:id "i" :in-stock true}
                      [:title "T"] [:price 1.0]]]]
              res (schema/validate tree schema)
              e (find-error res :invalid-attribute-type)]
          (is (false? (:valid? res)) (str "атрибут " attr " = " (pr-str bad)))
          (is (some? e) (str "атрибут " attr))
          (is (= [:catalog] (:path e)))
          (is (re-find (re-pattern (name attr)) (:message e)))))))
  (testing "тип :any принимает любое значение"
    (doseq [v [1 "x" true :k [:a] {:a 1}]]
      (is (= {:valid? true}
             (schema/validate
              [:catalog {:id "c" :meta v}
               [:category {:id "books"}
                [:item {:id "i" :in-stock true}
                 [:title "T"] [:price 1.0]]]] schema)))))
  (testing "несколько ошибок атрибутов собираются вместе"
    (let [tree [:catalog {:version "bad" :bogus 1}
                [:category {:id "books"}
                 [:item {:id "i" :in-stock true}
                  [:title "T"] [:price 1.0]]]]
          res (schema/validate tree schema)
          codes (error-codes res)]
      (is (false? (:valid? res)))
      (is (contains? codes :missing-attribute))
      (is (contains? codes :invalid-attribute-type))
      (is (contains? codes :unknown-attribute)))))

(deftest children-validation-test
  (testing "неразрешённый дочерний тег"
    (let [tree [:catalog {:id "c"}
                [:category {:id "books"}
                 [:item {:id "i" :in-stock true}
                  [:title "T"] [:price 1.0] [:bogus "x"]]]]
          res (schema/validate tree schema)
          e (find-error res :unexpected-child)]
      (is (false? (:valid? res)))
      (is (some? e))
      (is (= [:catalog :category :item :bogus] (:path e)))
      (is (= [0 0 2] (:index-path e)))
      (is (re-find #"bogus" (:message e)))))
  (testing "минимальное количество детей"
    (let [tree [:catalog {:id "c"}
                [:category {:id "empty"}]]]
      (let [res (schema/validate tree schema)]
        ;; category с 0 item, но у catalog тоже 1 category — это допустимо
        (is (false? (:valid? res)))
        (let [e (find-error res :child-count)]
          (is (some? e))
          (is (= [:catalog :category] (:path e)))
          (is (= [0] (:index-path e)))
          (is (re-find #"item" (:message e)))))))
  (testing "максимальное количество детей"
    (let [item [:item {:id "i" :in-stock true} [:title "T"] [:price 1.0]]
          tree [:catalog {:id "c"}
                [:category {:id "books"}
                 item item item item]] ; 4 item > max 3
          res (schema/validate tree schema)
          e (find-error res :child-count)]
      (is (false? (:valid? res)))
      (is (some? e))
      (is (= [:catalog :category] (:path e)))
      (is (re-find #"item" (:message e)))))
  (testing ":children :none запрещает дочерние элементы"
    (let [tree [:catalog {:id "c"}
                [:category {:id "books"}
                 [:item {:id "i" :in-stock true}
                  [:title "T" [:b "bold"]] [:price 1.0]]]]
          res (schema/validate tree schema)
          e (find-error res :unexpected-child)]
      (is (false? (:valid? res)))
      (is (some? e))
      (is (= [:catalog :category :item :title] (:path e)))
      (is (re-find #"title" (:message e)))))
  (testing ":children :none без детей допустим"
    (is (= {:valid? true} (schema/validate valid-tree schema))))
  (testing "векторная форма :children"
    (let [s {:root :list
             :tags {:list {:children [:a :b] :text-type :none}
                    :a {:children :none :text-type :string}
                    :b {:children :none :text-type :string}}}
          ok [:list [:a "1"] [:b "2"] [:a "3"]]
          bad [:list [:a "1"] [:c "3"]]]
      (is (= {:valid? true} (schema/validate ok s)))
      (is (some? (find-error (schema/validate bad s) :unexpected-child)))))
  (testing "точное количество через число"
    (let [s {:root :r
             :tags {:r {:children {:x 2} :text-type :none}
                    :x {:children :none :text-type :string}}}
          ok [:r [:x "1"] [:x "2"]]
          bad [:r [:x "1"]]]
      (is (= {:valid? true} (schema/validate ok s)))
      (is (some? (find-error (schema/validate bad s) :child-count)))))
  (testing ":children :any разрешает любые теги, но валидирует известные"
    (let [s {:root :free
             :tags {:free {:children :any :text-type :any}
                    :known {:children :none :text-type :int}}}
          ok [:free [:known 1] [:unknown "x"]]
          bad [:free [:known "not-int"]]]
      (is (= {:valid? true} (schema/validate ok s)))
      (let [res (schema/validate bad s)]
        (is (false? (:valid? res)))
        (is (some? (find-error res :invalid-text-type))))
      (is (= {:valid? true} (schema/validate [:free [:unknown "x"]] s))
          "неизвестный тег допустим при :children :any")))
  (testing ":children {:any {:min :max}}"
    (let [s {:root :r
             :tags {:r {:children {:any {:min 1 :max 2}} :text-type :none}
                    :x {:children :none :text-type :string}}}]
      (is (= {:valid? true} (schema/validate [:r [:x "1"]] s)))
      (is (some? (find-error (schema/validate [:r] s) :child-count)))
      (is (some? (find-error (schema/validate [:r [:x "1"] [:x "2"] [:x "3"]] s) :child-count))))))

(deftest text-validation-test
  (testing "неверный тип текста"
    (let [tree [:catalog {:id "c"}
                [:category {:id "books"}
                 [:item {:id "i" :in-stock true}
                  [:title 123] [:price 1.0]]]]
          res (schema/validate tree schema)
          e (find-error res :invalid-text-type)]
      (is (false? (:valid? res)))
      (is (some? e))
      (is (= [:catalog :category :item :title] (:path e)))
      (is (= [0 0 0] (:index-path e)))
      (is (re-find #"title" (:message e)))))
  (testing "отсутствие обязательного текста"
    (let [tree [:catalog {:id "c"}
                [:category {:id "books"}
                 [:item {:id "i" :in-stock true}
                  [:title] [:price 1.0]]]]
          res (schema/validate tree schema)
          e (find-error res :missing-text)]
      (is (false? (:valid? res)))
      (is (some? e))
      (is (= [:catalog :category :item :title] (:path e)))))
  (testing "текст там, где его быть не должно"
    (let [tree [:catalog {:id "c"}
                [:category {:id "books"}
                 [:item {:id "i" :in-stock true}
                  [:title "T"] [:price 1.0] "лишний текст"]]]
          res (schema/validate tree schema)
          e (find-error res :unexpected-text)]
      (is (false? (:valid? res)))
      (is (some? e))
      (is (= [:catalog :category :item] (:path e)))))
  (testing "все типы текста"
    (let [s {:root :r
             :tags {:r {:children {:s {} :i {} :f {} :b {}
                                   :k {} :a {} :n {}}
                        :text-type :none}
                    :s {:children :none :text-type :string}
                    :i {:children :none :text-type :int}
                    :f {:children :none :text-type :float}
                    :b {:children :none :text-type :bool}
                    :k {:children :none :text-type :keyword}
                    :a {:children :none :text-type :any}
                    :n {:children :none :text-type :none}}}]
      (is (= {:valid? true}
             (schema/validate [:r [:s "x"] [:i 1] [:f 1.5] [:b true]
                               [:k :kw] [:a "any"] [:n]] s)))
      (doseq [[tag bad] [[:s 1] [:i "1"] [:f "1.5"] [:b "true"] [:k "kw"] [:n "x"]]]
        (let [res (schema/validate [:r [tag bad]] s)]
          (is (false? (:valid? res)) (str tag " " (pr-str bad)))))))
  (testing ":text-type :none и :any"
    (let [s {:root :r :tags {:r {:children :any :text-type :any}
                             :leaf {:children :none :text-type :none}}}
          _ (is (= {:valid? true} (schema/validate [:r "text" [:leaf]] s)))]
      (let [res (schema/validate [:r [:leaf "oops"]] s)]
        (is (false? (:valid? res)))
        (is (some? (find-error res :unexpected-text)))))))

(deftest nested-error-path-test
  (let [tree [:catalog {:id "c"}
              [:category {:id "books"}
               [:item {:id "b1" :in-stock true}
                [:title "Clojure"] [:price 1.0]]
               [:item {:id "b2" :in-stock false}
                [:title "Java"] [:price "not-a-number"]]]]
        res (schema/validate tree schema)
        e (find-error res :invalid-text-type)]
    (is (false? (:valid? res)))
    (is (some? e))
    (is (= [:catalog :category :item :price] (:path e)))
    (is (= [0 1 1] (:index-path e)))
    (is (= 1 (count (:errors res))))))

(deftest multiple-errors-test
  (let [tree [:catalog {:version "bad"}
              [:category {:id "books"}
               [:item {:id "i" :in-stock true}
                [:title "T"] [:price "free"] [:bogus 1]]]]
        res (schema/validate tree schema)
        codes (error-codes res)]
    (is (false? (:valid? res)))
    (is (contains? codes :missing-attribute))
    (is (contains? codes :invalid-attribute-type))
    (is (contains? codes :invalid-text-type))
    (is (contains? codes :unexpected-child))
    (is (<= 4 (count (:errors res))))
    (is (every? #(string? (:message %)) (:errors res)))
    (is (every? #(vector? (:path %)) (:errors res)))
    (is (every? #(vector? (:index-path %)) (:errors res)))))

(deftest attrs-modes-test
  (testing ":attrs :any разрешает любые атрибуты"
    (let [s {:root :r :tags {:r {:attrs :any :children :none :text-type :none}}}]
      (is (= {:valid? true} (schema/validate [:r {:x 1 :y "z"}] s)))))
  (testing "отсутствие :attrs запрещает атрибуты"
    (let [s {:root :r :tags {:r {:children :none :text-type :none}}}]
      (is (some? (find-error (schema/validate [:r {:x 1}] s) :unknown-attribute)))))
  (testing "краткая форма описания атрибута"
    (let [s {:root :r :tags {:r {:attrs {:id :string}
                                 :children :none :text-type :none}}}
          s-req {:root :r :tags {:r {:attrs {:id {:type :string :required true}}
                                     :children :none :text-type :none}}}]
      (is (= {:valid? true} (schema/validate [:r {:id "x"}] s)))
      (is (= {:valid? true} (schema/validate [:r {}] s))
          "краткая форма не делает атрибут обязательным")
      (is (some? (find-error (schema/validate [:r {:id 1}] s) :invalid-attribute-type)))
      (is (some? (find-error (schema/validate [:r {}] s-req) :missing-attribute))))))

(deftest schema-validation-test
  (doseq [[label bad-schema]
          [["схема не мапа" [:not-a-map]]
           ["нет :tags" {:root :r}]
           [":tags не мапа" {:tags [:r]}]
           [":root не ключевое слово" {:root "r" :tags {:r {}}}]
           [":root не описан в :tags" {:root :missing :tags {:r {}}}]
           ["тег не ключевое слово" {:tags {"r" {}}}]
           ["описание тега не мапа" {:tags {:r [:a]}}]
           ["неизвестный тип атрибута" {:tags {:r {:attrs {:a {:type :uuid}}}}}]
           ["неверный :required" {:tags {:r {:attrs {:a {:type :string :required :yes}}}}}]
           ["некорректное описание атрибута" {:tags {:r {:attrs {:a 42}}}}]
           ["некорректное :children" {:tags {:r {:children 42}}}]
           ["неверный тег в :children" {:tags {:r {:children {"a" {}}}}}]
           ["неверный :text-type" {:tags {:r {:text-type :uuid}}}]
           ["отрицательный :min" {:tags {:r {:children {:a {:min -1}}}}}]
           ["нечисловой :max" {:tags {:r {:children {:a {:max "many"}}}}}]
           ["min больше max" {:tags {:r {:children {:a {:min 3 :max 1}}}}}]]]
    (testing label
      (let [res (schema/validate [:r] bad-schema)]
        (is (false? (:valid? res)) label)
        (is (contains? (error-codes res) :invalid-schema) label)
        (is (seq (:errors res)) label)
        (is (every? #(string? (:message %)) (:errors res)) label)))))

(deftest validate-empty-and-malformed-test
  (is (false? (:valid? (schema/validate nil schema))))
  (is (contains? (error-codes (schema/validate nil schema)) :invalid-tree))
  (let [res (schema/validate [:catalog {:id "c"} "text" [:category {:id "x"}]] schema)]
    (is (false? (:valid? res)))
    (is (contains? (error-codes res) :unexpected-text))))
