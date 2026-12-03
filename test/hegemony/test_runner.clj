(ns hegemony.test-runner
  (:require [clojure.test :as t]
            [hegemony.rules-test]
            [hegemony.ai-test]
            [hegemony.hud-test]
            [hegemony.scenery-test]))

(defn -main [& _]
  (let [{:keys [fail error]} (t/run-tests 'hegemony.rules-test 'hegemony.ai-test 'hegemony.hud-test 'hegemony.scenery-test)]
    (System/exit (if (zero? (+ fail error)) 0 1))))
