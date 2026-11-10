---
name: software-factory
description: Restartable ticket work with private Neorg plans. Use when Kelton invokes /factory to discuss, implement, or resume a ticket; not for ordinary coding requests.
disable-model-invocation: true
---

# Software factory

Keep the plan durable and execution sessions disposable. `/factory` accepts an optional
free-form prompt, on the same line or on following lines. All supplied text is the
request, not a required ticket identifier.

## Select a plan

The command supplies a private factory directory scoped to this project. Inspect its
existing ticket folders and read likely matches. Reuse a plan when the request clearly
identifies it; otherwise choose a short descriptive slug and create a draft. Call
`factory_plan` with the chosen ticket/slug to create or select it and persist the active
plan for `/dumbass`. Read the returned `plan.norg` before proceeding. Ask Kelton only
when the intended ticket is ambiguous, not to supply an arbitrary name.

With no prompt, use the active plan as continuation context. If there is no clear goal
or continuation, ask what Kelton wants to work on before creating a plan. An explicit
external plan path (such as a corrected handoff) is already selected; read it directly.

Git is optional. Outside a repository, work in the current directory and inspect files
directly. Record Git evidence as unavailable, not clean or verified; do not initialize
Git unless asked. Plans stay private under the supplied factory directory.

## Discuss and approve

Inspect relevant code before asking questions it could answer. Ask up to three
consequential questions per round, offering recommendations without assuming consent.

Fill the existing Neorg document's three sections:

- **Approved intent:** goal, independent acceptance examples, non-goals, human decisions,
  approval evidence, and rejected approaches that must not recur.
- **Implementation outline:** the whole ticket's ordered behavioral outcomes, likely
  code boundaries, verification commands, and uncertainties. No dependency graph.
- **Current checkpoint:** working directory, branch/base or HEAD when available,
  preserved edits, completed outcomes, command/results and their revision or file state,
  remaining work, next action.

Present the actual plan for approval before product edits. Record approval only from
Kelton. Approval authorizes serial execution through all planned outcomes.

## Execute and resume

Reconcile the checkpoint with code and the current diff. Refresh stale filenames or
evidence without making document freshness a gate. Ask when human intent conflicts
or a scope/design decision is unapproved; do not invent a ruling.

Use one implementation owner at a time. Delegate clear tasks using fresh workers;
keep tightly coupled work together. Parallelize only independent read-only questions.
No nested delegation or mandatory agent panels.

Each handoff contains the plan path, assigned outcome, code anchors, edit boundary,
acceptance examples, verification commands, and stop conditions. Workers return
changed files, evidence, unfinished work, and discoveries. The parent owns plan updates.

**REQUIRED SUB-SKILLS:** Use test-driven-development and verification-before-completion.
Before writing/changing tests, read
`../test-driven-development/testing-anti-patterns.md`. Include that reference's full
contents directly in every test-writing worker's handoff, not only its name or link.
Expected values come from requirements, not production helpers. Require an explained
behavioral RED failure; challenge consequential tests with a plausible defect when
RED alone does not establish detection. Restore deliberate defects before continuing.

At task boundaries, verify and checkpoint, then continue without another approval.
Use one fresh read-only reviewer for the completed change: correctness, meaningful
tests, existing idioms, removable abstractions, and locally understandable comments.
Fix accepted findings and rerun affected checks; do not loop for optional polish.
Specialists must earn their overhead through a concrete additional risk.

## Boundaries

Keep plans, handoffs, and agent opinions outside product repos. Shared documentation
describes software. Comments depend only on their attached line/function, not the
session, ticket narrative, or distant implementation choices.

Stop for completion, an unresolved blocker, or unapproved scope/design changes.
Checkpoint before reporting; never commit, reset, stash, push, or publish without authority.
For a rejected approach, checkpoint active writers and use `/dumbass <correction>`;
Kelton reviews the amended plan before a fresh session. After reload/resume, the command
refuses: checkpoint/stop workers, then use `/new` and `/factory` with the ticket name
or a prompt identifying the plan to recover.
Preserve code, not old reasoning.
