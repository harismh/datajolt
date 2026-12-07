(ns stats-edge-cases)

(def shared '[:find ?b ?c ?h ?v :where [?b :badges/UserId ?u] [?c :comments/UserId ?u]
              [?h :postHistory/UserId ?u] [?v :votes/UserId ?u]])
(defn cases [n]
  [[shared (inc (* n n n n))]
   [(conj shared '[?u :users/Id ?id]) :incomplete-projection]
   ['[:find ?u ?b ?c ?h ?v :where [?v :votes/UserId ?u] [?b :badges/UserId ?u]
      [?u :users/Id ?id] [?h :postHistory/UserId ?u] [?c :comments/UserId ?u]] 1]
   ['[:find ?v ?b :where [?b :badges/UserId ?shared] [?v :votes/UserId ?shared]
      [?v :votes/VoteTypeId ?t] [(< ?t 0)]] n]
   ['[:find ?b ?c :where [?b :badges/UserId ?shared] [?c :comments/UserId ?shared]
      [?c :comments/Score ?s] [(>= ?s 0)] [(<= ?s 0)]] n]
   ['[:find ?v :where [?v :votes/VoteTypeId ?t] [(< ?t -1)]] 0]
   ['[:find ?a ?b :where [?a :badges/UserId ?u] [?b :badges/UserId ?u]] (inc (* n n))]
   ['[:find ?c ?v :where [?c :comments/UserId ?u] [?v :votes/UserId ?u]
      [?v :votes/PostId ?p] [?c :comments/PostId ?p]]
    (+ 1 (* (quot n 2) (quot n 2)) (* (quot (inc n) 2) (quot (inc n) 2)))]
   ['[:find ?a :where [?a :badges/UserId ?x] [?a :badges/UserId ?y]] (inc n)]
   ['[:find ?a ?b :where [?a :badges/Id ?id-a] [?b :comments/Id ?id-b]] (* (+ n 2) (+ n 2))]])
