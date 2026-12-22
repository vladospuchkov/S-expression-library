(ns sexp-xml.core-test
  (:require [clojure.test :refer [deftest is testing]]
            [sexp-xml.core :as core]))

(deftest node?-test
  (testing "корректные узлы"
    (is (true? (core/node? [:a])))
    (is (true? (core/node? [:a {}])))
    (is (true? (core/node? [:a {:x 1}])))
    (is (true? (core/node? [:a "text"])))
    (is (true? (core/node? [:a {:x 1} [:b "text"] 42 true]))))
  (testing "некорректные значения"
    (is (false? (core/node? [])))
    (is (false? (core/node? ["a"])))
    (is (false? (core/node? :a)))
    (is (false? (core/node? {:a 1})))
    (is (false? (core/node? [1 2 3])))
    (is (false? (core/node? nil)))
    (is (false? (core/node? "text")))))

(deftest scalar?-test
  (is (true? (core/scalar? "text")))
  (is (true? (core/scalar? 42)))
  (is (true? (core/scalar? 3.14)))
  (is (true? (core/scalar? true)))
  (is (true? (core/scalar? :kw)))
  (is (true? (core/scalar? 'sym)))
  (is (true? (core/scalar? \x)))
  (is (false? (core/scalar? [:a])))
  (is (false? (core/scalar? {:a 1})))
  (is (false? (core/scalar? nil))))

(deftest tag-attrs-children-test
  (let [n [:item {:id "x" :in-stock true} [:title "T"] [:price 10]]]
    (is (= :item (core/tag n)))
    (is (= {:id "x" :in-stock true} (core/attrs n)))
    (is (= [[:title "T"] [:price 10]] (core/children n))))
  (testing "атрибуты опциональны"
    (let [n [:item [:title "T"] [:price 10]]]
      (is (= :item (core/tag n)))
      (is (= {} (core/attrs n)))
      (is (= [[:title "T"] [:price 10]] (core/children n)))))
  (testing "пустой узел"
    (is (= :br (core/tag [:br])))
    (is (= {} (core/attrs [:br])))
    (is (= [] (core/children [:br]))))
  (testing "примитивные дети"
    (let [n [:p "Hello " "world"]]
      (is (= ["Hello " "world"] (core/children n)))
      (is (= {} (core/attrs n)))))
  (testing "ошибки на не-узлах"
    (is (thrown? IllegalArgumentException (core/tag nil)))
    (is (thrown? IllegalArgumentException (core/attrs "x")))
    (is (thrown? IllegalArgumentException (core/children [1 2])))))

(deftest attr-test
  (let [n [:item {:id "b-1" :in-stock false}]]
    (is (= "b-1" (core/attr n :id)))
    (is (false? (core/attr n :in-stock)))
    (is (nil? (core/attr n :missing)))
    (is (= :fallback (core/attr n :missing :fallback))))
  (is (= :d (core/attr [:a] :x :d))))

(deftest text-test
  (testing "примитивы"
    (is (= "abc" (core/text "abc")))
    (is (= 42 (core/text 42)))
    (is (true? (core/text true)))
    (is (= "" (core/text nil))))
  (testing "один лист сохраняет тип"
    (is (= "Clojure" (core/text [:title "Clojure"])))
    (is (= 349 (core/text [:price 349])))
    (is (true? (core/text [:flag true])))
    (is (= :kw (core/text [:k :kw]))))
  (testing "нормализованный узел с пустыми атрибутами"
    (is (= 349 (core/text [:price {} 349])))
    (is (= "Clojure" (core/text [:title {} "Clojure"]))))
  (testing "несколько листьев конкатенируются в строку"
    (is (= "ab" (core/text [:p "a" "b"])))
    (is (= "ab12" (core/text [:p [:a "a"] [:b "b" 12]]))))
  (testing "вложенность и пустые узлы"
    (is (= "Hello world" (core/text [:div [:p "Hello "] [:span "world"]])))
    (is (= "" (core/text [:empty])))
    (is (= "" (core/text [:empty {}])))
    (is (= "T349" (core/text [:item [:title "T"] [:price 349]]))))
  (testing "text-str всегда возвращает строку"
    (is (= "349" (core/text-str [:price 349])))
    (is (= "" (core/text-str [:empty])))
    (is (= "true" (core/text-str [:flag true])))))

(deftest child-getters-test
  (let [n [:item [:title "T"] [:price 10] [:price 20] [:title "T2"]]]
    (is (= [:title "T"] (core/child n :title)))
    (is (= [:price 10] (core/child n :price)))
    (is (nil? (core/child n :missing)))
    (is (= [[:title "T"] [:title "T2"]] (core/children-by-tag n :title)))
    (is (= [[:price 10] [:price 20]] (core/children-by-tag n :price)))
    (is (= [] (core/children-by-tag n :missing)))))

(deftest normalize-test
  (let [node [:catalog [:category [:item "x"]]]]
    (is (= [:catalog {}
            [:category {}
             [:item {} "x"]]]
           (core/normalize node)))
    (is (= [:catalog {:id "c"}
            [:category {}
             [:item {:id "i"} "x"]]]
           (core/normalize [:catalog {:id "c"}
                            [:category [:item {:id "i"} "x"]]])))
    (is (= (core/normalize node) (core/normalize (core/normalize node))))
    (is (= [:p {} "a" 1 true] (core/normalize [:p "a" 1 true])))
    (is (= [:br {}] (core/normalize [:br]))))
  (testing "ошибка на не-узле"
    (is (thrown? IllegalArgumentException (core/normalize "x")))
    (is (thrown? IllegalArgumentException (core/normalize [1 2])))))

(deftest with-text-and-children-test
  (let [n [:item {:id "i"} [:title "T"] [:price 1]]]
    (is (= [:item {:id "i"} "new"] (core/with-text n "new")))
    (is (= [:item {:id "i"} [:a {} "1"] [:b {} "2"]]
           (core/with-children n [[:a "1"] [:b "2"]]))))
  (testing "исходный узел не изменяется"
    (let [n [:item [:title "T"]]
          _ (core/with-text n "x")]
      (is (= [:item [:title "T"]] n)))))

(deftest serialize-parse-round-trip-test
  (let [tree [:catalog {:id "c"}
              [:category [:item {:in-stock true} "T" 42 3.5]]]]
    (is (= (core/normalize tree) (core/parse (core/serialize tree))))
    (is (= (core/parse (core/serialize tree))
           (core/parse (core/serialize (core/parse (core/serialize tree)))))))
  (testing "parse возвращает нормализованное дерево"
    (is (= [:a {} [:b {} "x"]] (core/parse "[:a [:b \"x\"]]"))))
  (testing "ошибки парсинга"
    (is (thrown? Exception (core/parse "[:a")))
    (is (thrown? Exception (core/parse "42")))
    (is (thrown? Exception (core/parse "{:a 1}")))
    (is (thrown? Exception (core/parse "")))))

(deftest save-load-edn-test
  (let [tree [:root {:id "r"} [:child "value"] [:n 7]]
        f (java.io.File/createTempFile "sexp-xml-" ".edn")
        path (.getAbsolutePath f)]
    (try
      (core/save-edn! tree path)
      (is (.exists f))
      (is (= (core/normalize tree) (core/load-edn path)))
      (finally
        (.delete f)))))
