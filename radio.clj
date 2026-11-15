#!/usr/bin/env bb

;; Author: Philipp Moers <soziflip@gmail.com>
;; Ported to Clojure / Babashka

(ns radio
  (:require [clojure.java.io :as io]
            [clojure.java.shell :as sh]
            [clojure.string :as str])
  (:import [java.io File]
           [java.lang ProcessBuilder ProcessBuilder$Redirect]
           [java.net Socket InetSocketAddress]
           [java.time LocalDateTime LocalTime]
           [java.time.format DateTimeFormatter]))

(def radio-station-pairs
  [["1LIVE" "http://wdr-1live-live.icecast.wdr.de/wdr/1live/live/mp3/128/stream.mp3"]
   ["1LIVE DIGGI" "http://wdr-1live-diggi.icecast.wdr.de/wdr/1live/diggi/mp3/128/stream.mp3"]
   ["WDR 2" "http://wdr-wdr2-rheinland.icecast.wdr.de/wdr/wdr2/rheinland/mp3/128/stream.mp3"]
   ["WDR 3" "http://wdr-wdr3-live.icecast.wdr.de/wdr/wdr3/live/mp3/256/stream.mp3"]
   ["WDR 4" "http://wdr-wdr4-live.icecast.wdr.de/wdr/wdr4/live/mp3/128/stream.mp3"]
   ["WDR 5" "http://wdr-wdr5-live.icecast.wdr.de/wdr/wdr5/live/mp3/128/stream.mp3"]
   ["Die Maus" "https://wdr-diemaus-live.icecastssl.wdr.de/wdr/diemaus/live/mp3/128/stream.mp3"]
   ["Brainradio Klassik" "http://brainradioklassik.stream.laut.fm/brainradioklassik"]
   ["Linn Jazz" "http://radio.linn.co.uk:8000/autodj"]
   ["Radio Swiss Jazz" "http://www.radioswissjazz.ch/live/mp3.m3u"]
   ["RTL 102.5" "https://streamingv2.shoutcast.com/rtl-1025"]
   ["Lounge Radio" "https://stream.laut.fm/loungeradio"]
   ["Soul Radio" "http://soulradio02.live-streams.nl:80/live"]
   ["The Summit FM" "http://streamer2.legatocommunications.com/wapshq"]
   ["WBGO" "https://wbgo.streamguys1.com/wbgo128"]
   ["WSM AM" "https://stream01048.westreamradio.com/wsm-am-mp3"]
   ["WXPN 88.5" "https://wxpnhi.xpn.org/xpnhi"]
   ["fip Radio" "http://direct.fipradio.fr/live/fip-midfi.mp3"]])

(def radio-station-order (mapv first radio-station-pairs))
(def radio-station-list (into {} radio-station-pairs))

(def station-whitelist
  (into #{"http://wdr-1live-live.icecast.wdr.de/wdr/1live/live/mp3/128/stream.mp3"
          "http://wdr-1live-diggi.icecast.wdr.de/wdr/1live/diggi/mp3/128/stream.mp3"
          "http://wdr-wdr2-rheinland.icecast.wdr.de/wdr/wdr2/rheinland/mp3/128/stream.mp3"
          "http://wdr-wdr3-live.icecast.wdr.de/wdr/wdr3/live/mp3/256/stream.mp3"
          "http://wdr-wdr4-live.icecast.wdr.de/wdr/wdr4/live/mp3/128/stream.mp3"
          "http://wdr-wdr5-live.icecast.wdr.de/wdr/wdr5/live/mp3/128/stream.mp3"
          "https://wdr-diemaus-live.icecastssl.wdr.de/wdr/diemaus/live/mp3/128/stream.mp3"
          "http://radio.linn.co.uk:8000/autodj"
          "https://stream.laut.fm/loungeradio"
          "http://www.radioswissjazz.ch/live/mp3.m3u"
          "https://wbgo.streamguys1.com/wbgo128"
          "https://stream01048.westreamradio.com/wsm-am-mp3"
          "http://direct.fipradio.fr/live/fip-midfi.mp3"}
        (vals radio-station-list)))

(def audio-src-fallback
  (str (System/getenv "HOME") "/snd/lake-street-dive-better-not-tell-you-live.mp3"))

(def alsa-device (or (System/getenv "ALSA_DEVICE") "default"))
(def alarm-default-duration 60)
(def volume-init 100)
(def volume-increment-init 60)
(def volume-increment-count 15)
(def volume-increment-frequency (* 60 2))
(def volume-increment-amount 5)
(def vlc-gain (or (System/getenv "VLC_GAIN") "0.9"))
(def vlc-rc-host "localhost")
(def vlc-rc-port 9592)

(def alarm-cron-line "MANAGED RADIO ALARM CRON")
(def timer-cron-line "MANAGED RADIO TIMER CRON")

(def state-dir "/tmp/radiopi")
(def pidfile-vlc (str state-dir "/vlc.pid"))
(def pidfile-inc (str state-dir "/volume_increment.pid"))
(def portfile (str state-dir "/vlc.port"))
(def volumefile (str state-dir "/vlc.volume"))
(def statusfile (str state-dir "/status.txt"))
(def tmp-crontab-file (str state-dir "/crontab.txt"))

;; Forward declarations
(declare get-self-path)
(declare start-radio!)
(declare list-stations!)
(declare print-status-msg!)
(declare stop-playback!)
(declare disable-timer!)
(declare set-sleep-timer!)
(declare get-vlc-volume)
(declare set-vlc-volume!)
(declare stop-volume-increment!)
(declare enable-alarm!)
(declare disable-alarm!)
(declare run-volume-increment-loop)
(declare pick-random-station)

(defn delete-file-if-exists! [path-or-file]
  (let [f (io/file path-or-file)]
    (when (.exists f)
      (.delete f))))

(defn has-cmd? [cmd]
  (zero? (:exit (sh/sh "command" "-v" cmd))))

(defn require-cmd! [cmd]
  (when-not (has-cmd? cmd)
    (println (str "ERROR: Command " cmd " required. Please install the corresponding package!"))
    (System/exit 1)))

(defn get-self-path []
  (let [raw (or (System/getProperty "babashka.file")
                *file*
                "radio.clj")]
    (.. (io/file raw) getCanonicalFile getAbsolutePath)))

(defn get-self-name []
  (.getName (io/file (get-self-path))))

(defn print-help-msg []
  (let [self (get-self-name)]
    (println (str self " - play some web radio

SYNOPSIS

    " self " [OPTIONS]       [QUERY|URL]           Start radio (synchronously).
    " self " [OPTIONS] start [QUERY|URL]           Start radio (in the background).
    " self " stop                                  Stop radio.
    " self " sleep <D>                             Stop radio in <D> minutes.
    " self " nosleep                               Remove scheduled timer.
    " self " status                                Print information about currently played station.
    " self " list                                  List available radio stations (hardcoded in this script).
    " self " volume [[+-]<num>]                    Set (or get) audio volume (get has a known bug). This will also abort the volume increments in case of the --wake-up functionality.
    " self " enable <H> <M> [<D> [<DOW> [<S>]]]    Schedule alarm at <Hour>:<Minute> for <Duration> mins on day <DOW> (0-7, 0 and 7 are Sunday, or * for every day) with station <S> (or random if omitted).
    " self " disable [<ID>]                        Remove scheduled alarm (all or by ID).
    " self " help                                  Print this help message.

DESCRIPTION

    " self " is a small script to conveniently play some web radio, e.g. on a Raspberry Pi.

NOTE

    Either provide a query to search for saved radio stations or provide a web radio URL.
    If a URL is provided, it will start playing immmediately.
    If the query matches exactly one station, it will pick it and start playing immmediately.
    If the query matches more than one station, you can pick a station interactively.

OPTIONS

    --non-interactive   | -n          If query matches more than one station, exit with failure.
    --random            | -r          Instead of taking query or URL, pick a random station.
    --wake-up           | -w          Start with low volume and increase over time (wakeup alarm).
"))))

(defn raspberry-pi? []
  (let [f (io/file "/proc/device-tree/model")]
    (and (.exists f)
         (str/includes? (slurp f) "Raspberry Pi"))))

(defn verify-vlc-volume-decoupled! []
  (let [conf (io/file "/etc/pulse/daemon.conf")]
    (when-not (and (.exists conf)
                   (re-find #"(?m)^flat-volumes\s*=\s*no" (slurp conf)))
      (println "ERROR: Please decouple vlc volume from system volume by adding\n'flat-volumes = no'\nto your /etc/pulse/daemon.conf For details, see\nhttps://superuser.com/questions/770028/decoupling-vlc-volume-and-system-volume")
      (System/exit 1))))

(defn init-state-dir! []
  (.mkdirs (io/file state-dir)))

(defn check-system! []
  (init-state-dir!)
  (when (raspberry-pi?)
    (verify-vlc-volume-decoupled!)))

(defn pid-running? [pid]
  (try
    (let [pid-str (str/trim (str pid))]
      (if (str/blank? pid-str)
        false
        (let [pid-long (Long/parseLong pid-str)]
          (if-let [opt (try (java.lang.ProcessHandle/of pid-long) (catch Throwable _ nil))]
            (and (.isPresent opt) (.isAlive (.get opt)))
            (zero? (:exit (sh/sh "kill" "-0" pid-str)))))))
    (catch Throwable _
      false)))

(defn playing? []
  (let [f (io/file pidfile-vlc)]
    (and (.exists f)
         (let [pid (str/trim (slurp f))]
           (and (not (str/blank? pid))
                (pid-running? pid))))))

(defn get-running-radio-port []
  (let [f (io/file portfile)]
    (if (.exists f)
      (let [port (str/trim (slurp f))]
        (if (str/blank? port)
          (do
            (println (str "ERROR: Can't find portfile " portfile "!"))
            (System/exit 1))
          port))
      (do
        (println (str "ERROR: Can't find portfile " portfile "!"))
        (System/exit 1)))))

(defn wait-until-tcp-port-open [host port]
  (let [port-num (if (string? port) (Integer/parseInt port) (int port))]
    (loop [attempts 0]
      (let [open? (try
                    (with-open [s (Socket.)]
                      (.connect s (InetSocketAddress. ^String host (int port-num)) 200)
                      true)
                    (catch Exception _ false))]
        (if open?
          true
          (do
            (Thread/sleep 20)
            (recur (inc attempts))))))))

(defn send-vlc-command! [cmd]
  (let [port-str (get-running-radio-port)
        port (Integer/parseInt port-str)]
    (try
      (with-open [socket (Socket.)]
        (.connect socket (InetSocketAddress. ^String vlc-rc-host (int port)) 1000)
        (let [writer (io/writer (.getOutputStream socket))]
          (.write writer (str cmd "\n"))
          (.flush writer)))
      (catch Exception e
        (println (str "WARNING: Failed to send command to VLC: " (.getMessage e)))))))

(defn get-vlc-volume []
  (let [f (io/file volumefile)]
    (if (and (.exists f) (> (.length f) 0))
      (let [vol (str/trim (slurp f))]
        (if (str/blank? vol)
          (do (spit volumefile (str volume-init "\n")) (str volume-init))
          vol))
      (do
        (spit volumefile (str volume-init "\n"))
        (str volume-init)))))

(defn set-vlc-volume! [volume-str]
  (if-not (re-matches #"^[+-]?[0-9]+$" volume-str)
    (do
      (println (str "ERROR: Invalid volume " volume-str))
      (System/exit 1))
    (let [abs-volume (if (or (str/starts-with? volume-str "+")
                             (str/starts-with? volume-str "-"))
                       (let [current-vol (Integer/parseInt (get-vlc-volume))
                             delta (Integer/parseInt volume-str)]
                         (+ current-vol delta))
                       (Integer/parseInt volume-str))]
      (send-vlc-command! (str "volume " volume-str))
      (spit volumefile (str abs-volume "\n"))
      (println (str "Set VLC volume to " abs-volume)))))

(defn test-audio-source? [url]
  (cond
    (.exists (io/file url)) true
    (contains? station-whitelist url) true
    :else
    (try
      (let [res (sh/sh "timeout" "3s" "curl" "-sI" "-f" "-o" "/dev/null" "-w" "%{content_type}\n" url)
            ct (str/trim (:out res))]
        (boolean (re-find #"^audio/" ct)))
      (catch Exception _ false))))

(defn pick-random-station []
  (loop [attempts 0]
    (if (>= attempts 5)
      (do
        (println (str "Maximum attempts reached! Using fallback audio source " audio-src-fallback))
        {:title audio-src-fallback
         :url audio-src-fallback})
      (let [station (rand-nth radio-station-order)
            url (get radio-station-list station)]
        (if (test-audio-source? url)
          (do
            (println (str "Station randomly set to " station))
            {:title station
             :url url})
          (do
            (println (str "Station " station " does not look like an audio source. Trying another one..."))
            (recur (inc attempts))))))))

(defn pick-station-interactively [query]
  (require-cmd! "fzf")
  (let [pb (doto (ProcessBuilder. ["fzf" "-q" (or query "")])
             (.redirectInput ProcessBuilder$Redirect/PIPE)
             (.redirectOutput ProcessBuilder$Redirect/PIPE)
             (.redirectError ProcessBuilder$Redirect/INHERIT))
        proc (.start pb)]
    (with-open [w (io/writer (.getOutputStream proc))]
      (doseq [station radio-station-order]
        (.write w (str station "\n"))))
    (let [out (slurp (.getInputStream proc))
          exit (.waitFor proc)]
      (if (zero? exit)
        (str/trim out)
        ""))))

(defn find-station [query-or-url]
  (when (and query-or-url (not (str/blank? query-or-url)))
    (or
     ;; 1. Exact match in radio-station-list
     (when (contains? radio-station-list query-or-url)
       {:title query-or-url
        :url (get radio-station-list query-or-url)})
     ;; 2. Local file
     (when (.exists (io/file query-or-url))
       {:title query-or-url
        :url query-or-url})
     ;; 3. Direct URL
     (when (test-audio-source? query-or-url)
       {:title query-or-url
        :url query-or-url})
     ;; 4. Case-insensitive or unique substring match
     (let [q (str/lower-case query-or-url)
           matches (filter (fn [[k _]] (str/includes? (str/lower-case k) q)) radio-station-list)]
       (when (= (count matches) 1)
         (let [[k v] (first matches)]
           {:title k
            :url v}))))))

(defn cleanup-after-playback! []
  (delete-file-if-exists! statusfile))

(defn stop-volume-increment! []
  (let [f (io/file pidfile-inc)]
    (if (.exists f)
      (let [pid-str (str/trim (slurp f))]
        (if (and (not (str/blank? pid-str)) (pid-running? pid-str))
          (do
            (sh/sh "kill" pid-str)
            (delete-file-if-exists! f)
            (println "Volume increment aborted."))
          (do
            (println (str "WARNING: No process found with PID " pid-str " to stop volume increment"))
            (delete-file-if-exists! f))))
      (println "Apparently, volume increment is not running, so no need to abort it."))))

(defn stop-playback! []
  (doseq [pidfile [pidfile-vlc pidfile-inc]]
    (let [f (io/file pidfile)]
      (if-not (.exists f)
        (println (str "WARNING: Did not find PID file " pidfile))
        (let [pid-str (str/trim (slurp f))]
          (if (and (not (str/blank? pid-str)) (pid-running? pid-str))
            (do
              (println (str "Killing process with PID " pid-str))
              (sh/sh "kill" pid-str)
              (delete-file-if-exists! f))
            (do
              (println (str "WARNING: No process found with PID " pid-str))
              (delete-file-if-exists! f)))))))
  (cleanup-after-playback!))

(defn run-volume-increment-loop [count freq amount]
  (try
    (dotimes [_ count]
      (Thread/sleep (* freq 1000))
      (set-vlc-volume! (str "+" amount)))
    (finally
      (delete-file-if-exists! pidfile-inc))))

(defn start-volume-increment-process []
  (let [self-path (get-self-path)
        bb-bin (System/getProperty "babashka.binary")
        cmd (cond
              bb-bin
              [bb-bin self-path "_inc_volume"
               (str volume-increment-count)
               (str volume-increment-frequency)
               (str volume-increment-amount)]

              (and (.exists (io/file self-path)) (.canExecute (io/file self-path)) (has-cmd? "bb"))
              [self-path "_inc_volume"
               (str volume-increment-count)
               (str volume-increment-frequency)
               (str volume-increment-amount)]

              :else
              [(str (System/getProperty "java.home") "/bin/java")
               "-cp" (System/getProperty "java.class.path")
               "clojure.main" self-path "_inc_volume"
               (str volume-increment-count)
               (str volume-increment-frequency)
               (str volume-increment-amount)])
        pb (ProcessBuilder. ^"[Ljava.lang.String;" (into-array String cmd))]
    (.redirectOutput pb ProcessBuilder$Redirect/DISCARD)
    (.redirectError pb ProcessBuilder$Redirect/DISCARD)
    (let [proc (.start pb)
          pid (.pid proc)]
      (spit pidfile-inc (str pid "\n"))
      (println (str "Volume increment PID: " pid))
      proc)))

(defn start-playback! [title audio-src opts]
  (when-not (test-audio-source? audio-src)
    (println (str "ERROR: " audio-src " does not look like an audio source."))
    (System/exit 2))

  (require-cmd! "vlc")
  (spit portfile (str vlc-rc-port "\n"))

  (let [output-args (if-not (has-cmd? "aplay")
                      (do
                        (println (str "WARNING: aplay command not found. Using default ALSA device, ignoring $ALSA_DEVICE (" alsa-device "). You may want to install the alsa-utils package."))
                        [])
                      (let [res (sh/sh "aplay" "-L")]
                        (if (and (zero? (:exit res))
                                 (str/includes? (:out res) alsa-device))
                          ["--aout=alsa" (str "--alsa-audio-device=" alsa-device)]
                          [])))
        vlc-args (concat
                  output-args
                  [(str "--gain=" vlc-gain)
                   "--volume-step=1"
                   "-I" "rc"
                   (str "--rc-host=" vlc-rc-host ":" vlc-rc-port)
                   audio-src])
        detach? (:detach opts)]

    (println (str "Now playing " title " (" audio-src ")..."))
    (spit statusfile (str "Station: " title "\nStream URL: " audio-src "\n"))
    (println (str "VLC_ARGS: " (str/join " " vlc-args)))

    (let [cmd (into ["vlc"] vlc-args)
          pb (ProcessBuilder. ^"[Ljava.lang.String;" (into-array String cmd))
          env (.environment pb)
          uid (try (str/trim (:out (sh/sh "id" "-u"))) (catch Exception _ "1000"))
          display (or (System/getenv "DISPLAY") ":0")
          dbus (or (System/getenv "DBUS_SESSION_BUS_ADDRESS") (str "unix:path=/run/user/" uid "/bus"))]
      (.put env "DISPLAY" display)
      (.put env "DBUS_SESSION_BUS_ADDRESS" dbus)

      (if detach?
        (do
          (.redirectOutput pb ProcessBuilder$Redirect/DISCARD)
          (.redirectError pb ProcessBuilder$Redirect/DISCARD))
        (do
          (.inheritIO pb)))

      (let [proc (.start pb)
            pid (.pid proc)]
        (spit pidfile-vlc (str pid "\n"))

        (if (:wake-up opts)
          (do
            (println "Volume will be incremented successively...")
            (wait-until-tcp-port-open vlc-rc-host vlc-rc-port)
            (set-vlc-volume! (str volume-increment-init))
            (start-volume-increment-process))
          (do
            (wait-until-tcp-port-open vlc-rc-host vlc-rc-port)
            (let [abs-volume (get-vlc-volume)]
              (set-vlc-volume! abs-volume)
              (println "Playing at constant volume."))))

        (if-not detach?
          (let [shutdown-hook (Thread. (fn []
                                         (cleanup-after-playback!)
                                         (try (.destroy proc) (catch Throwable _ nil))))]
            (.addShutdownHook (Runtime/getRuntime) shutdown-hook)
            (.waitFor proc)
            (cleanup-after-playback!)
            (System/exit 0))
          (System/exit 0))))))

(defn start-radio! [query-or-url opts]
  (let [match (find-station query-or-url)]
    (cond
      match
      (let [{:keys [title url]} match]
        (println "---------------------------------")
        (println (str "Radio started at " (.format (LocalDateTime/now) (DateTimeFormatter/ofPattern "yyyy-MM-dd HH:mm"))))
        (start-playback! title url opts))

      (:non-interactive opts)
      (do
        (println (str "ERROR: Station '" query-or-url "' not found"))
        (System/exit 1))

      :else
      (let [station (pick-station-interactively query-or-url)]
        (if (str/blank? station)
          (do
            (println "No station selected.")
            (System/exit 1))
          (let [url (get radio-station-list station)]
            (println "---------------------------------")
            (println (str "Radio started at " (.format (LocalDateTime/now) (DateTimeFormatter/ofPattern "yyyy-MM-dd HH:mm"))))
            (start-playback! station url opts)))))))

(defn cron-running? []
  (or (zero? (:exit (sh/sh "pgrep" "crond")))
      (zero? (:exit (sh/sh "pgrep" "cron")))))

(defn get-crontab-safe []
  (when (has-cmd? "crontab")
    (let [res (sh/sh "crontab" "-l")]
      (when (zero? (:exit res))
        (:out res)))))

(defn get-crontab-or-fail []
  (require-cmd! "crontab")
  (let [res (sh/sh "crontab" "-l")]
    (if (zero? (:exit res))
      (:out res)
      (do
        (println "ERROR: You don't have a crontab file yet. Create one with `crontab -e` (it can be empty).")
        (System/exit 1)))))

(defn write-crontab! [content]
  (spit tmp-crontab-file content)
  (let [res (sh/sh "crontab" tmp-crontab-file)]
    (when-not (zero? (:exit res))
      (println (str "ERROR updating crontab: " (:err res)))
      (System/exit 1))))

(defn append-once [content line]
  (let [lines (str/split-lines (or content ""))]
    (if (some #(= (str/trim %) (str/trim line)) lines)
      content
      (let [trimmed (str/trim-newline (or content ""))]
        (if (str/blank? trimmed)
          (str line "\n")
          (str trimmed "\n" line "\n"))))))

(defn echo-timer-status []
  (if-let [crontab (get-crontab-safe)]
    (let [lines (str/split-lines crontab)
          timer-line (some #(when (and (str/includes? % "stop")
                                       (str/includes? % timer-cron-line))
                              %)
                           lines)]
      (if timer-line
        (let [parts (str/split (str/trim timer-line) #"\s+")
              min (first parts)
              hour (second parts)]
          (println "Timer: enabled")
          (println (str "Timer set to: " hour ":" min)))
        (println "Timer: disabled")))
    (println "Timer: disabled")))

(defn echo-alarm-status []
  (if-let [crontab (get-crontab-safe)]
    (let [lines (str/split-lines crontab)
          alarm-lines (filter #(and (str/includes? % alarm-cron-line)
                                    (str/includes? % "start"))
                              lines)]
      (if (seq alarm-lines)
        (do
          (println "Alarm: enabled")
          (doseq [line alarm-lines]
            (let [parts (str/split (str/trim line) #"\s+")
                  minute (nth parts 0)
                  hour (nth parts 1)
                  dow (nth parts 4)
                  id (or (second (re-find (re-pattern (str alarm-cron-line " (\\d+)")) line)) "old")
                  station (cond
                            (re-find #"-w '([^']*)'" line)
                            (second (re-find #"-w '([^']*)'" line))

                            (re-find #"-r -w|-w -r" line)
                            "random"

                            :else "random")]
              (println (str "Alarm ID " id ": " hour ":" minute " (" dow ") Station: " station)))))
        (println "Alarm: disabled")))
    (println "Alarm: disabled")))

(defn print-status-msg! []
  (let [status-f (io/file statusfile)]
    (if (.exists status-f)
      (do
        (println "Status: on")
        (print (slurp status-f))
        (when-not (str/ends-with? (slurp status-f) "\n")
          (newline))
        (println (str "Volume: " (get-vlc-volume)))
        (if (.exists (io/file pidfile-inc))
          (println "Volume increment: on")
          (println "Volume increment: off"))
        (when (has-cmd? "crontab")
          (echo-timer-status)))
      (println "Status: off"))
    (when (has-cmd? "crontab")
      (echo-alarm-status))))

(defn set-sleep-timer! [duration-str]
  (let [duration (Long/parseLong duration-str)
        target-time (.plusMinutes (LocalTime/now) duration)
        hour (.format target-time (DateTimeFormatter/ofPattern "HH"))
        minute (.format target-time (DateTimeFormatter/ofPattern "mm"))
        stop-line (str minute " " hour " * * * $RADIO_CMD stop >>$RADIO_LOG 2>&1 # " timer-cron-line)
        crontab (get-crontab-or-fail)
        filtered (str/join "\n" (remove #(str/includes? % timer-cron-line) (str/split-lines crontab)))
        self-path (get-self-path)
        radio-cmd-line (str "RADIO_CMD=" self-path)
        radio-log-line (str "RADIO_LOG=" state-dir "/radio.log")
        updated (-> filtered
                    (append-once radio-cmd-line)
                    (append-once radio-log-line)
                    (append-once stop-line))]
    (write-crontab! updated)
    (println (str "Set sleep timer to " hour ":" minute "."))
    (when-not (cron-running?)
      (println "WARNING: Make sure your cron service is running!"))))

(defn disable-timer! []
  (when-let [crontab (get-crontab-safe)]
    (let [lines (str/split-lines crontab)
          filtered (str/join "\n" (remove #(str/includes? % timer-cron-line) lines))]
      (write-crontab! (str filtered "\n")))))

(defn enable-alarm! [alpha-hour alpha-minute duration day-of-week station]
  (let [start-time (LocalTime/of (Integer/parseInt alpha-hour) (Integer/parseInt alpha-minute))
        end-time (.plusMinutes start-time (Long/parseLong duration))
        omega-hour (.format end-time (DateTimeFormatter/ofPattern "HH"))
        omega-minute (.format end-time (DateTimeFormatter/ofPattern "mm"))
        crontab (get-crontab-or-fail)
        id-pattern (re-pattern (str alarm-cron-line " (\\d+)"))
        existing-ids (keep #(when-let [m (re-find id-pattern %)]
                              (Long/parseLong (second m)))
                           (str/split-lines crontab))
        new-id (if (seq existing-ids)
                 (inc (apply max existing-ids))
                 1)
        start-args (if (or (nil? station) (str/blank? station))
                     "-w -r"
                     (str "-w '" station "'"))
        alpha-line (str alpha-minute " " alpha-hour " * * " day-of-week " $RADIO_CMD start " start-args " >>$RADIO_LOG 2>&1 # " alarm-cron-line " " new-id)
        omega-line (str omega-minute " " omega-hour " * * " day-of-week " $RADIO_CMD stop        >>$RADIO_LOG 2>&1 # " alarm-cron-line " " new-id)
        self-path (get-self-path)
        radio-cmd-line (str "RADIO_CMD=" self-path)
        radio-log-line (str "RADIO_LOG=" state-dir "/radio.log")
        updated (-> crontab
                    (append-once radio-cmd-line)
                    (append-once radio-log-line)
                    (append-once alpha-line)
                    (append-once omega-line))]
    (write-crontab! updated)
    (println (str "Scheduled alarm ID " new-id " for " alpha-hour ":" alpha-minute " on day(s) " day-of-week "."))
    (when-not (cron-running?)
      (println "WARNING: Make sure your cron service is running!"))))

(defn disable-alarm! [id]
  (let [crontab (get-crontab-or-fail)
        pattern (if (and id (not (str/blank? id)))
                  (str alarm-cron-line " " id)
                  alarm-cron-line)
        lines (str/split-lines crontab)
        filtered (str/join "\n" (remove #(str/includes? % pattern) lines))]
    (write-crontab! (str filtered "\n"))
    (if (and id (not (str/blank? id)))
      (println (str "Removed scheduled alarm ID " id "."))
      (println "Removed all scheduled alarms."))))

(defn list-stations! []
  (doseq [station radio-station-order]
    (println station)))

(defn parse-and-run [args]
  (loop [remaining args
         opts {:non-interactive false
               :random false
               :wake-up false
               :detach false
               :query-or-url nil}]
    (if (empty? remaining)
      (if (playing?)
        (do
          (println "ERROR: Radio already playing.")
          (System/exit 1))
        (start-radio! (:query-or-url opts) opts))
      (let [[arg & more] remaining]
        (case arg
          ("-h" "--help" "help")
          (do (print-help-msg) (System/exit 0))

          ("-n" "--non-interactive")
          (recur more (assoc opts :non-interactive true))

          ("-r" "--random")
          (let [{:keys [title url]} (pick-random-station)]
            (recur more (assoc opts :non-interactive true
                                    :random true
                                    :query-or-url title
                                    :audio-src url)))

          ("-w" "--wake-up")
          (recur more (assoc opts :wake-up true))

          "list"
          (do (list-stations!) (System/exit 0))

          "status"
          (do (print-status-msg!) (System/exit 0))

          "start"
          (recur more (assoc opts :detach true))

          "stop"
          (do (stop-playback!) (disable-timer!) (System/exit 0))

          "nosleep"
          (do (disable-timer!) (println "Removed scheduled stop.") (System/exit 0))

          "sleep"
          (let [duration (first more)]
            (when-not (and duration (re-matches #"^[0-9]{1,3}$" duration))
              (println "ERROR: Duration required in minutes.")
              (System/exit 1))
            (if (playing?)
              (do (set-sleep-timer! duration) (System/exit 0))
              (do (println "ERROR: No radio playing.") (System/exit 1))))

          "volume"
          (let [vol-arg (first more)]
            (if (playing?)
              (if (or (nil? vol-arg) (str/starts-with? vol-arg "-") (str/starts-with? vol-arg "+") (re-matches #"^[0-9]+$" vol-arg))
                (if (nil? vol-arg)
                  (do (println (get-vlc-volume)) (System/exit 0))
                  (do (set-vlc-volume! vol-arg) (stop-volume-increment!) (System/exit 0)))
                (do (println (get-vlc-volume)) (System/exit 0)))
              (do (println "ERROR: No radio playing.") (System/exit 1))))

          "enable"
          (let [[hour min & rest-args] more]
            (if (and hour min (re-matches #"^[0-9]{1,2}$" hour) (re-matches #"^[0-9]{1,2}$" min))
              (let [duration (let [d (first rest-args)] (if (and d (re-matches #"^[0-9]{1,2}$" d)) d (str alarm-default-duration)))
                    dow (let [d (second rest-args)] (if (and d (not (str/blank? d))) d "*"))
                    _ (when-not (re-matches #"^(\*|[0-7,*-]+)$" dow)
                        (println "ERROR: Day of week must be '*' or consist of 0-7, comma, or dash.")
                        (System/exit 1))
                    station (nth rest-args 2 nil)]
                (enable-alarm! hour min duration dow station)
                (System/exit 0))
              (do
                (println "ERROR: Hour and minute required as separate arguments.")
                (System/exit 1))))

          "disable"
          (let [id (first more)]
            (disable-alarm! id)
            (System/exit 0))

          "_inc_volume"
          (let [[count-str freq-str amount-str] more
                cnt (if count-str (Integer/parseInt count-str) volume-increment-count)
                freq (if freq-str (Integer/parseInt freq-str) volume-increment-frequency)
                amt (if amount-str (Integer/parseInt amount-str) volume-increment-amount)]
            (run-volume-increment-loop cnt freq amt)
            (System/exit 0))

          ;; Catch-all for positional query or url
          (recur more (assoc opts :query-or-url arg)))))))

(defn -main [& args]
  (check-system!)
  (parse-and-run (vec args)))

;; Only execute -main when run directly as a script from CLI (not when loaded in a REPL)
(when (or (and *file* (= *file* (System/getProperty "babashka.file")))
          (and (not (System/getProperty "babashka.file"))
               (not (find-ns 'nrepl.core))
               (not (find-ns 'cider.nrepl))
               (not (find-ns 'conjure.main))
               (seq *command-line-args*)))
  (apply -main *command-line-args*))
