(ns sexp-xml.xslt-test
  (:require [clojure.test :refer [deftest is testing]]
            [sexp-xml.core :as core]
            [sexp-xml.xslt :as xslt]))

(deftest escape-html-test
  (is (= "&lt;script&gt;alert(&quot;x&quot;)&lt;/script&gt;"
         (xslt/escape-html "<script>alert(\"x\")</script>")))
  (is (= "a &amp; b &lt; c &gt; d &quot;e&quot; &#39;f&#39;"
         (xslt/escape-html "a & b < c > d \"e\" 'f'")))
  (is (= "&amp;lt;" (xslt/escape-html "&lt;")) "амперсанд экранируется первым")
  (is (= "" (xslt/escape-html "")))
  (is (= "42" (xslt/escape-html 42))))

(deftest render-simple-test
  (let [rules {:p (fn [_ children] (str "<p>" children "</p>"))}]
    (is (= "<p>Hello</p>" (xslt/render [:p "Hello"] rules))))
  (testing "вложенные узлы рендерятся снизу вверх"
    (let [rules {:div (fn [_ c] (str "<div>" c "</div>"))
                 :span (fn [_ c] (str "<span>" c "</span>"))}]
      (is (= "<div>Hello <span>world</span></div>"
             (xslt/render [:div "Hello " [:span "world"]] rules)))))
  (testing "несколько детей и примитивов"
    (let [rules {:ul (fn [_ c] (str "<ul>" c "</ul>"))
                 :li (fn [_ c] (str "<li>" c "</li>"))}]
      (is (= "<ul><li>1</li><li>2</li><li>3</li></ul>"
             (xslt/render [:ul [:li 1] [:li 2] [:li 3]] rules)))))
  (testing "пустой узел"
    (let [rules {:br (fn [_ _] "<br>")}]
      (is (= "<br>" (xslt/render [:br] rules)))
      (is (= "" (xslt/render [:empty] {}))))))

(deftest render-default-rule-test
  (testing "явное правило :default"
    (let [rules {:default (fn [node children]
                            (str "<" (name (core/tag node)) ">" children "</" (name (core/tag node)) ">"))
                 :b (fn [_ c] (str "<strong>" c "</strong>"))}]
      (is (= "<div><strong>Hi</strong></div>"
             (xslt/render [:div [:b "Hi"]] rules)))))
  (testing "без :default используется pass-through"
    (is (= "Hello world" (xslt/render [:div "Hello " [:span "world"]] {})))
    (is (= "Hello" (xslt/render [:div "Hello"] nil))))
  (testing ":default получает нормализованный узел"
    (let [rules {:default (fn [node children]
                            (str (if (= node [:x {} "y"]) "normalized:" "raw:")
                                 children))}]
      (is (= "normalized:y" (xslt/render [:x "y"] rules))))))

(deftest render-escaping-test
  (let [rules {:p (fn [_ c] (str "<p>" c "</p>"))}]
    (testing "текст экранируется"
      (is (= "<p>&lt;b&gt; &amp; &quot;q&quot; &#39;s&#39;</p>"
             (xslt/render [:p "<b> & \"q\" 's'"] rules))))
    (testing "экранирование во вложенных узлах"
      (let [r {:div (fn [_ c] (str "<div>" c "</div>"))
               :span (fn [_ c] (str "<span>" c "</span>"))}]
        (is (= "<div>1 &lt; 2 <span>3 &gt; 2</span></div>"
               (xslt/render [:div "1 < 2 " [:span "3 > 2"]] r)))))
    (testing "числа и булевы значения"
      (is (= "<p>42</p>" (xslt/render [:p 42] rules)))
      (is (= "<p>true</p>" (xslt/render [:p true] rules)))
      (is (= "<p>3.5</p>" (xslt/render [:p 3.5] rules))))
    (testing "nil-ребёнок даёт пустую строку"
      (is (= "<p>a</p>" (xslt/render [:p "a" nil] rules))))))

(deftest render-raw-test
  (testing "правило может вернуть raw"
    (let [rules {:p (fn [_ _] (xslt/raw "<p class=\"raw\">safe</p>"))}]
      (is (= "<p class=\"raw\">safe</p>" (xslt/render [:p "ignored"] rules)))))
  (testing "raw-лист не экранируется"
    (let [rules {:p (fn [_ c] (str "<p>" c "</p>"))}]
      (is (= "<p><em>raw</em></p>"
             (xslt/render [:p (xslt/raw "<em>raw</em>")] rules)))))
  (testing "raw-строка не экранируется даже с опасными символами"
    (is (= "<script>x < 1 && y > 2</script>"
           (xslt/render [:div (xslt/raw "<script>x < 1 && y > 2</script>")] {}))))
  (testing "raw? предикат"
    (is (true? (xslt/raw? (xslt/raw "x"))))
    (is (false? (xslt/raw? "x")))))

(deftest render-attrs-test
  (testing "правило получает нормализованный узел с атрибутами"
    (let [rules {:a (fn [node children]
                      (str "<a" (xslt/attrs->string (core/attrs node)) ">" children "</a>"))}]
      (is (= "<a href=\"/x?a=1&amp;b=2\" title=\"&quot;q&quot;\">link</a>"
             (xslt/render [:a {:href "/x?a=1&b=2" :title "\"q\""} "link"] rules)))))
  (testing "узел без атрибутов приходит с пустой мапой"
    (let [rules {:a (fn [node children]
                      (str "<a" (xslt/attrs->string (core/attrs node)) ">" children "</a>"))}]
      (is (= "<a>link</a>" (xslt/render [:a "link"] rules)))))
  (testing "attrs->string"
    (is (= "" (xslt/attrs->string {})))
    (is (= "" (xslt/attrs->string nil)))
    (is (= " a=\"1\" b=\"x\"" (xslt/attrs->string {:b "x" :a 1}))
        "атрибуты сортируются по имени")
    (is (= " data-x=\"&lt;y&gt;\"" (xslt/attrs->string {:data-x "<y>"})))
    (is (= "" (xslt/attrs->string {:hidden nil})) "nil-атрибуты пропускаются")))

(deftest render-errors-test
  (testing "недопустимое значение-ребёнок"
    (is (thrown? clojure.lang.ExceptionInfo
                 (xslt/render [:p {} {:map 1}] {})))
    (is (thrown? clojure.lang.ExceptionInfo
                 (xslt/render [:p {} [1 2 3]] {}))))
  (testing "правило должно быть функцией"
    (is (thrown? clojure.lang.ExceptionInfo
                 (xslt/render [:p "x"] {:p "<p>"})))
    (is (thrown? clojure.lang.ExceptionInfo
                 (xslt/render [:p "x"] {:default "x"})))))

(deftest render-root-and-scalar-test
  (is (= "hello" (xslt/render "hello" {})))
  (is (= "42" (xslt/render 42 {})))
  (is (= "" (xslt/render nil {})))
  (is (= "<b>x</b>" (xslt/render (xslt/raw "<b>x</b>") {})))
  (testing "корень-узел и вложенные raw-листья"
    (let [rules {:root (fn [_ c] (str "<main>" c "</main>"))
                 :b (fn [_ c] (str "<b>" c "</b>"))}]
      (is (= "<main><b>a &amp; b</b></main>"
             (xslt/render [:root [:b "a & b"]] rules))))))

(deftest render-rule-receives-rendered-children-test
  (let [rules {:parent (fn [_ children] (str "<p>" children "</p>"))
               :child (fn [_ children] (str "[" children "]"))}]
    (is (= "<p>[x][y]</p>"
           (xslt/render [:parent [:child "x"] [:child "y"]] rules)))))

(deftest render-full-html-snippet-test
  (let [tree [:catalog {:id "c1"}
              [:category {:id "b" :title "Books"}
               [:item {:id "i1" :in-stock true}
                [:title "Clojure & FP"]
                [:price 100.0]]]]
        rules {:catalog (fn [node c] (str "<section class=\"catalog\" data-id=\"" (core/attr node :id) "\">" c "</section>"))
               :category (fn [node c] (str "<section class=\"category\"><h2>" (core/attr node :title) "</h2>" c "</section>"))
               :item (fn [node c] (str "<article class=\"" (if (core/attr node :in-stock) "in-stock" "out") "\">" c "</article>"))
               :title (fn [_ c] (str "<h3>" c "</h3>"))
               :price (fn [_ c] (str "<p class=\"price\">" c " ₽</p>"))
               :default (fn [node c] (str "<" (name (core/tag node)) ">" c "</" (name (core/tag node)) ">"))}]
    (is (= (str "<section class=\"catalog\" data-id=\"c1\">"
                "<section class=\"category\"><h2>Books</h2>"
                "<article class=\"in-stock\"><h3>Clojure &amp; FP</h3>"
                "<p class=\"price\">100.0 ₽</p></article></section></section>")
           (xslt/render tree rules)))))
