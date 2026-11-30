# Test Report: Releases 1 and 2

**Date:** 28 November 2026 · **Scope:** Release 1 (company onboarding) and Release 2 (the ticket office) · **Result:** all tests pass (see §4).

TransitHub is tested at three levels. Each level answers a different question:

| Level | Question it answers | Tools | Where |
|---|---|---|---|
| **Unit** | Is each rule right on its own? | JUnit 5 + AssertJ (backend), Vitest (frontend) | `backend/src/test/**`, `frontend/src/**/*.test.ts` |
| **Integration** | Do the API, the rules and the real PostgreSQL database work together, including security and data isolation? | Spring Boot test + MockMvc against PostgreSQL 18 (`transithub_test`), as the non-owner runtime role | `backend/src/test/**` (`*IntegrationTest`) |
| **System** | Does the whole running product work for real people: sign-in service, backend, database, email? | Python script driving the live stack over HTTP | `scripts/system-test/system_test.py` |

## 1. Unit tests

Pure rules, no database or Spring context; each runs in milliseconds.

| Area | Test | What is proven |
|---|---|---|
| Money | `KwachaTest` | Kwacha ↔ ngwee conversion; fractions of a ngwee and negative amounts refused; round trips exact (no floating point) |
| Refund policy | `RefundBandsTest` | Bands by hours before departure: exactly 24 h → 100 %, 1 minute short → 50 %, under 2 h → 0 %, after departure → 0 %; band order irrelevant; shares round **down** to the ngwee |
| Seat layouts | `SeatLayoutTest` | 2+2, 2+3 and 1+2 layouts give the right seat counts; malformed rows (`-AB`, `A--B`, `AB_CD` …) and oversize buses refused |
| Passenger messages | `TicketMessagesTest` | SMS ticket has reference, journey, seat, price and **Zambia time** (not UTC), within 160 characters; trip-cancelled and unused-account messages |
| Roles | `RoleTest` | Agents can sell but never approve refunds or confirm cash-ups; company roles are exactly the Release 2 set |
| Identity, security, storage | `AccessTokenValidatorsTest`, `CsrfExemptionTest`, `UuidV7Test`, `EncryptedLocalFileStorageTest`, `GlobalExceptionHandlerTest`, `SubmissionRateLimiterTest`, `CompanyRegistrationTest`, `RegistrationSyncServiceTest` | Token checks, CSRF, time-ordered ids, AES-GCM file encryption, error codes, rate limiting, registration aggregate rules |
| Architecture | `ModuleBoundariesTest` | Modules talk only through each other's public package; the shared kernel knows no business module |
| Frontend | `src/lib/ticketing.test.ts` (8 tests) | Seat numbering for 2+2 / 1+2 / 2+3 buses (every seat exactly once), kwacha display, Zambia time and date whatever the device's time zone, all stop pairs of a route, free-seat count |

## 2. Integration tests

Each test starts the application and talks to it through its HTTP API, with signed tokens for each role, against a real PostgreSQL database in which row-level security is active.

**Release 1:** sign-up and applicant scope, capture, evidence and signatures, offline sync with conflicts and quarantine, submission and duplicate flags, verification and registry checks, decision and company establishment, invitations, staff management, notifications, account closure, and the automated Release 1 demo script (`ReleaseOneDemoScriptTest`).

**Release 2:**

| Test | What is proven |
|---|---|
| `CompanyStaffIntegrationTest` | The Company Administrator adds staff who can act from their next request; platform roles can't be given; agents can't manage staff; another company's staff are invisible and untouchable; the last administrator keeps the role; existing accounts are reused |
| `NetworkIntegrationTest` | Stops, routes, bus types, buses, offices; route rules; duplicate registrations refused in plain words; agents look but don't change; one company can't use another's stops |
| `TripIntegrationTest`, `TripGenerationIntegrationTest` | Timetables create 30 days of trips on the chosen days, never twice; the nightly job refills every company; extra trips, bus assignment, cancellation, ending a timetable |
| `SalesIntegrationTest` | Counter sales, segment selling (one seat sold for two non-overlapping stretches), seat map per stretch, child fares, shift totals; **two agents selling the same seat at the same moment: exactly one succeeds**; a smaller bus can't replace one with sold seats; passengers told when a trip is cancelled |
| `TicketOfficeEdgeCasesIntegrationTest` | A retried sale after a network drop sells once (idempotency); refused refunds need a reason and can't be paid; manual receipts entered once and counted on the shift; closed shifts can't sell; cancelled-trip passengers can't board; NRC/passport required where the company says so; future fares don't change today's price |
| `ReleaseTwoIsolationIntegrationTest` | For **all 13 Release 2 tables**, a company sees none of another company's rows even with unfiltered SQL, changes none, can't insert into another company, and nothing can be deleted |
| `ReleaseTwoDemoScriptTest` | The Release 2 demo script (spec §1) end to end, plus "nobody approves their own refund or checks their own cash" |
| `TenantIsolationSchemaTest` | Every table has row-level security; the runtime role owns nothing and can't bypass it |

## 3. System test

`scripts/system-test/system_test.py` runs against the real stack (Keycloak, backend, PostgreSQL, Mailpit) with real sign-ins. Development only: it uses the Keycloak admin account to stand in for steps a person does in a browser (choosing a password, scanning the authenticator code).

It checks, in order: the stack is up and refuses requests without a token; a bus company owner signs up, applies, uploads documents (a disguised non-PDF is refused), signs and submits; a Compliance Officer is blocked from approving early, records PACRA and RTSA, accepts the documents and approves; a `TH-ZM-` code is issued and an authenticator is required; the new administrator adds four staff whose set-up emails arrive in Mailpit; the operations manager builds the network, fares, refund policy and timetable (about 30 trips appear); the agent sells by MoMo (a retried sale returns the same ticket), sells one seat for two stretches, is refused a taken seat and a reused MoMo ID; a refund is approved by the supervisor (not the agent) and paid; the conductor boards; the cash-up matches; a cancelled trip's passenger is moved free; and a person from another company sees nothing.

**How to run** (with Keycloak, Mailpit and the backend running, the backend started with `OIDC_CLIENT_IDS=transithub-backoffice,transithub-dev-cli`):

```powershell
python scripts\system-test\system_test.py
```

## 4. Results

| Level | Tests | Passed | Failed |
|---|---|---|---|
| Backend unit + integration (`cd backend; .\mvnw test`) | 313 (49 classes) | 313 | 0 |
| Frontend unit (`cd frontend; npm.cmd test`) | 8 | 8 | 0 |
| System (`python scripts\system-test\system_test.py`) | 87 checks | 87 | 0 |

CI runs the backend tests (with PostgreSQL 18) and the frontend unit tests and build on every pull request and every push to `main`. The system test needs a running Keycloak, so it is run by hand before a demo or release.

## 5. Not covered yet

- **Browser (end-to-end UI) tests**: screens are checked by hand; automating them (for example with Playwright) is the next step.
- **Load and performance**: no load test yet. The seat constraint has been tested under concurrency (two simultaneous sales), not under heavy traffic.
- **Offline field capture on a real tablet**: the device trial (#8) is still open.
- **SMS delivery**: messages are generated and tested, but only logged until a cleared Zambian SMS provider is chosen (#3).
