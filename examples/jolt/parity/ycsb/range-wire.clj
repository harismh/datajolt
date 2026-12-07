(require '[datalevin.core :as d]
         '[datalevin.jolt.kv-codec :as codec]
         '[datalevin.jolt.remote-wire :as wire])
(import '[java.io ByteArrayInputStream ByteArrayOutputStream DataInputStream DataOutputStream])

(defn rejected? [kind f]
  (try
    (f)
    false
    (catch clojure.lang.ExceptionInfo e (= kind (:error (ex-data e))))))

(defn response-buffer [writer value]
  (let [bytes (ByteArrayOutputStream.)]
    (writer {:out (DataOutputStream. bytes)} value)
    (.toByteArray bytes)))

(defn encoded-response [response]
  (update response :value
          (fn [rows]
            (mapv (fn [[key value]] [(codec/encode :string key) (codec/encode :data value)])
                  rows))))

(defn parse-buffer [bytes allow-page?]
  (wire/read! {:in (DataInputStream. (ByteArrayInputStream. bytes))}
              wire/max-frame-bytes allow-page?))

(defn parse-text [text]
  (let [buffer (ByteArrayOutputStream.)
        out (DataOutputStream. buffer)
        payload (.getBytes ^String text "UTF-8")]
    (.writeInt out 0x4a4c5431)
    (.writeInt out (alength payload))
    (.write out payload)
    (parse-buffer (.toByteArray buffer) false)))

(let [quoted (mapv (fn [n]
                     (let [slashes (apply str (repeat n "\\"))]
                       [(str slashes "\"; #_ [[ 𝄞" slashes) slashes]))
                   (range 8))
      value [quoted \; \" \\ \[ \] \{ \} \newline]
      nest #(reduce (fn [v _] [v]) "漢字" (range %))]
  (assert (= value (parse-text (pr-str value))))
  (assert (= (nest 128) (parse-text (pr-str (nest 128)))))
  (assert (rejected? :remote/frame #(parse-text (pr-str (nest 129)))))
  (doseq [form ["[\"; #_\" ; ignored\n 1]" "[\"; #_\" #_0 1]"]]
    (assert (rejected? :remote/frame #(parse-text form)))))

(let [shape {:value [["🧪" ["" "a\u0000b" "quoted\";#_\\" "漢字" "𝄞"
                                       (apply str (repeat 300 "x"))
                                       (apply str (repeat 33000 "x"))]]
                     ["empty" []]]}
      page (response-buffer wire/write-page! (encoded-response shape))
      generic {:value [["x" [17 :keyword (byte-array [0 -1])]]]}
      fallback (parse-buffer (response-buffer wire/write-page! (encoded-response generic)) false)
      corrupt (aclone page)]
  (assert (= shape (parse-buffer page true)))
  (assert (= {:value []}
             (parse-buffer (response-buffer wire/write-page! {:value []}) true)))
  (assert (rejected? :remote/protocol #(parse-buffer page false)))
  (assert (= [17 :keyword [0 -1]]
             (update (get-in fallback [:value 0 1]) 2 vec)))
  (aset-byte corrupt 8 (byte -1))
  (assert (rejected? :remote/frame #(parse-buffer corrupt true)))
  (assert (rejected? :remote/frame
             #(wire/read! {:in (DataInputStream. (ByteArrayInputStream. page))} 8 true)))
  (let [deep (reduce (fn [x _] [x]) nil (range 129))]
    (assert (rejected? :remote/frame
                       #(parse-buffer (response-buffer wire/write! deep) true)))))

(let [shape {:value (mapv (fn [n] [(str n) []]) (range 100))}
      ordinary (response-buffer wire/write! shape)
      encoded (response-buffer wire/write-page! (encoded-response shape))
      quota (- (alength ordinary) 8)]
  (assert (> (alength encoded) (alength ordinary)))
  (with-redefs [wire/max-frame-bytes quota]
    (assert (= shape (parse-buffer (response-buffer wire/write-page! (encoded-response shape))
                                   false)))))

(when-let [uri (first *command-line-args*)]
  (with-open [a (d/open-kv uri)
              b (d/open-kv uri)]
    (d/open-dbi a "records")
    (d/open-dbi a "binary")
    (let [value ["same" "🧪" "" "quoted\";#_\\" "漢字"]]
      (d/transact-kv a "records" [[:put "aa" value] [:put "bb" value] [:put "cc" ["𐀀"]]]
                     :string :data)
      (assert (= [["aa" value] ["bb" value]]
                 (d/get-first-n b "records" 2 [:at-least "aa"] :string :data)))
      (assert (= [["bb" value]]
                 (d/get-first-n b "records" 1 [:greater-than "aa"] :string :data)))
      (assert (= [["cc" ["𐀀"]] ["bb" value]]
                 (d/get-first-n b "records" 2 [:closed-back "cc" "aa"] :string :data)))
      (assert (= [] (d/get-first-n b "records" 0 [:all] :string :data)))
      (assert (= [] (d/get-first-n b "records" 2 [:greater-than "zz"] :string :data)))
      (assert (= [value value] (d/get-first-n b "records" 2 [:all] :string :data true)))
      (assert (rejected? :remote/server #(d/get-first-n b "records" 1 [:unknown] :string :data)))
      (d/transact-kv a "records" [[:put "bb" [17 (byte-array [7 -2])]]] :string :data)
      (let [[[key [n raw]]] (d/get-first-n b "records" 1 [:at-least "bb"] :string :data)]
        (assert (= ["bb" 17 [7 -2]] [key n (vec raw)])))
      (let [key #(byte-array [%])]
        (d/transact-kv a "binary" (mapv (fn [n] [:put (key n) value]) [0 1 127 -128 -1])
                       :bytes :data)
        (assert (= [[1] [127] [-128]]
                   (mapv (comp vec first)
                         (d/get-first-n b "binary" 3 [:closed (key 1) (key -1)] :bytes :data))))
        (assert (= [[-128] [127]]
                   (mapv (comp vec first)
                         (d/get-first-n b "binary" 2 [:open-back (key -1) (key 0)] :bytes :data))))))))
(println "RANGE-WIRE-VERIFIED")
