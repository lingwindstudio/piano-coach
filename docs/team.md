# Team

The team uses `agile-ai-team`, shared operating model `unified-agile-v2`, from
`lingshf/agents` revision `c7cb3bfc7080cb2ff006253a548e069d95bdb969`.
This explicitly replaces the former lightweight `ai-dev-team` charter in place;
existing task IDs, historical evidence and stronger gates remain valid within their recorded scope.

**Product Goal:** Piano Coach helps people practise scores with MIDI input and clear score-following
and feedback on Apple iPhone/iPad/Mac Catalyst, Windows and Android. The shared Domain, matching
rules and UX define behavior; native apps implement it without sharing application code.

**Initial increment goal:** reconcile the charter, Backlog evidence and system knowledge entry
with the current multiplatform baseline. This is not a new iPad-only product goal or authority to
start another feature. A24 report completion is a refinement candidate, not an accepted code baseline.

Sprint cadence remains two weeks. Current Sprint ID, start/end dates and Retro are unknown;
historical Sprint references do not establish a current Sprint or close an old one.
Capacity is one cohesive increment, WIP = 1. Activate roles on demand, not as permanent platform teams.

## Roles

| Role | Responsibility and current capability |
| --- | --- |
| Domain decisions | The user confirms business meaning and major value/scope changes. |
| Team Leader | The unique existing native Piano Coach Project coordinator owns coordination, bounded baseline and integration decisions, execution evidence, impediments and knowledge handoff. An authoring session is never the Team Leader for its own change. |
| Product/Design | `m2:product-design` owns Product Goal, Backlog order/meaning, requirements, Domain and architecture/UX facts. |
| Knowledge Lead | `m2:knowledge-lead` owns documentation integration, the canonical knowledge entry, four-goal coverage, deduplication and change/Retro audits; source owners verify facts. |
| Authoring development session | Supplies actual editing, validation, commit, push and PR facts to the Team Leader and executes a merge only after the Team Leader's integration approval for the exact head; cannot supply its own independent approval. |
| Software Developer | `m2:software-developer` is callable for bounded implementation, tests, change-related CI fixes and developer facts; activation awaits the first accepted code scope. |
| Code Reviewer | A non-author assigned by the Team Leader independently reviews the exact document/code/config revision with separate conformance and quality conclusions; review is not behavioral acceptance or operation permission. |
| QA | A non-author assigned by the Team Leader supplies behavioral and critical-guide evidence bound to the exact revision; evidence for an earlier revision does not accept a changed one. |
| Delivery/Release | Owns version-specific packaging, CI/CD and authorized rollout/recovery facts when activated; not activated here and delivery operations are excluded. |

The host catalog exposes callable worker roles; this does not prove a Manager2 or Team Leader
agent selector is active, replace the native coordinator, or create another team binding.
Use current user model preferences and host defaults. Combining non-conflicting duties is allowed;
an author cannot approve their own baseline, review, QA or integration.

## Canonical sources and editing ownership

| Authority | Path and ownership |
| --- | --- |
| Ordered work, exact-revision evidence and independent verdicts | [`backlog.md`](backlog.md): Product/Design owns order/meaning; Team Leader records execution evidence. Platform writers receive bounded scopes; shared edits are serialized by the Team Leader, not permanently owned by Apple. |
| Domain language, contexts and invariants | [`domain.md`](domain.md), D1–D12: Product/Design with the user as domain decision owner; the assigned platform Developer verifies realization in affected contexts. Unassigned technical stewardship blocks dependent work. |
| Matching contracts and scenarios | [`spec/matching-rules.md`](../spec/matching-rules.md), R1–R9, and [`fixtures/README.md`](../fixtures/README.md) with its fixture paths: Product/Design owns semantics; affected implementers verify producers/consumers; Reviewer and QA independently check their gates. |
| Architecture and UX | [`ux.md`](ux.md) and the existing app READMEs: Product/Design owns decisions; Developers supply actual module/data-flow facts. Do not fork the Domain or duplicate feature specifications. |
| Implementation, build, usage and safe troubleshooting | Existing [`Apple`](../apps/apple/README.md), [`Windows`](../apps/windows/README.md) and [`Android`](../apps/android/README.md) READMEs: platform Developers supply facts; QA executes critical guides. |
| System navigation and coverage | [`README.md`](README.md): Knowledge Lead integrates design, implementation, trade-offs and usage; owners verify truth and non-authors review material changes. |
| Release and operations | Existing app READMEs and CI for documented recipes; Delivery/Release owns version-specific execution records. Actual deployment record and safe local target are unknown. |

AI continuity, private role/session bindings and derived Canvas snapshots stay in session files outside
the repository. Canvas is a read-only derived view of the Backlog, never task or decision authority.
Human guides explain the system without private continuity notes or copied task narratives.

## Definition of done (per increment)

- Tests green in CI on the exact commit.
- A short independent review and QA verdict, recorded on the Backlog item.
- `docs/README.md` and usage steps updated.
- Backlog status updated.
- Applicable requirement → Domain/context → scenario → design/contract → implementation/check →
  knowledge mapping is explicit, including compatibility and invariant-enforcing write paths.
- Applicable visual, functional-boundary, performance and critical-guide evidence is current;
  justified inapplicability and unexecuted/unknown checks stay visible, not silently passed.
- Package/restore/recovery readiness is evidenced where relevant; deployment itself remains separate.
- Required knowledge gaps or material fact/safety conflicts block the affected handoff/Done.

Preserve stronger existing gates. Record `implementation_complete`, `merged`, `accepted`, `done`,
`released` and `deployed` as independent facts, with exact revision/artifact, environment when relevant,
observer, date, evidence and limitations. A merge, green PR or received handoff does not imply the others.
New revisions require affected evidence to be refreshed or explicitly retained with an equivalence rationale.

## Handoff packet (every review/QA request)

- [ ] Commit SHA
- [ ] For uncommitted inputs, stable content/diff digest covering every reviewed input instead
- [ ] Named sender/receiver, requested next action, scope, dependencies and protected paths
- [ ] Requirement, Domain (D1–D12), matching (R1–R9), UX/contract and policy baseline revisions
- [ ] Rules, contexts, scenarios and fixtures touched or deliberately preserved; applicable
      write paths, producer/consumer contracts and compatibility/retirement decisions
- [ ] Tests run and their results
- [ ] CI run link
- [ ] Known gaps
- [ ] Docs updated
- [ ] Current mode/selection revision and separately permitted next operation

The named receiver records **accepted for the named next action**, **returned** or **blocked**
on the same Backlog item, with baseline/artifact, reason, date and next owner. Receipt is not product
acceptance, delivery approval or permission. Review and QA retain distinct independent verdicts.

## Sprint update and closure

At real Sprint updates and before closure the Team Leader checks dates/state. A due or closing Sprint
requires a current Retro on the existing records, with owned improvement IDs on the same Backlog
or an evidenced reason for none. Do not equate Sprint, milestone, version, release or deployment.

Knowledge Lead owns the Sprint-wide audit of actual code/design/config diffs against canonical
documents, including obsolete/conflicting guides, no-change rationales, deliberate compatibility
and omissions. Source owners clarify facts; preserve current independent review and QA guide-execution
receipts. Unknown/unexecuted coverage and residual cleanup use the same affected Backlog IDs;
material current acceptance/Domain/safety gaps block delivery, not merely future debt.

Before closure invoke the actual bound `check_close` action or installed closure CLI against the
mapped Sprint and current snapshot digest, then verify the real sources and current mode-bound decision.
No current Sprint/snapshot/Retro mapping is verified, so closure is blocked. No schedule, automatic
scan or timer enforcement is established by this charter.

## development_mode

| Field | Current selection |
| --- | --- |
| Mode / selection revision | `auto` / `auto-2026-11-30-r3` |
| Policy revision | Installed `agile-ai-team/references/runtime-modes.md` at `c7cb3bfc7080cb2ff006253a548e069d95bdb969` |
| Scope / target | Piano Coach Project, `lingwindstudio/piano-coach`; task branches pushed to `origin`, with PRs targeting `main` |
| Decision source | Direct user instruction in the Piano Coach Project on 2026-11-30: “you create pr and merge” and “no approve from me”. The team creates and merges PRs without per-PR user approval. Installation alone was not a selection. |
| Leader / executor | Existing native Piano Coach Project coordinator is the unique Team Leader. The authoring development session edits, commits, pushes, opens the PR and executes the approved merge. Knowledge Lead supplies documentation integration facts. |
| Baseline authority | Non-author Team Leader may accept routine scoped baselines after applicable independent design review and domain-owner confirmation. Major scope/meaning changes return to the user/owner. |
| Integration | The non-author Team Leader approves a merge only after independent code review passes on the exact head (separate conformance and quality conclusions), independent QA passes, and all required CI for that head is green. The approval binds the head SHA, the base (`main`) SHA and mode r3. Required CI is decided per PR from its exact changed paths and the current workflow path filters; a PR whose paths match no workflow has no required CI but still needs review and QA. |
| Merge executor | The authoring development session, immediately before merging, re-reads the PR head and current `main`. It merges only if both still equal the approved SHAs, with `gh pr merge <n> --repo lingwindstudio/piano-coach --squash --match-head-commit <approved head SHA>`. If `main` has advanced, it stops, updates the branch, and obtains fresh review, QA, applicable CI and a new approval on the new head and base. |
| Serialization | `main` has no branch protection or merge queue, and `--match-head-commit` pins only the PR head. The Team Leader therefore allows one integration in flight at a time. The remaining race between the final read and the merge is an accepted residual risk. |
| Excluded | Release, TestFlight/store publishing, production deployment, destructive history operations, and repository settings or secrets. |
| Allowed actions / host boundary | Task-scoped commit, push, PR and approved-merge actions remain subject to the current assignment and real tool approvals; auto does not bypass a denied operation. |
| Local deployment | None configured: no safe target, recipe, startup/update/recovery or availability check. Local deployment is blocked alone; do not invent a target or block unrelated approved work. |

Recheck mode, selection revision, target and live authority immediately before side effects.
A switch stops new effects under the old approval; preserve valid historical quality evidence and
reconcile in-flight effects without inventing retrospective permission.

Decision log:

- r1: edit-only execution of the scoped reconciliation increment. No external operation was started under r1.
- r2: superseded r1's edit-only execution wording; preserved the same baseline, independent
  quality evidence and remote restrictions (push and Actions only on `ios-native`, no merge or PR).
  Recorded for branch `lingshf-team-adoption-next-increment` at base `931427bd1c31650e5035f33c9d4507450521369c`.
- r3 (2026-11-30): direct user instruction above. Replaces the `ios-native`-only push limit with
  task branches pushed to `origin` and PRs to `main`, and lets the authoring session merge after the
  Team Leader's integration approval of the exact head and base. Integrations are serialized one at
  a time. All other restrictions are kept.

## Permissions

Push task branches to `origin` and open PRs to `main`; Actions run on those PRs per workflow triggers.
Merge only as recorded under [development_mode](#development_mode). No release, TestFlight or store
publishing, production deployment, destructive history operations, or repository settings/secrets
changes. No certificates or secrets in the repository. Schedules and Agent merge settings are not
changed by this grant. Host approvals remain required; auto does not bypass a denied operation.
Windows workflow verification remains unknown.

The single Backlog is [`backlog.md`](backlog.md).
