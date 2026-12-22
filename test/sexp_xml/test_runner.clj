(ns sexp-xml.test-runner
  "Простой запускатор тестов без внешних зависимостей.

  Запуск: clojure -M:test"
  (:require [clojure.test :as t]
            [sexp-xml.core-test]
            [sexp-xml.path-test]
            [sexp-xml.schema-test]
            [sexp-xml.xslt-test]
            [sexp-xml.sax-test]
            [sexp-xml.demo-test]))

(def test-namespaces
  '[sexp-xml.core-test
    sexp-xml.path-test
    sexp-xml.schema-test
    sexp-xml.xslt-test
    sexp-xml.sax-test
    sexp-xml.demo-test])

(defn -main [& _]
  (let [{:keys [fail error] :as summary} (apply t/run-tests test-namespaces)]
    (println "Итог:" (pr-str (select-keys summary [:test :pass :fail :error])))
    (flush)
    (System/exit (if (zero? (+ (or fail 0) (or error 0))) 0 1))))
