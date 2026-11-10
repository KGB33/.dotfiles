(ns pi.factory
  (:require [clojure.string :as str]
            ["node:crypto" :refer [createHash randomUUID]]
            ["node:fs/promises" :as fs]
            ["node:os" :refer [homedir]]
            ["node:path" :refer [basename dirname join resolve]]
            ["@earendil-works/pi-coding-agent" :refer [BorderedLoader withFileMutationQueue]]))

(def plan-entry "factory-plan")

(defn ^:async git! [pi ctx & args]
  (let [result (await (.exec pi "git" (clj->js args) #js {:cwd (.-cwd ctx)}))]
    (when-not (= 0 (.-code result))
      (throw (js/Error. (str "Cannot inspect repository: " (.-stderr result)))))
    (str/trim (.-stdout result))))

(defn ^:async git-common-directory [pi ctx]
  (let [result (await (.exec pi "git" #js ["rev-parse" "--path-format=absolute" "--git-common-dir"] #js {:cwd (.-cwd ctx)}))]
    (cond
      (= 0 (.-code result)) (await (.realpath fs (str/trim (.-stdout result))))
      (str/includes? (or (.-stderr result) "") "not a git repository") nil
      :else (throw (js/Error. (str "Cannot inspect repository: " (.-stderr result)))))))

(defn ^:async repository-directory [pi ctx workspace]
  (let [common (await (git-common-directory pi ctx))
        identity (or common (await (.realpath fs (.-cwd ctx))))
        digest (.slice (.digest (.update (createHash "sha256") identity) "hex") 0 12)]
    (join workspace (str (basename (if common (dirname common) identity)) "-" digest))))

(defn plan-in-directory? [path directory]
  (and path (.startsWith (resolve path) (str directory "/")) (= "plan.norg" (basename path))))

(defn active-plan [ctx]
  (some->> (.getBranch (.-sessionManager ctx))
           (filter #(and (= "custom" (.-type %)) (= plan-entry (.-customType %))))
           last
           .-data
           .-path))

(defn require-idle! [ctx]
  (when-not (and (= "tui" (.-mode ctx)) (.isIdle ctx))
    (throw (js/Error. "Use this command in an idle interactive session. Press Escape to stop the parent, let its current tool settle, then retry."))))

(defn ^:async subagent-status! [pi params]
  (let [id (randomUUID)
        event (str "subagents:rpc:v1:reply:" id)
        reply (await
               (js/Promise.
                (fn [success failure]
                  (let [unsubscribe (atom nil)
                        timer (js/setTimeout
                               (fn []
                                 (when @unsubscribe (@unsubscribe))
                                 (failure (js/Error. "Cannot verify subagent status. Reload pi-subagents and retry; no session was switched.")))
                               2000)]
                    (reset! unsubscribe
                            (.on (.-events pi) event
                                 (fn [response]
                                   (when (and (= 1 (.-version response)) (= id (.-requestId response)))
                                     (js/clearTimeout timer)
                                     (when @unsubscribe (@unsubscribe))
                                     (success response)))))
                    (.emit (.-events pi) "subagents:rpc:v1:request"
                           #js {:version 1 :requestId id :method "status" :params params})))))]
    (when-not (true? (.-success reply))
      (throw (js/Error. "Cannot verify subagent status; no session was switched.")))
    (.-data reply)))

(defn ^:async require-no-children! [pi tracking]
  (let [status (await (subagent-status! pi #js {}))
        fleet (.-fleet status)
        total (some-> fleet .-totalActive)
        snapshot (.-asyncSnapshot status)
        omitted (some-> snapshot .-omitted)]
    (when-not (and (= 1 (some-> fleet .-version)) (js/Number.isInteger total) (>= total 0)
                   (= 1 (some-> snapshot .-version)) (js/Array.isArray (some-> snapshot .-runs))
                   (= 0 (some-> omitted .-runs)) (= 0 (some-> omitted .-children))
                   (false? (some-> omitted .-byteLimitExceeded)))
      (throw (js/Error. "Subagent status is unavailable or truncated; cannot safely switch sessions.")))
    (when (pos? total)
      (throw (js/Error. "Subagents are still active. Checkpoint/stop them with the parent or /subagents-stop, verify they have finished, then retry. This command did not alter code.")))
    (doseq [id (distinct (concat (:runs @tracking) (map #(.-id %) (.-runs snapshot))))]
      (let [details (.-details (await (subagent-status! pi #js {:id id})))
            proof (or (some-> details .-workflowTerminalProof) (some-> details .-lifecycleStatus .-processTerminal))]
        (when-not (and (= 1 (some-> proof .-version)) (= id (some-> proof .-runId))
                       (contains? #{"observed" "not-started"} (some-> proof .-state)))
          (throw (js/Error. (str "Child termination is unresolved for " id "; checkpoint/stop it and verify process exit before retrying."))))))))

(defn initial-plan [ticket ctx]
  (str "@document.meta\ntitle: " ticket "\n@end\n\n"
       "* Approved intent\nNot yet approved. Discuss the goal, acceptance examples, non-goals, and decisions with Kelton.\n\n"
       "* Implementation outline\nDescribe the whole ticket as behavioral outcomes with code anchors, verification commands, and uncertainties.\n\n"
       "* Current checkpoint\nCheckout: " (.-cwd ctx) "\n"
       "No work or verification recorded. Next action: inspect the ticket and relevant code, then discuss.\n"))

(defn kickoff [path]
  (str "/skill:software-factory External ticket plan: " path
       "\nRead the plan and reconcile its checkpoint with this checkout before acting. "
       "An unapproved draft requires discussion and approval; an approved plan authorizes continuing through its remaining outcomes."))

(defn ^:async select-plan! [pi ctx workspace ticket]
  (when-not (and (string? ticket) (re-matches #"[A-Za-z0-9][A-Za-z0-9_-]{0,79}" ticket))
    (throw (js/Error. "Choose a plan slug of at most 80 letters, digits, hyphens, or underscores, starting with a letter or digit.")))
  (let [directory (join (await (repository-directory pi ctx workspace)) ticket)
        path (join directory "plan.norg")]
    (await (withFileMutationQueue
            path
            ^:async (fn []
                      (await (.mkdir fs directory #js {:recursive true :mode 448}))
                      (try
                        (await (.writeFile fs path (initial-plan ticket ctx) #js {:flag "wx" :mode 384}))
                        (catch :default error
                          (when-not (= "EEXIST" (.-code error)) (throw error)))))))
    (.appendEntry pi plan-entry #js {:path path})
    path))

(defn ^:async factory-message [pi ctx workspace prompt]
  (require-idle! ctx)
  (let [directory (await (repository-directory pi ctx workspace))
        path (active-plan ctx)]
    (await (.mkdir fs directory #js {:recursive true :mode 448}))
    (str "/skill:software-factory Factory directory: " directory "\n"
         (when (plan-in-directory? path directory) (str "Active plan: " path "\n"))
         "Find a matching ticket here or choose a new slug, then use factory_plan to select it. "
         "With no request or clear continuation, ask what Kelton wants to work on."
         (when-not (str/blank? prompt) (str "\n\nUser request:\n" prompt)))))

(defn transcript [ctx]
  (->> (.buildContextEntries (.-sessionManager ctx))
       (keep (fn [entry]
               (cond
                 (= "compaction" (.-type entry)) (.-summary entry)
                 (= "message" (.-type entry))
                 (let [message (.-message entry)
                       content (.-content message)
                       text (if (string? content)
                              content
                              (->> content (filter #(= "text" (.-type %))) (map #(.-text %)) (str/join "\n")))]
                   (str (.-role message) ": " text)))))
       (str/join "\n\n")
       (#(.slice % -48000))))

(def summary-instructions
  (str "Return only a concise complete Neorg ticket plan, without Markdown fences. "
       "Keep the three sections: Approved intent, Implementation outline, Current checkpoint. "
       "Preserve the overall goal, acceptance examples, non-goals, remaining outcomes and code anchors. "
       "The human correction overrides prior agent assumptions; identify the rejected approach and replacement. "
       "Do not invent approvals, completed work, or passing tests. Distinguish observed evidence from prior claims. "
       "Carry forward relevant verification commands/results and mark stale evidence unverified. "
       "The next session must inspect preserved edits before proceeding. No tool use or implementation."))

(defn ^:async corrected-plan [ctx original correction snapshot]
  (when-not (.-model ctx) (throw (js/Error. "Select a model before generating the corrected handoff.")))
  (let [input #js {:systemPrompt summary-instructions
                   :messages #js [#js {:role "user" :timestamp (.now js/Date)
                                       :content #js [#js {:type "text"
                                                         :text (str "Current plan:\n" original
                                                                    "\n\nConversation excerpt (claims, not verified state):\n" (transcript ctx)
                                                                    "\n\nCurrent checkout evidence:\n" snapshot
                                                                    "\n\nHuman correction:\n" correction)}]}]}
        response (await
                  (.custom (.-ui ctx)
                           (fn [tui theme _keys done]
                             (let [loader (BorderedLoader. tui theme "Generating corrected plan…")
                                   settled (atom false)
                                   finish (fn [value]
                                            (when (compare-and-set! settled false true) (done value)))]
                               (set! (.-onAbort loader) (fn [] (finish nil)))
                               (-> (.complete (.-modelRegistry ctx) (.-model ctx) input
                                              #js {:maxTokens 4096 :signal (.-signal loader)})
                                   (.then finish)
                                   (.catch (fn [error]
                                             (when-not @settled (.notify (.-ui ctx) (.-message error) "error"))
                                             (finish nil))))
                               loader))))]
    (when response
      (let [text (->> (.-content response) (filter #(= "text" (.-type %))) (map #(.-text %)) (str/join "\n"))]
        (when-not (and (= "stop" (.-stopReason response)) (not (str/blank? text)))
          (throw (js/Error. (str "Handoff generation failed: " (or (.-errorMessage response) (.-stopReason response))))))
        (str text "\n\n* Latest correction (verbatim)\n" correction "\n")))))

(defn ^:async save-reviewed! [path original reviewed]
  (let [temp (str path "." (randomUUID) ".tmp")]
    (try
      (await (.writeFile fs temp reviewed #js {:flag "wx" :mode 384}))
      (when-not (= original (await (.readFile fs path "utf8")))
        (throw (js/Error. "The ticket plan changed during review. Rerun /dumbass against the newer plan; nothing was overwritten.")))
      (await (.rename fs temp path))
      (finally (await (.rm fs temp #js {:force true}))))))

(defn ^:async checkout-evidence [pi ctx]
  (str (.-cwd ctx) "\n"
       (if (await (git-common-directory pi ctx))
         (str (await (git! pi ctx "status" "--short" "--branch")) "\n"
              (await (git! pi ctx "rev-parse" "HEAD")) "\n"
              (await (git! pi ctx "diff" "--stat" "HEAD")))
         "Git evidence unavailable: current directory is not a Git repository. Inspect files directly; edits are unverified.")))

(defn ^:async reset-session! [pi ctx workspace correction tracking]
  (require-idle! ctx)
  (when (str/blank? correction) (throw (js/Error. "Usage: /dumbass <what was wrong and what should replace it>")))
  (let [path (active-plan ctx)]
    (when-not path (throw (js/Error. "Use /factory and let the agent select a plan before using /dumbass.")))
    (let [directory (await (repository-directory pi ctx workspace))]
      (when-not (plan-in-directory? path directory)
        (throw (js/Error. "The active ticket belongs to a different project. Use /factory in this directory to select a plan first."))))
    (await (require-no-children! pi tracking))
    (let [original (await (.readFile fs path "utf8"))
          snapshot (await (checkout-evidence pi ctx))
          generated (await (corrected-plan ctx original correction snapshot))
          reviewed (when generated (await (.editor (.-ui ctx) "Review corrected plan — cancel to keep this session" generated)))]
      (when (and (string? reviewed) (not (str/blank? reviewed)))
        (require-idle! ctx)
        (await (require-no-children! pi tracking))
        (await (save-reviewed! path original reviewed))
        (let [parent (.getSessionFile (.-sessionManager ctx))
              prompt (str (kickoff path)
                          "\n\nHuman correction (verbatim; supersedes rejected reasoning):\n" correction
                          "\n\nThe corrected plan was reviewed. Inspect the actual worktree before resuming. "
                          "Do not replay the old conversation or revert edits automatically.")
              result (await (.newSession ctx
                                         #js {:parentSession parent
                                              :setup (fn [manager] (.appendCustomEntry manager plan-entry #js {:path path}))
                                              :withSession (fn [replacement]
                                                             (.setEditorText (.-ui replacement) prompt)
                                                             (.notify (.-ui replacement) "Corrected handoff ready. Submit to resume." "info"))}))]
          (when (.-cancelled result)
            (.notify (.-ui ctx) "Corrected plan saved, but session switching was cancelled. This session is unchanged." "warning")))))))

(defn register! [pi workspace]
  (let [tracking (atom {:allowed false :session-id nil :runs #{}})
        unsubscribe (.on (.-events pi) "subagent:async-started"
                         (fn [event]
                           (when (= (:session-id @tracking) (.-sessionId event))
                             (if (not-empty (.-id event))
                               (swap! tracking update :runs conj (.-id event))
                               (swap! tracking assoc :allowed false)))))]
    (.on pi "session_start"
         (fn [event ctx]
           (reset! tracking {:allowed (or (= "new" (.-reason event))
                                         (and (= "startup" (.-reason event))
                                              (empty? (.getEntries (.-sessionManager ctx)))))
                             :session-id (.getSessionId (.-sessionManager ctx)) :runs #{}})))
    (.on pi "session_shutdown" (fn [_event _ctx] (unsubscribe)))
    (.registerTool pi
                   #js {:name "factory_plan"
                        :label "Factory plan"
                        :description "Select an existing factory ticket or create a new draft using an agent-chosen slug. Use only for /factory work. Returns its private plan path; does not approve or overwrite it."
                        :executionMode "sequential"
                        :parameters #js {:type "object" :properties #js {:ticket #js {:type "string" :description "Existing ticket name or a short descriptive slug for new work"}}
                                         :required #js ["ticket"] :additionalProperties false}
                        :execute ^:async (fn [_id params _signal _on-update ctx]
                                           (let [path (await (select-plan! pi ctx workspace (.-ticket params)))]
                                             #js {:content #js [#js {:type "text" :text (str "Selected plan: " path "\nRead it before discussing or implementing; a new draft is not approved.")}]
                                                  :details #js {:path path}}))})
    (.on pi "input"
         ^:async (fn [event ctx]
                   (when-let [prefix (re-find #"^/factory(?:\r?\n|\t)" (.-text event))]
                     (try
                       #js {:action "transform"
                            :text (await (factory-message pi ctx workspace (.slice (.-text event) (count prefix))))
                            :images (.-images event)}
                       (catch :default error
                         (.notify (.-ui ctx) (.-message error) "error")
                         #js {:action "handled"})))))
    (doseq [[command description handler]
            [["factory" "Discuss or resume a private plan: /factory [prompt] (multiline supported)"
              ^:async (fn [args ctx]
                        (.sendUserMessage pi (await (factory-message pi ctx workspace args)) #js {:expandPromptTemplates true}))]
             ["dumbass" "Review a corrected plan and restart with fresh context"
              (fn [args ctx]
                (when-not (:allowed @tracking)
                  (throw (js/Error. "/dumbass cannot prove child safety after reload/resume or existing history. Checkpoint/stop workers, use /new, then /factory with your ticket or prompt. No files or session were changed.")))
                (reset-session! pi ctx workspace args tracking))]]]
      (.registerCommand pi command
                        #js {:description description
                             :handler ^:async (fn [args ctx]
                                               (try (await (handler args ctx))
                                                    (catch :default error
                                                      (.notify (.-ui ctx) (.-message error) "error"))))}))))

(defn default [pi]
  (register! pi (join (homedir) ".pi" "factory")))
