(ns hegemony.sound
  "Which sounds a change of game state calls for. Pure: the engine side
  (hegemony.upbge.audio) installs a player with `set-player!`."
  (:require [hegemony.rules.game :as game]))

(def library
  "Cue -> file under sounds/ and its gain. Sources and licences are in
  sounds/SOUNDS.md."
  {:place         {:files ["place-1.ogg" "place-2.ogg" "place-3.ogg"] :volume 0.55}
   :place-other   {:files ["place-1.ogg" "place-2.ogg" "place-3.ogg"] :volume 0.3}
   :refused       {:files ["refused.ogg"] :volume 0.45}
   :capture       {:files ["capture.ogg"] :volume 0.5}
   :lost          {:files ["lost.ogg"] :volume 0.5}
   :building-won  {:files ["building-won.ogg"] :volume 0.5}
   :building-lost {:files ["building-lost.ogg"] :volume 0.45}
   :end-turn      {:files ["click.ogg"] :volume 0.4}
   :your-turn     {:files ["your-turn.wav"] :volume 0.3}
   :spring        {:files ["spring.ogg"] :volume 0.45}
   :summer        {:files ["summer.ogg"] :volume 0.45}
   :autumn        {:files ["autumn.ogg"] :volume 0.45}
   :winter        {:files ["winter.wav"] :volume 0.4}
   :freeze        {:files ["freeze.ogg"] :volume 0.5}
   :victory       {:files ["victory.ogg"] :volume 0.6}
   :defeat        {:files ["defeat.ogg"] :volume 0.6}
   :new-game      {:files ["new-game.ogg"] :volume 0.45}
   :toggle        {:files ["toggle.ogg"] :volume 0.4}})

(defn- building-owners [state]
  (into {} (map (fn [[c b]] [c (:owner b)])) (get-in state [:analysis :buildings])))

(defn- season-of [state]
  (when (and state (not= :off (game/season-rules state)))
    (game/season state)))

(defn cues
  "Sounds for `command` taking `before` to `after` with `result`, as heard
  by `viewer`: the human seat, or :any in hot-seat where every seat is
  local (the mover acts, the next seat is called, the winner celebrates)."
  [before after [kind] result viewer]
  (let [hotseat? (= :any viewer)
        mover (get-in before [:turn :player])
        viewer (if hotseat? mover viewer)
        mine? (= viewer mover)
        ok? (:ok? result)
        owner-before #(get-in before [:units % :owner])
        captured (:captured result)
        owners (building-owners before)
        owners' (building-owners after)
        winner (when-not (:winner before) (:winner after))
        freeze? (some #(= :freeze (first %))
                      (subvec (:history after []) (min (count (:history before []))
                                                       (count (:history after [])))))
        season' (season-of after)
        season (when (not= (season-of before) season') season')
        next-player (get-in after [:turn :player])
        handed-over? (and ok? (not winner) (not= mover next-player)
                          (or hotseat? (= viewer next-player)))
        headline? (or freeze? season winner)]
    (cond-> []
      (and (= :place kind) (not ok?) mine?) (conj :refused)
      (and (= :place kind) ok?) (conj (if mine? :place :place-other))
      (and (= :end-turn kind) ok? mine?) (conj :end-turn)
      (seq captured) (conj (if (and (not hotseat?) (some #(= viewer (owner-before %)) captured))
                             :lost :capture))
      (some (fn [[c o]] (and (= viewer o) (not= viewer (owners c)))) owners') (conj :building-won)
      (and (not hotseat?)
           (some (fn [[c o]] (and (= viewer o) (not= viewer (owners' c)))) owners)) (conj :building-lost)
      freeze? (conj :freeze)
      season (conj season)
      winner (conj (if (or hotseat? (= viewer winner)) :victory :defeat))
      (and handed-over? (not headline?)) (conj :your-turn))))

;; --- playback hook -----------------------------------------------------------

(defonce ^:private player (atom nil))

(defn set-player!
  "Install `f`, called with each cue keyword; nil removes it."
  [f]
  (reset! player f))

(defn cue!
  "Play `ks` through the installed player, if any."
  [& ks]
  (when-let [f @player]
    (doseq [k ks] (f k))))
