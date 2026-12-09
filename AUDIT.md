# QuestLearn product audit

**Date:** 13 November 2026 (last updated 8 December 2026)
**Auditor stance:** signed-in administrator testing the product as a school would.
**Scope:** authentication, student learning flow, instructor authoring, admin moderation,
accessibility, security posture, production profile, CI, and the deployment runbook.

This is a working document. Each finding has an owner-facing impact statement and a
status, so it can be used as the backlog for "what does a real class still need".

---

## How the audit was run

| Layer | What was exercised |
|---|---|
| Browser | Chrome via the in-app browser at a 375 px and desktop viewport, light and dark themes, logged in as admin, instructor and student |
| API | Every route in the README, plus negative cases (wrong role, bad enum, missing parameter, duplicate email, weak password, unknown path) |
| Database | Seeded demo data: 5 accounts, 1 published course, 6 nodes, 6 quizzes, 1 lesson video |
| Production | A second backend booted with `SPRING_PROFILES_ACTIVE=prod` on port 8092, real PostgreSQL, strict secrets |
| Quality gates | `mvn verify` against PostgreSQL, `npm test`, `npm run build`, Lighthouse on the landing page, GitHub Actions |

Demo accounts used: `admin@questlearn.dev`, `instructor@questlearn.dev`,
`student@questlearn.dev`, all with `password123` at the time (now settable with
`DEMO_PASSWORD`, and the login page no longer offers one-click demo sign-in).

At the time of the audit: 32 API routes, 89 backend tests (11 of them PostgreSQL
integration tests), 22 frontend tests, and CI green on both halves.

After the hardening release described below: the same routes plus
`GET /admin/audit`, 94 backend tests (16 PostgreSQL integration tests), and 24
frontend tests across 5 files.

After the enrollment release (also 13 November 2026): 47 API routes, 119 backend
tests (41 of them PostgreSQL integration tests), and 31 frontend tests across 6 files,
plus a Playwright smoke suite. Enrollment, a catalogue vs. "my courses" split,
per-course rosters, a CSV export, per-learner attempt history, a course-scoped
leaderboard and self-service password recovery are all live and covered by tests.

After the email-verification release (14 November 2026): 49 API route methods, 132
backend tests (47 of them PostgreSQL integration tests), and 37 frontend tests across
8 files. A new account gets a single-use confirmation link, the dashboard offers a
resend, and recovery and verification share one transport that can be Resend, SMTP
or the server log.

After the deadlines release (14 November 2026): 53 API route methods, 149 backend
tests (56 of them PostgreSQL integration tests), and 48 frontend tests across 10
files. Instructors can date any node, learners see one advisory state everywhere
(dashboard, map, briefing), and an optional daily digest nudges due and overdue work
with per-account opt-out and a dedupe ledger.

---

## Scorecard

| Area | Score | Basis |
|---|---|---|
| Visual design and polish | 9/10 | Coherent cream/orange system, display type, empty and error states designed |
| Accessibility | 9/10 | Lighthouse 100 / 100 / 100 on the landing page (a11y, best practices, SEO); visible focus rings; reduced-motion support |
| Student learning flow | 8/10 | Skill tree → lesson → quiz → viva, with XP and a progress page that reads well |
| Instructor authoring | 8/10 | Five-step studio, AI draft builder, quiz and video editors |
| Admin and account management | 8/10 | Moderation, paged account search, role changes, resets, deletion, the audit feed and course rosters work |
| Authentication and security | 9/10 | Role enforcement, throttling, revocable sessions and soft email verification |
| Classroom operations | 9/10 | Enrollment, cohorts with join codes, rosters, per-learner history, CSV export, a class leaderboard, advisory deadlines with per-class overrides and an opt-out digest |
| Reliability and observability | 7/10 | Health endpoint, request ids, p50/p95/p99 telemetry, an error ledger and an admin view; no external error aggregation or tracing |
| Tests and CI | 8/10 | Real PostgreSQL in CI, guards against silently skipped tests, both halves gated |
| Deployment and documentation | 8/10 | `DEPLOY.md` covers TLS, backups, upgrades and known limits |
| Responsive and mobile | 8/10 | Verified at 375 px; no horizontal scroll or clipped controls |

**Overall: about 8/10 as a single-class pilot, about 7.5/10 as a school-wide system.**
The classroom layer now exists (join by code, class, roster, report, per-learner
history, class board, dated work) and email handles recovery, address confirmation
and deadline digests; what is still missing is the institution above it -
operational telemetry and object storage.

---

## What the product is genuinely good at

- **The learning loop is complete and honest.** Nodes unlock in order, XP is shown
  before a node starts, quizzes are graded on the server, and the module-detail
  response provably never ships `correctIndex` or `explanation` (a regression test
  asserts exactly that).
- **Role separation is enforced in the backend, not only in the router.** Student →
  `/admin/stats`, instructor → `/admin/users`, student → `POST /courses` all return
  403 with a JSON body. An admin cannot demote themselves server-side.
- **Error handling is disciplined.** 409 on duplicate email, 400 with per-field
  messages on validation, 404 on unknown paths, 400 on a bad enum value, and a clear
  refusal to delete a published course or one with student progress.
- **Authoring is fast enough that a teacher would use it.** One request generates a
  multi-node draft with lessons, takeaways, quizzes and a viva; the draft lands
  unpublished, and the AI quota service caps spend.
- **Operational maturity above the norm for a student project.** Flyway migrations,
  PostgreSQL in CI, a CI guard that fails if the integration suite silently skips,
  systemd + nginx + certbot runbook, a production profile that refuses to boot
  without `JWT_SECRET` and `CORS_ORIGINS`, and login throttling at both the app
  (15-minute lockout) and nginx (10 requests/minute) layers.

---

## Findings fixed during the audit

| # | Severity | Finding | Fix | Where |
|---|---|---|---|---|
| 1 | High | `PATCH /courses/{id}/publish` without `?published=` returned **500** and logged a stack trace | 400 with `Required parameter 'published' is missing`, plus a regression test | `826502d` |
| 2 | High | The production profile still published the full OpenAPI schema and Swagger UI, contradicting the deploy checklist | Both disabled in `application-prod.properties`; verified 404 on a real `prod` boot | `826502d` |
| 3 | Medium | Subtle text measured **4.02:1** on cream (AA needs 4.5:1) | Tokens raised to 4.99:1 light / 4.72:1 dark; Lighthouse back to 100 | `826502d` |
| 4 | Low | `/robots.txt` fell through to `index.html` | Real `robots.txt` that keeps signed-in workspaces out of search | `826502d` |
| 5 | CI | The PostgreSQL guard asserted exactly 10 tests, so adding an eleventh failed a green run | Guard now asserts a floor of 10 and zero skipped | `91d39f5` |
| 6 | High | Sessions could not be revoked: a password reset or a stolen token stayed valid for 24 hours | `tokenVersion` claim checked against the database on every request; password change and admin reset invalidate every other session | `b4e0576` |
| 7 | Medium | A role change did not take effect until the user signed in again | The filter now reads the role from the database, so demotion is immediate | `b4e0576` |
| 8 | Medium | `PATCH /auth/password` existed but was unreachable from the UI | Change-password dialog in the account menu; the endpoint returns a fresh token | `b4e0576` |
| 9 | Medium | No record of who changed a role, reset a password, or unpublished a course | Append-only `admin_audit_log`, written inside the same transaction as the action, shown on the admin page | `b4e0576` |
| 10 | Medium | Admin could only scroll a flat list of every account | Case-insensitive server-side search by name or email on `/admin/users?query=` | `b4e0576` |
| 11 | Low | Minimum password length was 6 | Raised to 8 on registration and password change | `b4e0576` |

### How the hardening release was verified

- **Live browser session, signed in as admin:** the audit feed showed a publish
  and an unpublish performed seconds earlier; the account search filtered the
  roster to one row for `sam` and restored all five when cleared; the
  change-password dialog opened centred, rejected a mismatched confirmation, and
  reached its success state without signing the admin out.
- **Live password rotation:** the admin password was rotated to a temporary value
  and back through the dialog. The pre-rotation token returned **401** on
  `/auth/me`, the returned token returned **200**, and the temporary password was
  rejected once it had been changed back.
- **Suites:** `mvn -B verify` 94 tests / 16 integration, `npm test` 24 tests
  across 5 files, `npm run build` clean.
- **Schema:** Flyway applied `V4` and `V5` on the existing dev database with no
  manual step, and Hibernate's `validate` passed, so the migrations match the
  entities.

---

## Open findings

### P0: blocks a real term

**1. Per-class competition and administration: CLOSED.**
This item is now substantially closed. A teacher can create a class with a join
code, mark the course **members only** so it leaves the catalogue until a code adds
a student, narrow the roster (and therefore the CSV) to one class, open any
learner's attempt trail, rank the course on its own board, **rank a single class** on
that board, and **enrol a pasted class list** (CSV or a column of addresses) with
unknown addresses reported back rather than silently created. Nothing in this
finding is still open.

**2. Email delivery: recovery and verification CLOSED, notification digests open.**
One transport now carries both links. `EMAIL_PROVIDER` chooses Resend (HTTP API),
SMTP, or the server-log fallback; the default `auto` picks Resend when a key exists,
SMTP when a host exists, and otherwise logs the link at `WARN`. Asking for a provider
without its settings fails at startup instead of silently dropping mail. Address
verification is a single-use, hashed, 48-hour token with a per-account resend limit
and a soft dashboard reminder; unconfirmed accounts keep full access. A delivery
failure is logged, and an explicit resend now answers 502 and rolls its token
change back so an older working link survives. A transient DNS, refused-connection
or timeout failure is retried once in-process, though there is still no outbox or
retry queue; recovery stays deliberately silent. Lesson notification digests remain
open, but the P0 access gap is closed.

**3. Class reporting, acting on the data: CLOSED.**
The roster lists every enrolled learner with their per-node status, attempts, XP and
last activity; each name opens their full attempt trail; the CSV exports the same grid
for a gradebook. It can now also be narrowed to **one node, cleared or not**, which is
the "who is stuck on node 3" question, and printed: a print stylesheet drops the
navigation and buttons and keeps the rows. Class lists import, so the whole loop runs
inside the product. **All four P0 findings are now closed.**

### P1: needed in the first month of use

4. **Deadlines and notifications: CLOSED.** Any node can carry a due date, set or
   moved from the studio. A single server-side resolver turns it into `UPCOMING`,
   `DUE_SOON`, `OVERDUE`, `COMPLETED` or `COMPLETED_LATE`, and the dashboard panel, map
   badges, node briefing and email digest all read that same state. Deadlines are
   deliberately advisory: the node stays playable, and late work is recorded rather
   than blocked, because a mail outage must never become an access-control incident.
   The digest is one email per learner per day, off by default, opt-out per account,
   and deduplicated by learner, node, kind and due date so reruns cannot duplicate an
   inbox entry while a moved deadline may notify again. Per-class overrides are not in
   v1 - a deadline belongs to the node and applies to the whole course.
5. **Media storage: CLOSED.** `MEDIA_STORAGE=s3` moves lesson video to any
   S3-compatible bucket (AWS S3, Cloudflare R2, MinIO) with a startup check, presigned
   uploads and signed playback; `disk` stays the zero-setup default. There is still no
   CDN or transcoding, and a 100 MB phone video is hostile to a slow connection.
6. **Dependency advisories: CLOSED.** Vite 8, Vitest 5 and react-router 7 were
   adopted, and `npm audit` now reports 0 vulnerabilities; `npm audit --omit=dev` is
   clean for the production bundle. Spring Framework is pinned to 6.2.19 for the
   published Spring CVEs.
7. **`/admin/users` pagination: CLOSED.** The list takes `page` and `size`
   (default 25, capped at 100) and returns `users`, `total`, `page`, `size` and
   `totalPages`, so the page can say "26–50 of 2,000" and a request cannot ask for
   the whole school. Account search pages the same way.
8. **CSP and HSTS: CLOSED.** `deploy/security-headers.conf` carries a policy
   written for this app (no font CDN, YouTube allowed in a frame, `blob:` for the
   recorder), plus HSTS, `nosniff`, `SAMEORIGIN`, a referrer policy and a
   permissions policy. `deploy/nginx.conf` includes it, and the TLS block certbot
   writes must include the same file. `script-src` is now `'self'` alone: the theme
   bootstrap moved out of `index.html` into `public/theme-init.js`, so the build ships
   no inline script and the policy blocks injected ones instead of merely narrowing
   them. `style-src` keeps `'unsafe-inline'` because components set inline style
   attributes for positions and progress widths. While doing this, the Google Fonts `<link>` that had crept
   into `index.html` was removed: the README already promised system fonts, and the
   CDN request both contradicted it and would have forced a looser policy.
9. **Email verification: CLOSED.** A new sign-up receives a single-use,
   48-hour confirmation link; only its SHA-256 hash is stored, a resend supersedes
   the older link, and the dashboard carries a soft reminder with a resend button.
   Existing accounts and demo data were migrated as verified. An account can still
   be parked for an address the person does not own, but it carries no usable
   password and recovery will not silently go to an unproven inbox; the
   pre-registration takeover is closed in the 8 December pass below.

### P2: later

10. Certificates of completion, SSO/LTI, i18n, load testing, an external error
    aggregator/tracing, and a third-party accessibility audit. Already shipped since
    this item was written: student CSV import, teacher analytics, Playwright end-to-end
    tests, admin metrics (`/actuator/metrics` and `/admin/telemetry`), the
    `/accessibility` statement, and a documented retention policy in `DEPLOY.md`.
11. **Admin progress reset: CLOSED.** `DELETE /admin/users/{userId}/modules/{moduleId}/progress`
    now has a Reset button on each node of a learner's detail page, and it is open to
    the course's own instructor as well as admins (the service refuses any course the
    teacher does not own). The node returns to its starting state and the XP it earned
    is taken back.

---

## Roadmap

The first roadmap item - deadlines and notifications - is now shipped (see "The
deadlines release" below), as is email transport. The order starts from what a
graded term still needs.

| Order | Work | Effort | Why first |
|---|---|---|---|
| 1 | Operational telemetry (metrics, error aggregation, a request trace) | 2–3 days | The product now sends scheduled mail and runs migrations; an operator needs to see a failure before a teacher reports it |
| 2 | Object storage for lesson video | 3–5 days | Protects the single server and slow connections |
| 3 | Dependency majors (Vite 8, Vitest 5, react-router 7) | 2–4 days | Clears two critical advisories; needs its own quiet week |

### The enrollment release (13 November 2026)

| Commit | What it added | How it was verified |
|---|---|---|
| `df687bf` | `enrollments` table with V6 backfill, `GET /courses/mine`, `POST`/`DELETE /courses/{id}/enroll`, `enrolled` and `enrolledCount` on every course | 3 integration tests (idempotent join, roster count, refusals); live join → leave → re-join round trip in the browser |
| `5bb8a53` | Roster count on each instructor course card | Live: `6 nodes · 4 learners joined` |
| `df643b7` | `GET /courses/{id}/roster`: every learner with per-node status, XP, streak, enrolled and last-activity dates | 2 integration tests; live against the demo course |
| `a5bf9f3` | CSV export of the roster, one column per node, BOM for Excel | 7 unit tests on the builder; live blob captured from the button |
| `3bc1b2b` | `GET /courses/{id}/roster/{userId}`: per-learner attempt trail, 404 for anyone not on that roster, 403 for students | Integration test covering the trail, the 404 and the 403; live page reviewed |
| `76a253d` | `GET /courses/{id}/leaderboard`: class ranking by XP earned inside one course, plus a scope picker on the leaderboard page | Integration test (rank, course XP, modules cleared, draft 403); live scope switch on the page |
| `c40bcb5` | Cohorts (V7): create/list/delete a class, eight-character join codes without ambiguous characters, and `POST /cohorts/join` which enrolls and joins in one step | 2 integration tests (code join, idempotency, case-insensitivity, 404, role refusals, delete keeps enrollment); live: instructor created "10B Demo", the student joined with a lower-case code, roster showed 1 member, deleting the class left Leo enrolled |
| `_pending_` | Audit pass over the above: roster import now refuses an empty list and caps at 500 addresses instead of returning a silent 200 or holding a transaction across ten thousand lookups; the dead `roster` and `courseLeaderboard` overloads (which would have bypassed `@Transactional` through self-invocation) are gone, along with two unused repository finders; the import panel no longer prints | 1 new integration test (empty object, blank strings, 501 addresses all 400, a normal import still 200); live regression sweep: gating hides course 18 from an unenrolled learner and 403s the direct link, a class round-trip filters roster, board and node filter and leaves progress intact on delete (2/6, 420 XP) |
| `c4fec20` | Progress reset in the UI: a Reset button on each touched node of a learner's detail page, and the existing endpoint opened to the owning instructor (ownership checked in the service) | 1 integration test (teacher resets a cleared node, XP returns to 0, node back to UNLOCKED with no attempts, student refused); live: Leo's two cleared nodes show Reset, the four untouched ones do not |
| `b587165` | Admin pagination (page/size, total and totalPages, size capped at 100, pager in the admin table) and edge hardening: `deploy/security-headers.conf` with CSP/HSTS/permissions policy included from `nginx.conf`, and the Google Fonts CDN removed so `font-src` can stay `'self'` | 1 integration test (page 0 and 1 of 3 accounts, clamped size, unchanged search shape); live: admin table showed "1–5 of 5" with both pager buttons disabled, network had no font request, and the heading computed to the system stack |
| Password recovery | `password_reset_tokens` (V9) plus `POST /auth/password-reset/request` and `/confirm`, a mailer that falls back to the server log when `MAIL_HOST` is blank, and `/forgot-password` + `/reset-password` pages with a link from sign-in. Tokens are stored as SHA-256 hashes, expire after 30 minutes, are claimed by a conditional UPDATE so they work once, and a redemption bumps `token_version` to sign other sessions out | 7 integration tests (hash-only storage and 30-minute window, unknown address gets the same 202 with no email, single use, expired refused, newer link supersedes the old, same-password rejected without burning the token, 4th request in an hour 429); live: registered a throwaway account, pulled its link from the log, set a new password through the browser page, then new password 200 / old password 401 / replay 400 |
| Playwright smoke suite | `questlearn-frontend/e2e/smoke.spec.js` runs two journeys. Open course: a brand-new account joins from the catalogue, clears *HTML Foundations* through the quiz UI, and the instructor reads that learner off the roster at 1/6 cleared. Members-only: the instructor gates the second seeded course and creates a class, the student cannot find the course or open its direct link, then joins with the class code and reaches the skill tree; cleanup restores the course and deletes the class even on failure. Runs against the live API, with the frontend dev server started by the config | Both passing locally in ~25s (headless Chromium, `npm run test:e2e`); its own `e2e` CI job builds the jar, starts it on :8091 against a throwaway PostgreSQL database, and uploads the report plus API log if it fails |
| `e10bdfa` | Roster import + node filter + print: `POST /courses/{id}/roster/import` (addresses only, duplicates collapsed, unknown accounts reported), `?nodeId=&nodeCleared=` on the roster, `nodes` on the roster payload so the picker survives an empty result, and a print stylesheet | 2 integration tests (import idempotency, case-folded duplicates, unknown address, student refused; node filter cleared/not-cleared and a foreign node 404); live: import via the UI reported 1 enrolled and 1 unknown, repeat returned "already in", node filter narrowed to Leo then emptied the list with the picker still present |
| `55b4b6c` | Demo data: a second course, "Data Structures Detour" (3 nodes, a quiz on the last), with two nodes cleared for the demo student, an enrollment row and an account total recomputed from the work; written to apply to an existing database, not just a fresh one | 107 tests still pass (the seeder is excluded from the `it` profile); live: Leo 420 XP across 2 courses, level 3, `mine` shows 2/6 and 2/3, per-course board 200 XP and the combined board 420 |
| `df5e268` | Overall board: `GET /leaderboard/overall` sums the XP of every cleared node across every course per learner, with a node count, a course count and the top three contributing courses; the standings page opens on it ("All courses combined") and keeps lifetime XP as a second option | 1 integration test (combined 100 from one node, one course, the course named, teacher refused); live: Mira 520/4 nodes, Leo 220/2, Sam 100/1, each attributed to the one course |
| `97fea6d` | Class board: `?cohortId=` on `/courses/{id}/leaderboard`, the board opens to the owning instructor, and the standings page gains a class picker under the course one | 1 integration test (whole course 2 → one class 1, rank restarts at 1, unknown class 404, teacher may read own board); live: instructor's board auto-opened on their course, picking "10B Board" left Leo alone on it |
| `09f4b4c` | Course gating (V8 `membership_required`): a members-only course leaves the catalogue and refuses non-members, while a class code still works; plus `?cohortId=` on the roster and the class picker, and a members-only switch on the classes page | 2 integration tests (gated course hidden + 403 + code still joins + owner-only toggle; roster narrowing 2 → 1 and a foreign class 404); live: switch on → "Members only", switch off restored, roster picker 4 → 1 learner |
| `ead6e99` | Email delivery and address confirmation: `EmailSender` transports (Resend HTTP API, SMTP, log fallback) selected by `EMAIL_PROVIDER`; one `MailService` now serves recovery and verification; V10 adds `users.email_verified` (existing rows migrated true) and `email_verification_tokens`; `POST /auth/verify-email` (public) and `/auth/verify-email/resend` (signed in); a dashboard/studio reminder and a `/verify-email` page | 6 integration tests (hash-only storage and 48-hour window, single use, expired refused, resend supersedes the old link, confirmed account refused, resend throttle) and 7 unit tests (hashing, claim race, expiry, resend rules); live: registered through the browser, saw the reminder, pulled the link from the log, confirmed it on the page, then the reminder disappeared and `/auth/me` reported `emailVerified: true`; an invalid token showed the fresh-link message |

### The deadlines release (14 November 2026)

| Commit | What it added | How it was verified |
|---|---|---|
| `_pending_` | Advisory deadlines and the reminder digest. V11 adds `modules.due_at`, `users.notify_deadlines`, and a `deadline_reminders` ledger keyed by learner, node, kind and due date. `DeadlineStateResolver` is the single clock for `UPCOMING`/`DUE_SOON`/`OVERDUE`/`COMPLETED`/`COMPLETED_LATE`; `DeadlineService` sets, moves, clears and aggregates; `PUT`/`DELETE /courses/{courseId}/modules/{moduleId}/deadline` is owner-or-admin; `GET /me/deadlines` feeds the dashboard; `DeadlineReminderService` and `DeadlineReminderJob` send one digest per learner on the UTC cron; `PATCH /auth/notification-preferences` stores the opt-out. Skill-tree nodes and node details carry `dueAt` and `deadlineState`, and the dashboard panel, map badges, briefing chip and studio Due column all render them | 17 new backend tests: 11 integration (set/move/clear, owner/admin/student permissions, foreign-course 404, overview ordering and course-leave removal, completed-work ordering, late completion, digest send and dedupe, failed-send retry, opt-out round trip, overdue kind) and 8 resolver unit tests (window edges, due-instant boundary, completion win, minimum window); 11 new frontend tests: 7 date/state helpers and 4 panel interactions (ordering, toggle success, provider error, empty state). Full suite: 149 backend tests (56 integration), 48 frontend tests across 10 files, `npm run build` clean |

### The UX pass (17 November 2026)

A role-by-role review of the three journeys (learner, teacher, admin) produced this
batch. Every item was checked in a browser against the running demo, not just in tests.

| Commit | What it fixed | How it was verified |
|---|---|---|
| `_pending_` | Skill-tree geometry: the positioned node is now a plain wrapper, because framer-motion overwrote the centring `translate` on the animated element, and the canvas keeps the exact pixel size the connectors are drawn in instead of stretching to `min-width: 100%` | Live: wrapper measured 754×860 and all six node centres sat 0 px from their connector endpoints |
| `_pending_` | Server health numbers: `TelemetryService` aggregates every `http.server.requests` timer and merges histogram buckets, and `management.metrics.distribution.slo.http.server.requests` supplies explicit bounds. `SimpleMeterRegistry` only fills buckets for explicit bounds, so `percentiles-histogram` alone left p95/p99 empty. A second pass found the histogram window (two minutes by default) rotating away from the all-time request count, which pinned every percentile to the 5 s ceiling; quantiles now use the histogram's own sample count and `expiry.all=365d` keeps samples until restart | 4 unit tests, including one with a mock clock that advances past the old window; live API after 40 requests: `requests=43, p50=25.8 ms, p95=98.5 ms, p99=217.8 ms` (previously `p50=p95=p99=5000`) |
| `_pending_` | Dashboard never states false progress: the header and counters show a dash or "Loading your progress…" until the first answer arrives, instead of "0/0 nodes cleared". The permanent "How XP works" panel is now a disclosure, so the formula no longer holds a block of the page | Live: cold load showed the placeholder, then the real totals; the panel starts collapsed and still opens |
| `_pending_` | Sign-in errors are announced: `role="alert"`, `aria-invalid` and `aria-describedby` on the email field, and focus returns to it when the form fails | Live: a wrong password produced `#login-error` with both ARIA links and focus on `#email` |
| `_pending_` | Dialog keyboard contract in one place: `useDialogFocus` moves focus in, wraps Tab/Shift+Tab, closes on Escape and restores focus to the opener. `ConfirmDialog` and `NodeEditorDialog` both use it, the last native `window.confirm` (resetting a learner's node) is gone, and destructive admin actions plus role changes are confirmed in both directions | 3 hook tests (initial focus, wrap at both ends, Escape + restore); live: Escape closed both dialogs and focus came back to the trigger; the learner reset dialog opens, names the node and its cost, and Cancel leaves progress untouched |
| `_pending_` | Instructor vocabulary and tree authoring: the three links to analytics all read "Where learners stop", "Import and enroll" matches the US spelling used elsewhere, a new node lands in the next slot of a three-column map instead of at (0,0), the two position fields are labelled in words with a "placed automatically" hint, and the disabled delete on a published course is still reachable by keyboard and explains itself in a banner instead of a tooltip | 4 Playwright tests: the delete button takes focus, is `aria-disabled`, and the reason appears; the node form defaults to 90/90 with the hint; the learner reset uses the app dialog; all three analytics links share the phrase. Live screenshot of the delete reason |
| `_pending_` | Studio deadlines are discoverable: an optional due date on the create form (saved through the deadline endpoint after the node exists) and the Due cell is a button that opens the node editor. Quiz rows read "Multiple choice" / "No quiz" instead of a bare dash | Live: set a due date, saw "Nov 20, 2026, 09:00 AM" and `DUE_SOON` from `/modules/{id}`, cleared it again; both labels visible in the module list; the smoke journey also asserts "Pick one answer to continue." is gone once both questions are answered |
| `_pending_` | Class panel wording: the switch is labelled by the state it turns on ("Open to the catalogue") and `aria-checked` follows that label, so it no longer contradicts the summary beside it | Live: toggling changed the copy and the switch together |
| `_pending_` | "Focus next" on the performance page only lists quiz scores below 80%, so a 96% no longer appears as remedial work; the topic toggle says how many it reveals | Live: a 96% topic left the list and the heading stated the threshold |
| `_pending_` | Viva character count reads "412 characters" and only adds "· N left" near the cap, instead of presenting three different limits at once | Live: typed past 80% of the cap and watched the remaining count appear |
| `_pending_` | Admin demo accounts: `GET /admin/demo-password-status` returns the accounts that still exist (a deleted demo account drops out), the panel lists them with role and email, and the card shows uptime, request/error counts and p50/p95/p99 | `AdminServiceTest` gains the deleted-account case; live list matched the seeded students and p99 rendered |
| `_pending_` | "What next" is decided by the server: `GET /me/next` returns the unlocked, unfinished node with the earliest urgency (overdue, then due soon, then date; newest course and tree order break ties) or **204** when nothing is left. The dashboard shows a "Pick up here" card linking to `/courses/{id}?node={nodeId}`, and the skill-tree page opens that node once, clears the parameter, and explains a stale or still-locked id instead of failing silently | 6 unit tests (locked child skipped, overdue sibling wins, nothing left, no enrolment, teacher, archived/unpublished courses), 1 integration test walking root → child → 204, and 2 Playwright tests (card visible with a real href and opening the node; stale id shows the explanation and leaves the URL clean) |
| `_pending_` | Announcements match the action: error banners use `role="alert"` and success banners `role="status"` in the studio, course library, learner detail, admin console and roster import; the skill-tree toast is a live region; the account, recovery and reset forms announce failures; and `/accessibility` now claims only the behaviour those forms actually have. The smoke suite deletes the accounts it creates, and the historical smoke/phase-five accounts were removed | 3 Playwright tests (health card, demo logins list, accessibility sentence); the leaderboard and roster no longer carry smoke rows, and the smoke suite leaves the account count unchanged |
| `_pending_` | The mobile menu's close button: the outside-tap handler ran on `pointerdown` and closed the panel, then the button's `click` toggled it straight back open, so the X looked dead. The toggle button is now excluded from the outside-tap check | 2 Playwright tests at a 390×844 viewport: the X closes the menu and the same button opens it again; tapping the page still closes it |

Totals for the pass: 210 backend tests (58 integration skipped locally without
`IT_DB_URL`), 51 frontend unit tests across 11 files, `npm run build` clean, and
thirteen browser tests across five files (smoke, next node, studio, admin, mobile
menu) passing against the published build.


### The security-hardening pass (4 December 2026)

| Change | Why | Evidence |
|---|---|---|
| `User.passwordHash` is `@JsonIgnore`d | Any future endpoint that returns the entity cannot serialise a BCrypt hash | `UserJsonTest`; removing the annotation makes it fail on the `$2a$10$` value |
| The H2 console is off unless `H2_CONSOLE_ENABLED=true` | A local profile must not publish a database console on the network | `application-h2.properties` (`web-allow-others=false`) |
| Spring Framework pinned to 6.2.19 via `<spring-framework.version>` | CVE-2025-22233, CVE-2025-41242 and CVE-2026-41843 are fixed from 6.2.7, 6.2.10 and 6.2.19; no Boot-line migration needed | `dependency:tree` reports 6.2.19; `mvn -B test` green |

Suite at this point: **276 backend tests across 33 classes** (74 PostgreSQL tests skip
locally without `IT_DB_URL`), **58 frontend tests across 12 files**, **23 Playwright
tests across 6 specs**, and `npm audit --omit=dev` clean.

### The authentication-hardening pass (8 December 2026)

| Change | Why | Evidence |
|---|---|---|
| Sign-up accepts no password | Pre-registration takeover: anyone could sign a victim's address up with a password of their own, and the victim's click on the confirmation link would hand them the account | `RegisterRequest` carries no password and the unconfirmed row holds an unusable hash; `VerifyEmailRequest` is `{token, password}`, so only the link holder installs a credential; `RegistrationPreHijackTest` (4 tests) walks both the takeover and the legitimate path |
| Per-client-address limits on all five public auth paths | The per-email throttles cannot see an attacker cycling fresh addresses; sign-up, confirmation and reset requests cost a BCrypt hash or an email even when refused, and both link redemptions are public | `IpRateLimiter` with `ClientAddresses`, asserted in `AuthController` before any service call: 20 sign-ups, 20 confirmation requests, 20 confirmation redemptions, 20 reset requests and 20 reset redemptions per address per rolling hour (`RATE_LIMIT_*_PER_IP`), each action in its own bucket so one refusal cannot spend another's budget; live: the 21st distinct-email reset request from one address answered 429, and a clean restart answered 202 again |
| Sign-in timing no longer reveals an unknown address | An address with no account was rejected in microseconds, so response time enumerated registered emails | The unknown branch compares the submitted password against a decoy BCrypt hash built at startup, records a failure and throws the same `401 Invalid email or password`; `AuthServiceTest` and two integration tests; measured 0.076 s / 0.083 s (unknown) against 0.077 s / 0.081 s (known, wrong password) |

The client address is `remoteAddr` unless the peer is loopback or private, in which case
the rightmost `X-Forwarded-For` (then `X-Real-IP`) entry is used: the bundled nginx still
yields per-client limits, while a direct public client cannot spoof the header.

Suite after the pass: **303 backend tests** (76 PostgreSQL integration tests, run against
a throwaway `postgres:16-alpine`), 0 failures and nothing skipped; `npm audit --omit=dev`
reports 0 vulnerabilities.

---

## Re-running the audit

```bash
# Backend, including the PostgreSQL suite
cd questlearn-backend
IT_DB_URL=jdbc:postgresql://localhost:5432/questlearn_it \
IT_DB_USER=postgres IT_DB_PASSWORD=... mvn -B verify

# Frontend
cd questlearn-frontend && npm test && npm run build

# Browser smoke suite, with the backend already running on :8091
cd questlearn-frontend && npm run test:e2e

# Production profile smoke test
SPRING_PROFILES_ACTIVE=prod JWT_SECRET=... CORS_ORIGINS=https://example.com \
  mvn spring-boot:run -Dspring-boot.run.arguments=--server.port=8092
curl -s -o /dev/null -w '%{http_code}\n' http://localhost:8092/v3/api-docs   # 404
curl -s http://localhost:8092/api/v1/courses                                  # 401 JSON
```

Lighthouse was run through the in-app browser against `http://localhost:5173/`.

---

## Verdict

For a pilot with one teacher and one class, onboarded by hand, this is ready now: it is
more polished, more accessible and better tested than the average internal LMS, and its
failure modes are contained. A teacher can now run a class inside the product - students
join, the roster shows who is stuck, a click shows why, and the CSV lands in a
gradebook - and can rank that class on its own board.

For a department running a graded term, the remaining blocker is operational
telemetry, not access control or scheduling. A teacher can create a class, share its
code, keep the course out of the catalogue until the class arrives, date the work,
watch the roster, and hand a learner a self-service recovery link. Ship roadmap item
1 next; configure a real mail provider (and turn the digest on) before opening sign-up
to the public.
