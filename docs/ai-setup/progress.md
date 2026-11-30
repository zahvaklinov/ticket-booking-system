# AI setup — progress / handoff

> A fresh session continues from this file alone. Read it fully before acting.
> Plan: phases 0–7 (BMad v7 + bs31-agents playbook + owner customizations). Owner is sole PO/reviewer/sign-off.

## Ground rules (from the owner)
- One phase at a time; stop after each phase and wait for "go".
- Inspect before changing; show diff/file list before writes. One practice at a time, each with verify + undo.
- Git: never push, never force, never touch `master`. Work on `chore/ai-setup`. Ask before every commit.
- Ask before: global installs, writes outside the repo (incl. `~/.claude`, `~/.bmad`), new project dependencies.
- Never print a secret; name the file and the problem instead.
- BMad v7 (released 2026-11-29) — verify every command/skill name against installed `.claude/skills/bmad-*`, `_bmad/`, or docs.bmad-method.org. No v6 names.
- Model split: Opus plans + implements; independent review on Sonnet in a separate, fresh session.

## Current phase
**Phase 3 — in progress (started 2026-11-30). Steps 1–3 done. Owner switched to the "recommended path" (see Plan change): phase 4.1 `./mvnw verify`, 4.2 off-limits guard, 4.3 `.env*` gitignore done; next: first story (ticket via Sofia, build via `/bmad-build`).**
(Phase 0 done 2026-11-29; Phase 1 done 2026-11-29; Phase 2 done 2026-11-30.)

## Phase 3 — shared context (2026-11-30)
### Step 1 — `/bmad setup` (done, not committed yet)
- Owner approved the proposed values as-is. Ran `.claude/skills/bmad/scripts/setup.py` (project scope) → `status: created`; `--status` afterwards: `current: true`, no problems.
- Team config `_bmad/config.toml` (committed): `project_name = ticket-booking-system`, `output_folder = {project-root}/_bmad-output`, `design_system = ""`, `repo_topology = monorepo`.
- Personal `_bmad/custom/config.user.toml` (gitignored via `_bmad/custom/.gitignore` = `*.user.toml`): tiers quick `claude-haiku-5-5`, standard + deep `claude-opus-5-5` (Fable skipped: budget); capabilities subagents on, inline visuals / computer use / browser off. No knowledge sources or artifact destinations.
- New tracked candidates: `_bmad/config.toml`, `_bmad/custom/.gitignore`, `_bmad/render/.gitignore`, `_bmad/scripts/*.py` (10), `_bmad/method/scripts/tickets.py`. Nothing written to `~/.bmad`, `~/.claude`, `~/.agents` (all skills project-scope → only repo `skills-lock.json` is relevant).
- v6 cleanup check (`migrate_v6.py`): no leftovers, no stale keys.
- **Outside the repo:** BMad's startup check writes an update-check cache to `%LOCALAPPDATA%\bmad\cache\` (found after the fact; ~1 KB). First-run "onboarded" marker deliberately not written. Undo: delete `%LOCALAPPDATA%\bmad`.
- Undo step 1: delete `_bmad/`.
- Committed `4029f3e` (owner-approved).

### Step 2 — `/bmad-project-context` → `AGENTS.md` (written, not committed yet)
- Intent `setup` (no instruction files existed). Root only, no child files: the four services are separate Maven projects, but Claude Code loads `CLAUDE.md`, not nested `AGENTS.md`; path-qualified lines at root instead.
- Owner supplied the original requirements/context document → **`docs/requirements.md`** (verbatim, section numbers kept) with owner-approved changes: §2 (personal background/learning goals) removed; §1, §37, §39 rewritten — **agents implement everything, owner reviews and signs off** (old "mentor, don't implement" rule void).
- **Owner policy (permanent, in AGENTS.md):** commit to `master` (only branch); ask before every commit and every push. This AI-setup work stays on `chore/ai-setup` until the owner decides the merge.
- **Remote changed** (owner request, 2026-11-30): `origin` = `https://github.com/zahvaklinov/ticket-booking-system.git` (was `zvaklinov/...`). `ls-remote` OK, remote `master` = `f6796fe`. Undo: `git remote set-url origin https://github.com/zvaklinov/ticket-booking-system.git`.
- `AGENTS.md`: 54 lines, verified against `4029f3e`; every path and section reference checked. Verify command re-run this session on identity-service (UTC set): green.
- Spec gap (owner: as recommended): README's "Phase 0 state-transition specification" does not exist in the repo; treat the claim as stale. Requirements §28 APIs are suggestions; existing code wins (e.g. `POST /internal/seat-holds/{id}/reserve-for-payment`).
- Follow-ups noted, not done: README "Running locally" stale (bare `mvn`, Phase-4 seeding note) → fix with phase 4 `./verify`; misleading javadoc `BookingConfirmationService.java:49` → later story; remove the timezone pitfall line once phase 4 pins UTC.
- Undo step 2: delete `AGENTS.md`, `docs/requirements.md`.
- Committed `067ed60` (owner-approved).

### Step 3 — `CLAUDE.md` = `@AGENTS.md` (written, not committed yet)
- `CLAUDE.md` is the single line `@AGENTS.md`.
- Verified 2026-11-30: fresh `claude -p --model sonnet --tools=none` from repo root (prompt on stdin) quoted the `JAVA_TOOL_OPTIONS` line verbatim and named `AGENTS.md` via the `CLAUDE.md` import.
- PowerShell gotcha for headless runs: `--tools ""` loses the empty string and swallows the prompt; use `--tools=none` (or `=`-joined flags) and pipe the prompt on stdin.
- Undo: delete `CLAUDE.md`.
- Committed `4d7add4` (owner-approved).

### Plan change (owner, 2026-11-30) — "recommended path"
Owner asked when BMad development starts. Agreed order: **phase 4 `./verify` → off-limits hook (+ `.env*` gitignore) → start building stories interactively with `/bmad-build`, one at a time**; phase 7 automation only after a few interactive stories prove the flow. Rest of phase 3 (step 4 `Run:`/`E2E:`, Winston assessment, ADRs) runs alongside or is trimmed. Phases 5–6 of the original plan are not described anywhere in this file — ask the owner before assuming their content. First stories (from phase 0 wiring gaps): PaymentSucceeded consumer → refund-result consumer → cancellation endpoint + producer → event update + `EventUpdated`; Sofia (`bmad-agent-po`) writes the tickets from `docs/requirements.md`.

## Phase 4 — guardrails
### 4.1 One-command build (`./mvnw verify`) — done, not committed yet
- Root aggregator `pom.xml` (packaging `pom`, 4 modules; services keep `spring-boot-starter-parent`), root Maven wrapper copied from event-service (`mvnw`, `mvnw.cmd`, `.mvn/wrapper/maven-wrapper.properties`, 3.9.16 only-script), root `.gitattributes` (`/mvnw` LF, `*.cmd` CRLF); stage `mvnw` with `--chmod=+x`.
- UTC fix (option a): each service pom `<properties>` gets `argLine` and `spring-boot.run.jvmArguments` = `-Duser.timezone=UTC`. `JAVA_TOOL_OPTIONS` workaround no longer needed.
- Verified 2026-11-30, env var unset: `.\mvnw.cmd -B -fae verify` green in the repo (123 tests: event 18+11, booking 0+32, identity 6+10, payment 20+26; ~8 min) and green again in a fresh clone (committed HEAD + changed files). Single-class commands verified (`-pl booking-service verify -Dit.test=SeatHoldConcurrencyIT`, `-pl event-service test -Dtest=EventTest`).
- **Unexplained:** the very first full run failed after 36 s with a Surefire `ForkStarter.fork` error; the head of the log was lost (output piped through `Select-String` in a background job). Two later runs green. If it recurs, capture the full log to a file.
- Slow tests noticed: event `OutboxIT` 180 s, `EventServiceApplicationIT` / booking ITs ~45–50 s each (likely Kafka/client timeouts) — candidate story, not touched.
- Docs: `AGENTS.md` running section rewritten (root wrapper command, single-class commands, keep-UTC rule; provenance → `4d7add4`); README Tests section + prerequisites fixed, stale Phase-4 seeding note removed. README `spring-boot:run` lines still stale → fix in phase 3 step 4 after a live run.
- Undo: revert the commit.
- Committed `d7e1eb8`; `chore/ai-setup` fast-forwarded into `master` and deleted (owner-approved). Owner pushed `master` to `origin` (2026-11-30) — Git Credential Manager needed an interactive sign-in the agent session can't show. **From now on work happens on `master`** (owner policy; ground rule "never touch master" is superseded).

### 4.2 Off-limits guard — done, not committed yet
- `.claude/settings.json` (project, committed): one `PreToolUse` hook, matcher `Edit|Write|MultiEdit|NotebookEdit|Bash|PowerShell`, `node "$CLAUDE_PROJECT_DIR/.claude/hooks/guard-offlimits.mjs"`, `onFailure: block` (fails closed if node is missing).
- `guard-offlimits.mjs` (no deps): **deny** edits to existing `*-service/.../db/migration/V*` (new files allowed); **ask** for seat-claim core (`SeatRepository`, `SeatHoldCreator`, `SeatHoldService`), any `config/SecurityConfig.java`, identity `jwt/**`, payment `webhook/**`, `.claude/settings.json`, `.claude/hooks/**`, `skills-lock.json`. Shell commands: heuristic (protected path + write verb). Reads never blocked. Headless `-p`: ask ⇒ denied.
- Verified 2026-11-30: `node --test .claude/hooks/guard-offlimits.test.mjs` 24/24; registered command pipe-tested in Git Bash; **live**: an Edit to `V3__add_payment_in_flight_index.sql` was denied by the hook in-session, file unchanged.
- Known limits: indirect writes (scripts, whole-tree `git checkout .`) are not caught; creating a migration via shell redirect is denied (use the Write tool).
- AGENTS.md Policy: one line pointing at the guard ("a denial is deliberate — stop and ask").
- Undo: delete `.claude/settings.json` and `.claude/hooks/`.
- Committed `ce05b52` (owner-approved).

### 4.3 `.env*` ignored — done
- Root `.gitignore` block "Local secrets and personal settings": `.env`, `.env.*`, `!.env.example`, `.claude/settings.local.json`. No `.env` files existed (preventive).
- Verified with `git check-ignore`: `.env`, `.env.local`, `payment-service/.env`, `.claude/settings.local.json` ignored; `.env.example` not ignored.
- Undo: remove the block.

- Committed `510e052`; pushed `d7e1eb8..510e052` (2026-11-30).

### First story prepared (2026-11-30 → 12-01)
- Ticket `_bmad-output/backlog/story-a-verified-payment-confirms-the-booking.md` (backlog/1, refined, risk high) written with Sofia; committed `413506d`. Owner decisions in its Notes: ownership check in scope; a hold whose seat slipped away ends RELEASED with remaining seats AVAILABLE; extra check = Kafka round-trip test; approved test dependency `org.testcontainers:kafka` 1.21.4 in booking-service.
- **`_bmad/custom/bmad-build.toml`** (team, committed): two `persistent_facts` — (1) never commit or push; at the end stop and ask the owner (overrides build step 5's auto-commit); (2) every ticket-driven plan's `## Verification` ends with a `### Test evidence` table (criterion → test → what it asserts → command → last result) plus `### Gaps`. Verified: `resolve_customization.py --check` ok, both facts resolve.
- Not covered: `bmad-build-auto` also commits locally (unattended, cannot ask) — decide in phase 7.
- Next: start `/bmad-build` for backlog/1 in a **fresh chat**.

**Guardrails for the recommended path are complete. Next: first story via Sofia (`bmad-agent-po`) → `/bmad-build` — booking consumes `PaymentSucceeded`.**

## Phase 2 — BMad v7 install (2026-11-30)
- Branch **`chore/ai-setup`** created from `master` @ `f6796fe`. Owner-approved commit **`c4321c4`** (2026-11-30): `.claude/skills/`, `skills-lock.json`, this file. Not pushed. Owner approves every commit.
- Command run from repo root (owner chose the two extra flags; flags checked with `install --help` first):
  `npx bmad-method@7.1.0 install -m method -t claude-code -y --copy --no-telemetry`
  - `--copy`: real files in the repo instead of links from a shared store (Developer Mode off → symlinks would fail; keeps clean clones working; nothing written to `~/.bmad`).
  - `--no-telemetry`: no install counts sent to skills.sh.
- Result: Core Tools + Method **7.1.0** for Claude Code. 26 skills in `.claude/skills/` (347 files, 2.5 MB, no symlinks), incl. `bmad`, `bmad-agent-po`, `bmad-agent-dev`, `bmad-build`, `bmad-build-auto`, `bmad-code-review`, `bmad-customize`, `bmad-deep-recon`, `bmad-project-context`, `bmad-qa-generate-e2e-tests`, `bmad-retrospective`, agents analyst/architect/pm/ux-designer.
- `tickets.py` lives at `.claude/skills/bmod-method/scripts/tickets.py`.
- New root file **`skills-lock.json`** (source commit + hash per skill) — treat as a lockfile (phase 4 hook).
- `_bmad/` not created yet — expected from `/bmad setup` (inferred).
- Untracked now: `.claude/`, `docs/`, `skills-lock.json`. Undo: delete those three (`git clean` not needed; nothing tracked changed).
- Update later: `npx bmad-method update` or say "bmad update".

## Clean-clone build (phase 0 leftover, run 2026-11-30)
Fresh clone of `f6796fe` in a temp folder; `mvn verify` per service via event-service's `mvnw -f <svc>/pom.xml` (undocumented workaround: other services have no wrapper).
| Service | Default run | With `JAVA_TOOL_OPTIONS=-Duser.timezone=UTC` |
|---|---|---|
| event-service | FAIL (18 unit tests pass, all ITs fail) | PASS (18 unit + 11 IT) |
| identity-service | FAIL (6 unit pass, ITs fail) | PASS |
| booking-service | FAIL (ITs fail) | PASS |
| payment-service | PASS (20 unit + 26 IT) | — |
- **Root cause:** Windows zone FLE Standard Time → JVM default `Europe/Kiev`; the JDBC driver sends it as `TimeZone`; `postgres:16` (Debian image, pulled fresh) rejects it: `FATAL: invalid value for parameter "TimeZone": "Europe/Kiev"`. payment-service uses `postgres:16-alpine`, which still accepts the legacy alias (inferred from the outcome).
- **With UTC forced, all four services are green from a clean clone** — the existing code's tests pass (confirms the owner's "green at the time" for `f6796fe`).
- **Not a code bug, but the clean clone is red on this machine by default.** Fix belongs in phase 4.1 (`./verify`). Options for the owner: (a) pin `-Duser.timezone=UTC` in Surefire/Failsafe `argLine` for all services (matches the README's "plain UTC arithmetic" rule); (b) switch the three test containers to `postgres:16-alpine` like payment-service; (c) both. Recommendation: (a), optionally (b) for consistency.

## Phase 0 findings

### Environment (Windows 11, PowerShell 5.1, VS Code extension session)
| Tool | Status |
|---|---|
| git | Installed at `%LOCALAPPDATA%\Programs\Git\cmd` (2.56.1) and on the *user* PATH, but **not on this session's PATH** (VS Code started before install). Fix: restart VS Code. |
| Node.js 22+ | **Missing** (needed for `npx bmad-method install`, phase 2) |
| uv | **Missing** (needed for BMad `tickets.py`) |
| standalone `claude` CLI | **Missing** (only the VS Code extension's bundled CLI, v2.1.332; pipeline needs `claude -p` from a shell) |
| JDK 17 / Maven | **Missing** — build cannot run |
| Docker | **Missing** — Testcontainers ITs and `docker compose` cannot run |

### Repo state
- Branch `master`, tracks `origin/master` at `f6796fe`. Working tree clean (before this file). 16 commits, no other branches, no stashes.
- No BMad v6 leftovers (`_bmad/`, `docs/implementation-artifacts/`, `sprint-status.yaml` absent). No `AGENTS.md`, `CLAUDE.md`, `.github/`, `.claude/`.
- **`.claude/commands/story-pipeline.md` does not exist** (not in repo, not in `~/.claude/commands`). Owner confirmed (2026-11-30) there is no separate file: the kick-off prompt's 8-step description is the spec.

### Build from a fresh clone (blocked)
- Clone works. No root aggregator `pom.xml` → README's `mvn test` / `mvn verify` only work per service directory (undocumented).
- Only `event-service` has a Maven wrapper; the other three need a global `mvn` (undocumented).
- `mvnw -v` fails: no `JAVA_HOME`. Nothing compiled, no tests run.
- Undocumented prerequisites noticed: per-service `cd`; identity-service and payment-service run steps; Stripe env vars `STRIPE_SECRET_KEY`, `STRIPE_WEBHOOK_SECRET` for payment-service; identity signing key generated into gitignored `keys/` on first run.

### Secrets
- No real secret in tree or history (`git log -G` for Stripe/whsec/private-key patterns: no hits).
- Config holds only local-dev Postgres passwords (= service name) and `sk_test_dummy`/`whsec_dummy` in payment test config. Stripe values come from env vars.
- `.gitignore` does **not** ignore `.env*` → fix in phase 4.

### README vs code
| README claim | Code | Verdict |
|---|---|---|
| Event lifecycle, categories, search/filter, price-tier filter | `EventController` create/get/search/publish/cancel/archive | Exists |
| Event **update** / restricted edit w/ confirmed-booking check; `EventUpdated` | No update endpoint; `EventUpdated` never produced; booking `/internal/bookings/by-event/{id}/summary` has no caller | **Missing** |
| Seats, atomic holds, idempotency, expiry sweep, release | booking-service seat/seathold | Exists (with concurrency ITs) |
| Identity, JWT RS256, JWKS, roles | identity-service + resource servers | Exists |
| Kafka + transactional outbox, idempotent consumers, DLT | all four services | Exists |
| Payment: PaymentIntents, webhook signature verification | payment-service | Exists |
| **PaymentSucceeded → booking CONFIRMED** | booking `PaymentLifecycleHandler` handles only `PaymentCancelled`; `confirmFromPayment` has no production caller (only tests) | **Missing wiring — core happy path broken end to end** |
| Refunds (compensating + late success) | `RefundProcessor`/`RefundExecutor`, webhook refund handling (f6796fe) | Partial — exists in payment-service; booking side doesn't consume `RefundSucceeded`/`RefundFailed` |
| Booking cancellation (24h cutoff, seats released only after refund) | `Booking.requestCancellation` + `markCancelled` exist; no endpoint; `BookingCancellationRequested` never produced (payment-service consumes it) | **Partial / half-done** |
| Preference Service, Notification Service (Mailpit) | Absent | Missing (README: planned) |
| Redis caching | Absent | Missing (README: planned) |
| Gateway, observability, tracing, load/chaos | Only outbox/refund gauges via Actuator | Missing (README: planned) |
| README "Running locally" | Covers only event + booking; stale Phase-4 note about manual `event_bookability` seeding | Stale |
| README status "Phase 5 in progress" | Matches | OK |

### Where the project stands (from git history)
- 2026-08-04 → 08-07 `af59ab7`…`0a7dd92`: event-service (entities, invariants, categories, price tiers, tests).
- 2026-08-08 `d33865d` package rename, booking skeleton; `f95e62e`/`363e000` compose + creds.
- 2026-08-11 `b098d95` README; `67a155d` Phase 2 booking core (atomic holds, idempotency, sweep, confirmation; fix: detached entity lost CONFIRMED).
- 2026-08-14 `7d349d5` Phase 3 identity/JWT; userId from JWT subject.
- 2026-08-17 `d58b687` Phase 4 Kafka/outbox/projections (+ several fixes incl. Phase 3 regression of seat-creation check).
- 2026-09-03 `514435d` Phase 5 part 1: payment-service, POST /payments, Stripe webhook, ConfirmationResult refactor.
- 2026-11-18 `f6796fe` Phase 5 part 2 after a ~2.5-month gap. **Commit message is a verbatim copy of `514435d` and does not describe the change**: it actually adds refund processing, payment timeout sweeper, booking↔payment lifecycle consumers, `PaymentCancelled` hold release, `BookingCancellationRequested` payload, V2/V3 payment migrations, and payment-service's first tests. Its "Refund execution is not implemented yet" note is now false (inferred: message copied, not rewritten).
- **Where it stopped (inferred):** mid-Phase 5. Payment-side refund machinery done; booking side not wired (no PaymentSucceeded consumer, no cancel endpoint/producer, no refund-result consumer).
- Loose ends: duplicate `BookingConfirmationFailedPayload` in `booking-service/.../outbox/` (used) and `.../outbox/events/` (unused, added `f6796fe`); migration misnamed `V2__add_refund_submitted_at.sql.sql`; TODO Phase 8 for service-to-service auth (3 places) and `processed_message` retention (2 migrations); booking-service has only ITs, no unit tests.
- Decisions explained in commit messages (ADR candidates for phase 3): conditional UPDATE over locking (`67a155d`/README); retry outside transaction boundary (`67a155d`); outbox writer joins caller txn + SKIP LOCKED poller (`d58b687`); full-snapshot price-tier events (`d58b687`); POST /payments non-transactional, per-step idempotent (`514435d`); webhook = sole payment authority, raw-body signature, dedup by event id (`514435d`); ConfirmationResult instead of throw so refund event survives (`514435d`); declined card has no state transition (`514435d`).

## Phase 1 — bs31 audit (2026-11-29)
bs31-agents cloned read-only to the session scratchpad (commit `1691439`, 2026-11-25). Re-clone if a new session needs it.

### Owner answers (interview)
1. **Provenance:** existing code was written largely **with an AI agent**; tests were green at the time (incl. `f6796fe`). Not re-verified here (no JDK).
2. **Pain:** **lost context.** The previous agent compacted, then forgot what it had implemented — it asked for code that already existed and assumed code that didn't.
3. **Off limits without asking:** applied Flyway migrations (immutable, only add new), the seat-claim core (atomic conditional UPDATE, hold creation, idempotency recovery), security & Stripe webhook (SecurityConfig, JWT validation, signature verification). → enforce in phase 4 (deny/ask rules + hook) and in ADRs (phase 3).
4. **Limits:** **Claude usage budget** — headless runs (`claude -p`, Sonnet reviews) must stay within plan limits. Docker Desktop and GitHub Actions are fine.

### Baseline (rung 0, from commits — no PRs exist)
- 16 commits, all direct to `master`, one committer. Median 544 changed lines/commit; phase commits 1.4k–2.7k lines, 23–59 main files.
- 9 of 10 commits touching main code also touch tests; `514435d` touched 54 main files and 1 test file.
- No standalone fix/revert commits; fixes are bundled in phase commits (`67a155d`, `d58b687` incl. a Phase 3 regression).

### Report summary
- **Rung: 0.** No one-command clean-clone build (no root pom; mvnw only in event-service) and it has never run on this machine.
- **Most important next:** one command that builds and tests from a clean clone (TRN-3 / AUT-2), alongside an `AGENTS.md` index that records what is wired and what isn't.
- **Recommended (≤5):** TRN-3+AUT-2 `./verify` (M) · INS-1+INS-2 `AGENTS.md` index + `CLAUDE.md` → `@AGENTS.md` (S) · KNW-3 ADRs for the deliberate decisions (S) · AUT-3 state in repo files, not chat (S; BMad tickets + this file) · SEC-1+SEC-3 deny/ask rules + hook guarding the owner's off-limits paths (S).
- **Skip for now:** TRN-1 PR baseline (no PRs; commit baseline above stands in) · PRR-1/PRR-2 branch protection & PR template (solo, revisit at rung 4) · INS-4 path rules (wait for repeated review comments) · rungs 5–6 (MUL-6, DLV-10, PRR-10) until rung 2 holds · REL-1 spend caps → apply in phase 7 when headless runs start (budget limit).

## Decisions
- 2026-11-29: Treat `f6796fe`'s message as wrong; the code is the source of truth for what it did. (Phase 0 evidence.)
- 2026-11-29: Owner's off-limits list (migrations, seat-claim core, security/webhook) is binding for all agents; enforce mechanically in phase 4.
- 2026-11-29: Respect a Claude usage budget: prefer interactive over headless where equal; cap headless runs (REL-1) in phase 7.

## Toolchain install (2026-11-30, owner asked Claude to install; winget was broken: 0x8a15000f)
WSL2 enabled by owner (`wsl --install --no-distribution` + reboot). All below are **user-scope, no admin**; downloads verified by SHA-256 (Node, JDK, Claude) or from the vendor's own installer (uv).
| Tool | Version | Location | Undo |
|---|---|---|---|
| Node.js LTS | v26.13.1 (npx 11.20.0) | `%LOCALAPPDATA%\Programs\nodejs` | delete folder, remove PATH entry |
| Temurin JDK 17 | 17.0.21.1+2 | `%LOCALAPPDATA%\Programs\Temurin\jdk-17.0.21.1+2` | delete folder, remove PATH entry, delete user `JAVA_HOME` |
| uv | 0.13.10 | `%USERPROFILE%\.local\bin\uv.exe` (+uvx, uvw) | delete the three exes |
| Claude Code CLI | 2.1.332 | `%USERPROFILE%\.local\bin\claude.exe` | delete exe (+ `%USERPROFILE%\.local\share\claude` if present) |
| Maven | 3.9.16 via event-service `mvnw` | `%USERPROFILE%\.m2\wrapper` | delete folder |
- User PATH: appended `...\Programs\nodejs`, `...\Temurin\jdk-17.0.21.1+2\bin`, `%USERPROFILE%\.local\bin`. Previous user PATH = WindowsApps; VS Code\bin; VS Code\bin\copilot-shim; Programs\Git\cmd.
- User `JAVA_HOME` set to the Temurin folder.
- Docker Desktop: owner ran the installer (signature valid, Docker Inc); it installed **per-user** at `%LOCALAPPDATA%\Programs\DockerDesktop` (2026-11-30). Engine 29.10.1 on WSL2, 20 CPUs, ~31 GB; `docker run hello-world` OK. Not auto-started: start Docker Desktop before builds/tests. Undo: Settings → Apps → Docker Desktop → Uninstall.
- Owner verified in a restarted VS Code: git, node, uv, claude, java, JAVA_HOME all resolve.

## Open questions for the owner
- **Ordering:** the playbook puts the clean-clone build (rung 0) before shared context. Phase 3 needs a *verified* `AGENTS.md` and `Verify:` line, which requires JDK 17 + Docker. Recommendation: install the toolchain before phase 3; optionally pull phase 4.1 (`./verify`) ahead of the `AGENTS.md` step.
- (Resolved) Toolchain complete (see Toolchain install). Global Maven skipped: phase 4 will propose `mvnw` for the other three services.
- (Resolved) story pipeline: in phase 7, **write** `.claude/commands/story-pipeline.md` from the kick-off description (8 steps: lock outcomes from AC → `bmad-build-auto` → `Verify:` → headless Sonnet `bmad-code-review` + triage → manual guide in `tests/manual/` → pre-run it as E2E → hand to owner → `--feedback` fixes or squash + mark `done`; reads `Verify:`/`Run:`/`E2E:` from `AGENTS.md`). Check names/flags against installed BMad v7 + `claude --help`; show diff before writing.

## Next
Phase 3 (new session; read this file first):
1. ~~Owner runs `/bmad setup`; Claude checks with `/bmad status`.~~ Done 2026-11-30 (see Phase 3 step 1).
2. ~~`/bmad-project-context` → `AGENTS.md`~~ Done 2026-11-30 (see Phase 3 step 2). `Verify:` line already in it.
3. ~~`CLAUDE.md` = `@AGENTS.md`.~~ Done 2026-11-30, import verified headless.
4. Add `Verify:`, `Run:`, `E2E:` lines. Until phase 4 exists, `Verify:` can only be the per-service workaround above; note the timezone issue.
5. Winston (`bmad-agent-architect`) agent-readiness assessment.
6. ADRs via his `decision-record` template; candidates listed under "Where the project stands".
Environment notes for any session: start Docker Desktop first; in Claude's PowerShell tool the session PATH may predate the installs — prepend `%LOCALAPPDATA%\Programs\nodejs` / use full paths if a tool is "not recognized".
