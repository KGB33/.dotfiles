(ns pi.factory-test
  (:require [pi.factory :as factory]
            ["node:test" :refer [test]]
            ["node:assert/strict" :as assert]
            ["node:fs/promises" :as fs]
            ["node:os" :refer [tmpdir]]
            ["node:path" :refer [join]]
            ["node:child_process" :refer [execFileSync]]))

(defn git [cwd & args]
  (.trim (execFileSync "git" (clj->js args) #js {:cwd cwd :encoding "utf8"})))

(defn ^:async fixture [run]
  (let [root (await (.mkdtemp fs (join (tmpdir) "pi-factory-test-")))
        repo (join root "project")
        workspace (join root "private")
        commands (atom {})
        tools (atom {})
        handlers (atom {})
        entries (atom [])
        notices (atom [])
        sent (atom nil)
        draft (atom nil)
        replacement (atom nil)
        fleet (atom #js {:version 1 :entries #js [] :totalActive 0 :omitted 0})
        snapshot (atom #js {:version 1 :runs #js [] :omitted #js {:runs 0 :children 0 :byteLimitExceeded false}})
        proof (atom #js {:version 1 :runId "child-1" :state "observed"})
        editor (atom identity)
        generation-ui (atom (fn [_loader]))
        model-result (atom #js {:stopReason "stop" :content #js [#js {:type "text" :text "* Approved intent\nUse the existing parser.\n* Implementation outline\nFinish parsing.\n* Current checkpoint\nInspect uncommitted edits before continuing.\n"}]})
        listeners (atom {})
        pi #js {:registerCommand (fn [name spec] (swap! commands assoc name (.-handler spec)))
                :registerTool (fn [spec] (swap! tools assoc (.-name spec) (.-execute spec)))
                :on (fn [event handler] (swap! handlers assoc event handler))
                :appendEntry (fn [kind data] (swap! entries conj #js {:type "custom" :customType kind :data data}))
                :sendUserMessage (fn [text options] (reset! sent [text options]))
                :exec (fn [command args options]
                        (try
                          (js/Promise.resolve #js {:code 0 :stdout (execFileSync command args #js {:cwd (.-cwd options) :encoding "utf8" :stdio "pipe"})})
                          (catch :default e
                            (js/Promise.resolve #js {:code 1 :stdout "" :stderr (.-message e)}))))
                :events #js {:on (fn [event handler]
                                   (swap! listeners assoc event handler)
                                   (fn [] (swap! listeners dissoc event)))
                             :emit (fn [event request]
                                     (if (= event "subagents:rpc:v1:request")
                                       (when-let [reply (get @listeners (str "subagents:rpc:v1:reply:" (.-requestId request)))]
                                         (reply #js {:version 1 :requestId (.-requestId request) :success true
                                                     :data #js {:fleet @fleet :asyncSnapshot @snapshot
                                                                :details #js {:lifecycleStatus #js {:processTerminal @proof}}}}))
                                       (when-let [listener (get @listeners event)] (listener request))))}}
        ctx #js {:mode "tui" :hasUI true :cwd repo
                 :isIdle (fn [] true)
                 :model #js {:provider "test" :id "fixture"}
                 :sessionManager #js {:getSessionId (fn [] "parent-session")
                                      :getEntries (fn [] (clj->js @entries))
                                      :getBranch (fn [] (clj->js @entries))
                                      :buildContextEntries (fn [] #js [])
                                      :getSessionFile (fn [] "/sessions/old.jsonl")}
                 :modelRegistry #js {:complete (fn [_model _input _options] (js/Promise.resolve @model-result))}
                 :ui #js {:custom (fn [factory]
                                    (js/Promise.
                                     (fn [done _reject]
                                       (@generation-ui (factory #js {} #js {} #js {} done)))))
                          :notify (fn [message _level] (swap! notices conj message))
                          :editor (fn [_title text] (reset! draft text) (js/Promise.resolve (@editor text)))}
                 :newSession (fn [options]
                               (let [new-entries (atom [])
                                     new-ctx #js {:ui #js {:setEditorText (fn [text] (reset! replacement {:entries @new-entries :text text}))
                                                          :notify (fn [_message _level])}}]
                                 (when-let [setup (.-setup options)]
                                   (setup #js {:appendCustomEntry (fn [kind data] (swap! new-entries conj [kind data]))}))
                                 ((.-withSession options) new-ctx)
                                 (js/Promise.resolve #js {:cancelled false})))}]
    (try
      (await (.mkdir fs repo))
      (git repo "init" "-q")
      (git repo "-c" "user.name=Test" "-c" "user.email=test@example.test" "commit" "--allow-empty" "-qm" "initial")
      (factory/register! pi workspace)
      (when-let [start (get @handlers "session_start")] (start #js {:reason "startup"} ctx))
      (await (run {:root root :repo repo :workspace workspace :commands commands :entries entries
                   :notices notices :sent sent :draft draft :replacement replacement :fleet fleet
                   :editor editor :model-result model-result :pi pi :ctx ctx :snapshot snapshot :proof proof :generation-ui generation-ui :handlers handlers :tools tools}))
      (finally (await (.rm fs root #js {:recursive true :force true}))))))

(defn ^:async select! [{:keys [tools ctx]} ticket]
  (await ((get @tools "factory_plan") "select-plan" #js {:ticket ticket} nil nil ctx)))

(defn ^:async open! [{:keys [commands ctx entries] :as f}]
  (.equal assert (fn? (get @commands "factory")) true "registers /factory")
  (await ((get @commands "factory") "ENG-42" ctx))
  (await (select! f "ENG-42"))
  (.-path (.-data (last @entries))))

(test "factory accepts bare, single-word, and multiline prompts without choosing a ticket"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [commands ctx entries sent notices]}]
                                  (doseq [prompt ["" "ENG-42" "\n\nFix the parser.\nKeep /paths and punctuation!\n"]]
                                    (reset! sent nil)
                                    (await ((get @commands "factory") prompt ctx))
                                    (.deepEqual assert @notices [])
                                    (.ok assert @sent "starts the factory discussion without a slug")
                                    (.match assert (first @sent) #"^/skill:software-factory ")
                                    (.match assert (first @sent) #"Factory directory:")
                                    (.match assert (first @sent) #"factory_plan")
                                    (when (not= "" prompt)
                                      (.ok assert (.endsWith (first @sent) prompt) "preserves the complete prompt"))
                                    (.equal assert (count @entries) 0 "the agent selects the ticket, not the command")))))))

(test "newline-first factory input expands the skill in the same turn and preserves the prompt"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [handlers ctx sent entries]}]
                                  (.ok assert (get @handlers "input") "handles newline-separated slash commands")
                                  (let [prompt "\nA prompt with multiple words.\nAnd another line."
                                        result (await ((get @handlers "input") #js {:text (str "/factory\n" prompt) :source "interactive"} ctx))]
                                    (.equal assert (.-action result) "transform")
                                    (.match assert (.-text result) #"^/skill:software-factory ")
                                    (.ok assert (.endsWith (.-text result) prompt))
                                    (.equal assert @sent nil "transforms the original turn rather than sending a second one")
                                    (.equal assert (count @entries) 0)))))))

(test "bare factory includes the active plan as context without changing it"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [commands ctx sent entries] :as f}]
                                  (let [path (await (open! f))]
                                    (await ((get @commands "factory") "" ctx))
                                    (.ok assert (.includes (first @sent) path))
                                    (.equal assert (count @entries) 1)))))))

(test "non-Git directories have stable private plans and support corrected handoffs"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [root commands ctx sent notices entries replacement] :as f}]
                                  (let [directory (join root "scratch")
                                        alias (join root "scratch-alias")
                                        input (atom nil)]
                                    (await (.mkdir fs directory))
                                    (await (.symlink fs directory alias))
                                    (set! (.-cwd ctx) directory)
                                    (await ((get @commands "factory") "small-tool" ctx))
                                    (.deepEqual assert @notices [])
                                    (.ok assert @sent)
                                    (await (select! f "small-tool"))
                                    (let [path (.-path (.-data (last @entries)))]
                                      (.match assert path #"/scratch-[a-f0-9]+/small-tool/plan.norg$")
                                      (set! (.-cwd ctx) alias)
                                      (await (select! f "small-tool"))
                                      (.equal assert (.-path (.-data (last @entries))) path)
                                      (set! (.-complete (.-modelRegistry ctx))
                                            (fn [_model request _options]
                                              (reset! input (.-text (aget (.-content (aget (.-messages request) 0)) 0)))
                                              (js/Promise.resolve #js {:stopReason "stop" :content #js [#js {:type "text" :text "* Approved intent\nDraft\n* Implementation outline\nInspect\n* Current checkpoint\nNot verified"}]})))
                                      (await ((get @commands "dumbass") "Keep it smaller" ctx))
                                      (.deepEqual assert @notices [])
                                      (.ok assert @replacement "non-Git work can restart safely")
                                      (.match assert @input #"Git evidence unavailable")
                                      (await (.rejects assert (.stat fs (join directory ".git")))))))))))

(test "repository inspection errors other than a missing repository still fail"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [pi commands ctx sent notices workspace]}]
                                  (set! (.-exec pi) (fn [_command _args _options]
                                                     (js/Promise.resolve #js {:code 128 :stdout "" :stderr "fatal: permission denied"})))
                                  (await ((get @commands "factory") "Fix permissions" ctx))
                                  (.equal assert @sent nil)
                                  (.match assert (first @notices) #"permission denied")
                                  (await (.rejects assert (.stat fs workspace))))))))

(test "creates a private external Neorg plan and resumes without overwriting it"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [workspace sent] :as f}]
                                  (let [path (await (open! f))
                                        body (await (.readFile fs path "utf8"))]
                                    (.ok assert (.startsWith path (str workspace "/")))
                                    (.ok assert (.endsWith path "/ENG-42/plan.norg"))
                                    (.match assert body #"\* Approved intent")
                                    (.match assert body #"Not yet approved")
                                    (.equal assert (bit-and (.-mode (await (.stat fs path))) 511) 384)
                                    (.match assert (first @sent) #"^/skill:software-factory")
                                    (await (.writeFile fs path "Human-edited plan"))
                                    (await (open! f))
                                    (.equal assert (await (.readFile fs path "utf8")) "Human-edited plan")))))))

(test "rejects unsafe agent-selected ticket paths without creating notes"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [workspace] :as f}]
                                  (doseq [ticket ["../../escape" "" "." "has/slash" (apply str (repeat 81 "a"))]]
                                    (await (.rejects assert (select! f ticket) #"slug")))
                                  (await (.rejects assert (.stat fs workspace))))))))

(test "linked worktrees share the same ticket plan"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [root repo ctx] :as f}]
                                  (let [path (await (open! f))
                                        worktree (join root "other-checkout")]
                                    (git repo "worktree" "add" "-qb" "other" worktree)
                                    (set! (.-cwd ctx) worktree)
                                    (.equal assert (await (open! f)) path)))))))

(test "busy parent and active or unknown child status cannot reset or modify the plan"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [commands ctx fleet replacement notices] :as f}]
                                  (let [path (await (open! f))
                                        before (await (.readFile fs path "utf8"))]
                                    (set! (.-isIdle ctx) (fn [] false))
                                    (await ((get @commands "dumbass") "Use the parser" ctx))
                                    (set! (.-isIdle ctx) (fn [] true))
                                    (reset! fleet #js {:version 1 :entries #js [] :totalActive 1 :omitted 1})
                                    (await ((get @commands "dumbass") "Use the parser" ctx))
                                    (reset! fleet nil)
                                    (await ((get @commands "dumbass") "Use the parser" ctx))
                                    (.equal assert @replacement nil)
                                    (.equal assert (await (.readFile fs path "utf8")) before)
                                    (.ok assert (>= (count @notices) 3))))))))

(test "cancelling a pending model request preserves plan and session without opening review"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [commands ctx generation-ui draft replacement] :as f}]
                                  (let [path (await (open! f))
                                        before (await (.readFile fs path "utf8"))
                                        signal (atom nil)]
                                    (set! (.-complete (.-modelRegistry ctx))
                                          (fn [_model _input options]
                                            (reset! signal (.-signal options))
                                            (if @signal
                                              (js/Promise. (fn [done _reject]
                                                             (.addEventListener @signal "abort"
                                                                                (fn [] (done #js {:stopReason "aborted" :content #js []})))))
                                              (js/Promise.resolve #js {:stopReason "error" :content #js []}))))
                                    (reset! generation-ui (fn [loader]
                                                            (.abort (.-controller loader))
                                                            ((.-onAbort loader))))
                                    (await ((get @commands "dumbass") "Use the parser" ctx))
                                    (.ok assert (some-> @signal .-aborted) "generation receives a real cancellation signal")
                                    (.equal assert @draft nil "cancelled generation never opens the review editor")
                                    (.equal assert @replacement nil)
                                    (.equal assert (await (.readFile fs path "utf8")) before)))))))

(test "editor cancellation and failed generation preserve the plan and session"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [commands ctx editor model-result replacement] :as f}]
                                  (let [path (await (open! f))
                                        before (await (.readFile fs path "utf8"))]
                                    (reset! editor (fn [_] js/undefined))
                                    (await ((get @commands "dumbass") "Use the parser" ctx))
                                    (reset! editor identity)
                                    (reset! model-result #js {:stopReason "error" :errorMessage "provider unavailable" :content #js []})
                                    (await ((get @commands "dumbass") "Use the parser" ctx))
                                    (.equal assert @replacement nil)
                                    (.equal assert (await (.readFile fs path "utf8")) before)))))))

(test "reviewed correction persists and starts a fresh draft without old conversation"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [commands ctx entries editor replacement repo draft] :as f}]
                                  (let [path (await (open! f))
                                        correction "Stop adding a framework.\nUse the existing parser directly."
                                        source (join repo "parser.txt")]
                                    (await (.writeFile fs source "preserve this uncommitted work"))
                                    (swap! entries conj #js {:type "message" :message #js {:role "assistant" :content "OLD REJECTED REASONING"}})
                                    (reset! editor (fn [text] (str text "\nHuman-approved amendment.\n")))
                                    (await ((get @commands "dumbass") correction ctx))
                                    (.ok assert @replacement "creates a replacement session after reviewing the correction")
                                    (let [saved (await (.readFile fs path "utf8"))
                                          kickoff (:text @replacement)]
                                      (.ok assert (.includes @draft correction))
                                      (.ok assert (.includes saved "Human-approved amendment."))
                                      (.ok assert (.includes kickoff correction))
                                      (.ok assert (.includes kickoff path))
                                      (.equal assert (.includes kickoff "OLD REJECTED REASONING") false)
                                      (.equal assert (count (:entries @replacement)) 1)
                                      (.equal assert (await (.readFile fs source "utf8")) "preserve this uncommitted work"))))))))

(test "a child starting during review prevents saving or switching"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [commands ctx fleet editor replacement] :as f}]
                                  (let [path (await (open! f))
                                        before (await (.readFile fs path "utf8"))]
                                    (reset! editor (fn [text]
                                                     (reset! fleet #js {:version 1 :entries #js [] :totalActive 1 :omitted 0})
                                                     text))
                                    (await ((get @commands "dumbass") "Use the parser" ctx))
                                    (.equal assert @replacement nil)
                                    (.equal assert (await (.readFile fs path "utf8")) before)))))))

(test "reload, resume, fork, and existing startup history refuse reset even with an empty fleet"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [commands ctx handlers replacement notices] :as f}]
                                  (let [path (await (open! f))
                                        before (await (.readFile fs path "utf8"))]
                                    (doseq [reason ["reload" "resume" "fork" "startup"]]
                                      (when-let [start (get @handlers "session_start")] (start #js {:reason reason} ctx))
                                      (await ((get @commands "dumbass") "Use the parser" ctx))
                                      (.equal assert @replacement nil (str "must not switch after " reason))
                                      (.equal assert (await (.readFile fs path "utf8")) before))
                                    (.ok assert (.includes (.join (clj->js @notices) "\n") "/new"))
                                    (when-let [start (get @handlers "session_start")] (start #js {:reason "new"} ctx))
                                    (await ((get @commands "dumbass") "Use the parser" ctx))
                                    (.ok assert @replacement "new session may use the existing external plan")))))))

(test "zero fleet does not permit reset with unresolved process proof or truncated status"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [commands ctx snapshot proof replacement] :as f}]
                                  (let [path (await (open! f))
                                        before (await (.readFile fs path "utf8"))]
                                    (reset! snapshot #js {:version 1 :runs #js [#js {:id "child-1" :state "paused"}]
                                                         :omitted #js {:runs 0 :children 0 :byteLimitExceeded false}})
                                    (reset! proof #js {:version 1 :runId "child-1" :state "unknown"})
                                    (await ((get @commands "dumbass") "Use the parser" ctx))
                                    (.equal assert @replacement nil "zero display count is not process-exit evidence")
                                    (.equal assert (await (.readFile fs path "utf8")) before)
                                    (reset! snapshot #js {:version 1 :runs #js [] :omitted #js {:runs 1 :children 0 :byteLimitExceeded false}})
                                    (await ((get @commands "dumbass") "Use the parser" ctx))
                                    (.equal assert @replacement nil "truncated status is not complete evidence")))))))

(test "a child seen during this session remains guarded after it leaves the display snapshot"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [commands ctx pi proof replacement] :as f}]
                                  (let [path (await (open! f))
                                        before (await (.readFile fs path "utf8"))]
                                    (.emit (.-events pi) "subagent:async-started" #js {:id "child-1" :sessionId "parent-session"})
                                    (reset! proof #js {:version 1 :runId "child-1" :state "unknown"})
                                    (await ((get @commands "dumbass") "Use the parser" ctx))
                                    (.equal assert @replacement nil "forgotten display entries do not erase the session guard")
                                    (.equal assert (await (.readFile fs path "utf8")) before)))))))

(test "observed child termination permits a corrected handoff"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [commands ctx snapshot replacement] :as f}]
                                  (await (open! f))
                                  (reset! snapshot #js {:version 1 :runs #js [#js {:id "child-1" :state "complete"}]
                                                       :omitted #js {:runs 0 :children 0 :byteLimitExceeded false}})
                                  (await ((get @commands "dumbass") "Use the parser" ctx))
                                  (.ok assert @replacement))))))

(test "concurrent human changes to a plan are not overwritten by the handoff"
      ^:async (fn []
                (await (fixture
                        ^:async (fn [{:keys [commands ctx editor replacement] :as f}]
                                  (let [path (await (open! f))]
                                    (reset! editor ^:async (fn [text]
                                                            (await (.writeFile fs path "A newer human plan"))
                                                            text))
                                    (await ((get @commands "dumbass") "Use the parser" ctx))
                                    (.equal assert @replacement nil)
                                    (.equal assert (await (.readFile fs path "utf8")) "A newer human plan")))))))
