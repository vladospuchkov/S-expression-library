(ns sexp-xml.demo-test
  (:require [clojure.string :as str]
            [clojure.test :refer [deftest is testing]]
            [sexp-xml.core :as core]
            [sexp-xml.demo :as demo]
            [sexp-xml.path :as path]
            [sexp-xml.sax :as sax]
            [sexp-xml.schema :as schema]))

(deftest demo-catalog-test
  (testing "дерево достаточно большое и глубокое"
    (is (>= (count (path/select demo/catalog [path/descendant :*])) 10))
    (is (= :catalog (core/tag demo/catalog)))
    (is (= 4 (count (path/select demo/catalog [path/descendant :item]))))
    (is (= 4 (count (path/select demo/catalog [path/descendant :title]))))
    (testing "минимум 3 уровня вложенности: catalog -> category -> item -> title"
      (is (= 4 (count (path/select demo/catalog [path/descendant :title]))))
      (is (= ["Clojure для практиков"]
             (mapv core/text
                   (path/select demo/catalog
                                [:catalog :category 0 :item 0 :title]))))))
  (testing "исходный каталог проходит схему"
    (is (= {:valid? true} (schema/validate demo/catalog demo/catalog-schema)))
    (is (= {:valid? true}
           (sax/validate (core/serialize demo/catalog) demo/catalog-schema)))))

(deftest demo-sax-report-test
  (is (= (demo/render-report demo/catalog)
         (demo/render-report-sax demo/catalog)))
  (is (= (core/normalize demo/catalog)
         (sax/parse (core/serialize demo/catalog)))))

(deftest demo-broken-catalog-test
  (let [broken (-> demo/catalog
                   (path/transform-nodes [path/descendant :item {:id "b-1"}]
                                         #(update % 1 dissoc :in-stock))
                   (path/transform-nodes [path/descendant :price 0]
                                         #(core/with-text % "дорого"))
                   (path/transform-nodes [path/descendant :item {:id "e-2"}]
                                         #(conj % [:unknown "?"])))
        res (schema/validate broken demo/catalog-schema)
        codes (set (map :code (:errors res)))]
    (is (false? (:valid? res)))
    (is (contains? codes :missing-attribute))
    (is (contains? codes :invalid-text-type))
    (is (contains? codes :unexpected-child))))

(deftest demo-render-report-test
  (let [html (demo/render-report demo/catalog)]
    (is (str/starts-with? html "<!DOCTYPE html>"))
    (is (str/includes? html "<html lang=\"ru\">"))
    (is (str/includes? html "<meta charset=\"utf-8\">"))
    (is (str/includes? html "Каталог товаров"))
    (is (str/includes? html "class=\"catalog\""))
    (is (str/includes? html "class=\"category\""))
    (is (str/includes? html "class=\"item in-stock\""))
    (is (str/includes? html "class=\"item out-of-stock\""))
    (is (str/includes? html "Clojure для практиков"))
    (is (str/includes? html "Структуры данных и алгоритмы"))
    (is (str/includes? html "₽"))
    (is (str/includes? html "</html>"))
    (testing "текст экранируется"
      (let [escaped (demo/render-report
                     [:catalog {:currency "RUB"}
                      [:category {:id "x" :title "<b>X & Y</b>"}
                       [:item {:id "i" :in-stock true}
                        [:title "A < B & C"] [:price 1.0]]]])]
        (is (str/includes? escaped "&lt;b&gt;X &amp; Y&lt;/b&gt;"))
        (is (str/includes? escaped "A &lt; B &amp; C"))))))
