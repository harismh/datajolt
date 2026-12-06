(require '[datalevin.jolt.ranked-text :as text])

(assert (= {"istanbul" 1 "οσ" 1 "𐐀" 1 "cat" 2}
           (text/term-frequencies "İSTANBUL ΟΣ 𐐀, a Cat cat")))
(assert (= {"a b" 1 "word" 1}
           (text/term-frequencies "A B word")))
(assert (= {"𐐀" 1}
           (text/term-frequencies (str "𐐀 " (apply str (repeat 64 "𐐀"))))))
(assert (= [2 1]
           (mapv second
                 (text/rank {"fox" 1} 3
                            (fn [_] {:df 2 :postings [[1 1 2] [2 2 2]]})
                            {:top 10 :offset 0}))))
(assert (= [2 3 1]
           (mapv second
                 (text/rank {"fox" 1} 3
                            (fn [_] {:df 3 :postings [[1 1 1] [2 1 1] [3 1 1]]})
                            {:top 3}))))
(println "RANKED-TEXT-VERIFIED")
