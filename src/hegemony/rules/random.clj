(ns hegemony.rules.random)

(defn next-random [state]
  (mod (* 48271 state) 2147483647))

(defn seed-state
  "A valid nonzero LCG state derived from any integer seed."
  [seed]
  (inc (mod (Math/abs (long seed)) 2147483646)))

(defn uniform-floats
  "A vector of `n` deterministic doubles in [0, 1) from `seed`."
  [seed n]
  (loop [state (seed-state seed)
         result (transient [])
         index 0]
    (if (< index n)
      (let [state' (next-random state)]
        (recur state' (conj! result (/ (double state') 2147483647.0)) (inc index)))
      (persistent! result))))
