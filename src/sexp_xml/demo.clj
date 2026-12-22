(ns sexp-xml.demo
  "Демонстрационный сценарий: каталог интернет-магазина.

  Запуск:
      clojure -M:demo

  Скрипт создаёт дерево каталога, валидирует его, показывает ошибки на
  испорченной копии, выполняет запросы/модификации и сохраняет HTML-отчёт
  в `output.html`."
  (:require [clojure.string :as str]
            [sexp-xml.core :as core]
            [sexp-xml.path :as path]
            [sexp-xml.sax :as sax]
            [sexp-xml.schema :as schema]
            [sexp-xml.xslt :as xslt]))

;; ---------------------------------------------------------------------------
;; Данные и схема
;; ---------------------------------------------------------------------------

(def catalog
  "Реалистичное дерево каталога: 4 уровня вложенности, 25 узлов."
  [:catalog {:currency "RUB" :generated "2026-12-19"}
   [:category {:id "books" :title "Книги"}
    [:item {:id "b-1" :in-stock true}
     [:title "Clojure для практиков"]
     [:price 1290.0]
     [:author "Иван Петров"]
     [:tags [:tag "clojure"] [:tag "fp"]]]
    [:item {:id "b-2" :in-stock false}
     [:title "Структуры данных и алгоритмы"]
     [:price 890.0]
     [:author "Анна Смирнова"]]]
   [:category {:id "electronics" :title "Электроника"}
    [:item {:id "e-1" :in-stock true}
     [:title "Механическая клавиатура"]
     [:price 4500.0]
     [:brand "Keychron"]]
    [:item {:id "e-2" :in-stock true}
     [:title "Беспроводная мышь"]
     [:price 2200.0]
     [:brand "Logitech"]
     [:tags [:tag "wireless"] [:tag "office"]]]]])

(def catalog-schema
  "Схема каталога: обязательные атрибуты, разрешённые дети, типы текста."
  {:root :catalog
   :tags
   {:catalog
    {:attrs {:currency {:type :string :required true}
             :generated {:type :string :required false}}
     :children {:category {:min 1 :max 10}}
     :text-type :none}

    :category
    {:attrs {:id {:type :string :required true}
             :title {:type :string :required true}}
     :children {:item {:min 1 :max 20}}
     :text-type :none}

    :item
    {:attrs {:id {:type :string :required true}
             :in-stock {:type :bool :required true}}
     :children {:title {:min 1 :max 1}
                :price {:min 1 :max 1}
                :author {:min 0 :max 1}
                :brand {:min 0 :max 1}
                :tags {:min 0 :max 1}}
     :text-type :none}

    :title {:children :none :text-type :string}
    :price {:children :none :text-type :float}
    :author {:children :none :text-type :string}
    :brand {:children :none :text-type :string}

    :tags {:children {:tag {:min 0 :max 10}}
           :text-type :none}

    :tag {:children :none :text-type :string}}})

;; ---------------------------------------------------------------------------
;; Вспомогательный вывод
;; ---------------------------------------------------------------------------

(defn- section [title]
  (println (str "\n=== " title " ===")))

(defn- print-tree-summary [tree]
  (println "Корень:" (core/tag tree)
           "| атрибуты:" (pr-str (core/attrs tree)))
  (println "Всего узлов:" (count (path/select tree [path/descendant :*]))
           "| элементов <item>:" (count (path/select tree [path/descendant :item]))))

(defn- print-nodes [label nodes]
  (println (str label " (" (count nodes) "):"))
  (doseq [n nodes]
    (println "  -" (pr-str n))))

(defn- print-errors [result]
  (println "valid? =" (:valid? result))
  (doseq [{:keys [code path message]} (:errors result)]
    (println (str "  [" (name code) "] путь " (pr-str path) ": " message))))

;; ---------------------------------------------------------------------------
;; HTML-отчёт
;; ---------------------------------------------------------------------------

(def html-rules
  "Правила трансформации каталога в HTML5."
  {:catalog
   (fn [node children]
     (str "<section class=\"catalog\" data-currency=\""
          (xslt/escape-html (get (core/attrs node) :currency "RUB"))
          "\">\n  <h1>Каталог товаров</h1>\n"
          children
          "\n</section>"))

   :category
   (fn [node children]
     (str "<section class=\"category\" id=\"cat-"
          (xslt/escape-html (get (core/attrs node) :id "unknown"))
          "\">\n  <h2>"
          (xslt/escape-html (get (core/attrs node) :title "Без названия"))
          "</h2>\n"
          children
          "\n</section>"))

   :item
   (fn [node children]
     (let [in-stock? (get (core/attrs node) :in-stock false)
           class-name (cond-> "item"
                        in-stock? (str " in-stock")
                        (not in-stock?) (str " out-of-stock"))]
       (str "<article class=\"" class-name
            "\" data-id=\""
            (xslt/escape-html (get (core/attrs node) :id "unknown"))
            "\">\n"
            children
            "\n</article>")))

   :title (fn [_ children] (str "<h3>" children "</h3>"))
   :price (fn [_ children] (str "<p class=\"price\">" children " ₽</p>"))
   :author (fn [_ children] (str "<p class=\"author\">Автор: " children "</p>"))
   :brand (fn [_ children] (str "<p class=\"brand\">Бренд: " children "</p>"))
   :tags (fn [_ children] (str "<p class=\"tags\">Теги: " children "</p>"))
   :tag (fn [_ children] (str "<span class=\"tag\">" children "</span>"))

   :default
   (fn [node children]
     (let [t (name (core/tag node))]
       (str "<" t ">" children "</" t ">")))})

(defn- html-page [body]
  (str "<!DOCTYPE html>\n"
       "<html lang=\"ru\">\n<head>\n"
       "  <meta charset=\"utf-8\">\n"
       "  <meta name=\"viewport\" content=\"width=device-width, initial-scale=1\">\n"
       "  <title>Каталог интернет-магазина</title>\n"
       "  <style>\n"
       "    body { font-family: system-ui, sans-serif; max-width: 960px; margin: 2rem auto; padding: 0 1rem; color: #1f2937; }\n"
       "    h1 { border-bottom: 2px solid #2563eb; padding-bottom: .4rem; }\n"
       "    .category { margin: 1.5rem 0; padding: 1rem; background: #f8fafc; border-radius: 8px; }\n"
       "    .item { margin: .75rem 0; padding: .75rem 1rem; border-left: 4px solid #16a34a; background: #fff; }\n"
       "    .item.out-of-stock { border-left-color: #dc2626; opacity: .7; }\n"
       "    .item h3 { margin: 0 0 .35rem; }\n"
       "    .price { font-weight: 700; color: #2563eb; }\n"
       "    .tag { display: inline-block; margin-right: .4rem; padding: .1rem .45rem; border-radius: 999px; background: #e0e7ff; font-size: .85rem; }\n"
       "  </style>\n"
       "</head>\n<body>\n"
       body
       "\n</body>\n</html>\n"))

(defn render-report
  "HTML-отчёт, отрисованный рекурсивным XSLT-рендерером по дереву."
  [tree]
  (html-page (xslt/render tree html-rules)))

(defn render-report-sax
  "Тот же HTML-отчёт, но трансформация идёт потоково по SAX-событиям из EDN."
  [tree]
  (html-page (sax/render (core/serialize tree) html-rules)))

;; ---------------------------------------------------------------------------
;; Сценарий
;; ---------------------------------------------------------------------------

(defn -main [& _]
  (section "1. Исходное дерево")
  (print-tree-summary catalog)
  (println "EDN (фрагмент):" (subs (core/serialize catalog) 0 180) "...")

  (section "2. Валидация корректного дерева")
  (let [result (schema/validate catalog catalog-schema)]
    (print-errors result)
    (assert (:valid? result) "Корректное дерево должно проходить валидацию"))

  (section "3. Валидация намеренно испорченного дерева")
  (let [broken (-> catalog
                   (path/transform-nodes [path/descendant :item {:id "b-1"}]
                                         #(update % 1 dissoc :in-stock))
                   (path/transform-nodes [path/descendant :price 0]
                                         #(core/with-text % "дорого"))
                   (path/transform-nodes [path/descendant :item {:id "e-2"}]
                                         #(conj % [:unknown "?"])))
        tree-result (schema/validate broken catalog-schema)
        sax-result (sax/validate (core/serialize broken) catalog-schema)]
    (assert (= (frequencies (:errors tree-result))
               (frequencies (:errors sax-result)))
            "Потоковый и обычный валидаторы должны совпадать")
    (print-errors sax-result))

  (section "4. Запросы select")
  (print-nodes "Товары в наличии"
               (path/select catalog [path/descendant :item {:in-stock true}]))
  (print-nodes "Цены дешевле 2000"
               (path/select catalog [path/descendant :price (fn [n] (< (core/text n) 2000))]))
  (print-nodes "Названия товаров первой категории"
               (path/select catalog [path/descendant :category 0 :item :title]))
  (print-nodes "Родители тегов (ось :..)"
               (path/select catalog [path/descendant :tag :..]))
  (print-nodes "Предки заголовка товара b-1 (ось :ancestor)"
               (path/select catalog [path/descendant :item {:id "b-1"} :title :ancestor]))
  (print-nodes "Товар после b-1 в категории (ось :following-sibling)"
               (path/select catalog [path/descendant :item {:id "b-1"} :following-sibling]))
  (print-nodes "Первый товар в наличии"
               (path/select catalog [path/descendant :item {:in-stock true} :first]))
  (print-nodes "Последний товар (шаг :last)"
               (path/select catalog [path/descendant :item :last]))

  (section "5. Модификации transform-nodes / remove-nodes")
  (let [discounted (path/transform-nodes
                    catalog [path/descendant :price]
                    #(core/with-text % (* 0.9 (double (core/text %)))))
        restocked (path/transform-nodes
                   discounted [path/descendant :item {:id "b-2"}]
                   #(assoc-in % [1 :in-stock] true))
        renamed (path/transform-nodes
                 restocked [path/descendant :category {:id "books"}]
                 #(assoc-in % [1 :title] "Книги и учебники"))
        filtered (path/remove-nodes
                  renamed [path/descendant :item
                           (fn [n] (> (core/text (core/child n :price)) 4000))])]
    (println "Цены после скидки 10%:"
             (pr-str (mapv core/text (path/select filtered [path/descendant :price]))))
    (println "b-2 в наличии:"
             (pr-str (path/select filtered [path/descendant :item {:id "b-2"} {:in-stock true}])))
    (println "Название категории books:"
             (pr-str (some-> (path/select-one
                              filtered [path/descendant :category {:id "books"}])
                             (core/attr :title))))
    (println "Осталось товаров:" (count (path/select filtered [path/descendant :item])))

    (section "6. Потоковый SAX-режим")
    (let [edn (core/serialize catalog)
          parsed (sax/parse edn)
          sax-validation (sax/validate edn catalog-schema)
          sax-html (render-report-sax catalog)]
      (println "Первые события потока:")
      (doseq [ev (take 5 (sax/events edn))]
        (println " " (pr-str ev)))
      (println "Разобрано узлов:" (count (path/select parsed [path/descendant :*]))
               "| дерево совпадает:" (= parsed (core/normalize catalog)))
      (println "Валидация через SAX:" (pr-str sax-validation))
      (println "SAX-рендеринг совпадает с XSLT:"
               (= sax-html (render-report catalog))))

    (section "7. HTML-отчёт")
    (let [html (render-report-sax filtered)
          file "output.html"]
      (assert (= html (render-report filtered))
              "SAX- и XSLT-рендеринг должны совпадать")
      (spit file html :encoding "UTF-8")
      (println "Отчёт сохранён в" (str (System/getProperty "user.dir") "/" file))
      (println "Размер:" (count html) "символов")))

  (println "\nГотово."))
