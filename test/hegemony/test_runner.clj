(ns hegemony.test-runner
  (:require [clojure.test :as t]
            [hegemony.rules-test]
            [hegemony.ai-test]
            [hegemony.plan-test]
            [hegemony.hud-test]
            [hegemony.sound-test]
            [hegemony.scenery-test]
            [hegemony.ui-test]))

(defn -main [& _]
  (let [{:keys [fail error]} (t/run-tests 'hegemony.rules-test 'hegemony.ai-test 'hegemony.plan-test 'hegemony.hud-test 'hegemony.sound-test 'hegemony.scenery-test 'hegemony.ui-test)]
    (System/exit (if (zero? (+ fail error)) 0 1))))
