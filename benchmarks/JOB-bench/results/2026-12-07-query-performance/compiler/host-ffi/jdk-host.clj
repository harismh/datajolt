(load-file (System/getenv "JOB_COMMON"))
(with-open [^HostFFM host (HostFFM. (System/getenv "DATALEVIN_JOLT_COLUMNS_LIBRARY") (System/getenv "JOB_STORE"))]
  (measure! (fn [^String wire] (.query host wire))
            (fn [] (.resetClock host))
            (fn [] (.calls host))
            (fn [] (.nanos host))))
