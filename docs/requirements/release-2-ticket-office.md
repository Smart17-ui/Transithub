# Release 2: The Ticket Office

**Status:** **Approved for build** by the product owner (28 November 2026), including assumptions A1–A5.
**Basis:** R-36 (ticket office first, marketplace second), R-20 (segment selling), R-42 (fares), R-44 (offline policy), BP-03 decisions A–K, and the Release 2 decisions R2-1 to R2-12 in the [decision log](../engineering/recommendations.md) (28 November 2026). BP-03 has no official rule IDs yet; criteria below are numbered `AC-R2-…` and will cite `BR-BKG-nnn` once those are assigned (never back-dated).

## 1. Goal

An approved bus company runs its ticket office on TransitHub: it sets up its staff, stops, routes, buses, fares and timetable; agents sell numbered seats at the counter for cash or mobile money and print tickets; conductors board passengers; supervisors approve refunds and check each agent's cash at the end of the shift.

No passenger accounts, no public booking site and no commission: every user is a signed-in member of the company's staff. The marketplace (Release 3) adds a new sales channel on the **same** booking, seat and payment core.

### Demo script (the definition of done for Release 2)

Kafue Express Coaches (`TH-ZM-000007`) was approved in Release 1; Mutale Phiri is its Company Administrator.

1. **Staff.** Mutale adds Peter (Operations Manager), Joseph (Ticket Agent), Grace (Ticket Supervisor) and Moses (Conductor). Each receives a set-up message and signs in.
2. **Network.** Peter adds the stops Lusaka Intercity, Mazabuka, Choma and Livingstone; the route *Lusaka–Livingstone* through them with minutes from departure; the bus type *Coach 2+2, 15 rows* (60 seats); the bus `ABC 1234`; and the ticket offices *Intercity* (Lusaka) and *Livingstone*.
3. **Fares.** Adult K250 Lusaka–Livingstone, K120 Lusaka–Mazabuka, K150 Mazabuka–Livingstone, and so on for each pair; child fares; valid from today.
4. **Timetable.** Daily at 06:00 and 14:00. TransitHub creates the trips for the next 30 days. Peter assigns `ABC 1234` to tomorrow's 06:00.
5. **Sale.** Joseph opens his shift at Intercity. Mary Banda buys seat 3, Lusaka→Livingstone, K250, paying with MTN MoMo; Joseph records the transaction ID. He prints her ticket (`TKT-2026-000001`).
6. **Segment selling.** Joseph sells seat 7 Lusaka→Mazabuka to John (cash K120) and the same seat 7 Mazabuka→Livingstone to Ruth (cash K150). Selling seat 3 Lusaka→Choma is refused: it is taken for that stretch.
7. **Refund.** John cancels the day before. By Kafue Express's policy (full refund 24 h or more before departure) he is due K120. Joseph requests it; Grace approves; Joseph pays cash. Seat 7 Lusaka→Mazabuka is on sale again.
8. **Boarding.** At 05:45 Moses opens the trip on his phone and ticks Mary and Ruth as boarded; John's cancelled ticket shows as cancelled. A printable manifest exists for no signal.
9. **Cash-up.** Joseph closes his shift: TransitHub expects K270 cash in − K120 paid out = **K150 cash** and one MoMo reference for K250. He declares K150; Grace confirms; the shift is closed with no difference.
10. **Trip cancelled.** The 14:00 bus breaks down. Peter cancels that trip with a reason; its passengers are notified and listed as *to be resolved*; one is moved to the next day free of charge, another gets a full refund.

## 2. Scope

| In Release 2 | Not in Release 2 |
|---|---|
| Company staff management by the Company Administrator, company roles (R2-9) | Company-defined custom roles |
| Stops, routes (ordered stops with minutes from departure), bus types with seat layouts, buses, ticket offices (R2-10) | Vehicle maintenance, drivers' hours, fuel |
| Fare table per stop pair, adult and child, valid-from dates (R2-5) | Promotions, discounts, seasonal pricing rules, second approval |
| Timetables creating trips 30 days ahead; extra trips; trip cancellation; bus assignment (R2-4) | Driver assignment and rostering (BP-04) |
| Counter sales: seat map, segment selling, cash or recorded mobile-money reference (R2-1, R2-2) | Payment-API integration (MTN/Airtel prompts): Release 3 |
| Printed ticket; SMS ticket logged until an SMS provider is cleared (R2-3) | QR codes, e-tickets, WhatsApp |
| Cancellation with the company's refund policy and supervisor approval (R2-6) | Ticket changes for a fee, partial-journey changes |
| Trip cancelled by the company: notify, move free or full refund (R2-12) | Automatic rebooking |
| Boarding list on the conductor's phone; printable manifest (R2-8) | Offline boarding app, ticket scanning |
| Shifts and cash-up with supervisor confirmation (R2-7) | Bank deposits, accounting entries (BP-09) |
| Office down: numbered manual receipts, back-capture (R-44) | Offline seat blocks |
| Sales and cash-up reports per office and agent | Cross-company reporting (BP-11) |

**Assumptions (defaults; say if any is wrong):**
- **A1.** No unpaid reservations at the counter: a seat is held only while the agent completes the sale (a few minutes), and the ticket exists only once paid. This matches BP-03 decision "a reservation is not a purchase".
- **A2.** Prices are in kwacha (ZMW), stored to the ngwee.
- **A3.** Sales close at departure time; the conductor can still board passengers until the trip is marked departed.
- **A4.** A child ticket still takes a seat; infants on a lap are not ticketed in Release 2.
- **A5.** A trip's bus type decides its seat map. Changing the bus to a different type is refused once any seat is sold that the new layout lacks.

## 3. Roles and permissions (company scope)

All roles are company-scoped (the company is the tenant; Release 1 isolation applies: application checks plus PostgreSQL row-level security).

| Role | May |
|---|---|
| Company Administrator (exists) | Add staff, grant and remove company roles, disable staff; everything an Operations Manager may do |
| Operations Manager | Stops, routes, bus types, buses, offices, fares, refund policy, timetables, trips (extra, cancel, assign bus); view sales |
| Ticket Agent | Open and close own shift; sell; print and resend tickets; cancel a ticket and request a refund; record manual-receipt back-capture |
| Ticket Supervisor | Approve or refuse refunds; confirm cash-ups; view all shifts and sales of the company |
| Conductor | View trips' boarding lists; mark passengers boarded or no-show; print a manifest |

**Separation of duties:** nobody confirms their own cash-up or approves their own refund request.

## 4. Lifecycles

- **Trip:** `Scheduled → Departed → Completed`, or `Scheduled → Cancelled`.
- **Ticket:** `Issued → Boarded`, `Issued → No-show` (after departure), `Issued → Cancelled` (refund pending → refunded or refused), `Issued → Moved` (replaced by a ticket on another trip).
- **Shift:** `Open → Closing (declared) → Closed (confirmed)`.
- **Refund:** `Requested → Approved → Paid`, or `Requested → Refused`.

All changes go through commands with checks, history and audit events (ADR-0006, ADR-0008); retries are idempotent (ADR-0007).

## 5. Acceptance criteria

### 5.1 Company staff (R2-9)
- **AC-R2-STF-01** The Company Administrator adds a person by email (phone when SMS is live) with one or more company roles; a sign-in account is created or reused (SS-15) and a set-up message is sent. Audited.
- **AC-R2-STF-02** They can grant and remove roles (reason required for removal) and disable a person. Nobody changes their own access; the last active Company Administrator cannot lose the role.
- **AC-R2-STF-03** Staff of one company never see or act on another company's data (cross-tenant tests for every new endpoint).

### 5.2 Network and fleet
- **AC-R2-NET-01** Stops have a name and town; a route is an ordered list of at least two stops with minutes from departure, strictly increasing.
- **AC-R2-NET-02** A bus type has a seat layout (rows × seat letters, with gaps allowed) giving numbered seats; a bus has a registration number (unique in the company), a bus type and an active flag.
- **AC-R2-NET-03** A ticket office has a name and a stop. A route or stop in use by a future trip cannot be removed; it can be retired.

### 5.3 Fares and refund policy (R2-5, R2-6)
- **AC-R2-FAR-01** A fare exists per route and ordered stop pair, for adult and child, with a valid-from date. The fare used is the latest valid one at the time of sale; a sale is refused when no fare applies.
- **AC-R2-FAR-02** The ticket stores the price charged; later fare changes never alter issued tickets.
- **AC-R2-FAR-03** The company sets its refund policy as bands by hours before departure (e.g. ≥ 24 h: 100%, ≥ 2 h: 50%, otherwise 0%).

### 5.4 Timetables and trips (R2-4)
- **AC-R2-TRP-01** A timetable entry (route, departure time, days of the week, bus type, valid-from/until) creates trips for the next 30 days; a daily job keeps the horizon at 30 days; running it twice creates nothing twice.
- **AC-R2-TRP-02** The manager can add an extra trip, assign or change the bus (A5), and cancel a trip with a reason.
- **AC-R2-TRP-03** Changing a timetable affects only trips with no tickets sold; trips with sales are left for the manager to handle.

### 5.5 Selling (R2-1, R2-2, R2-11)
- **AC-R2-SAL-01** Only an agent with an open shift sells; the shift's office is recorded on each sale.
- **AC-R2-SAL-02** The seat map shows each seat as free or taken **for the passenger's stretch** (from-stop to to-stop). Two sales of the same seat with overlapping stretches can never both succeed, even at the same moment (database constraint).
- **AC-R2-SAL-03** A sale records passenger name and phone (name only for a child with an adult; ID number when the company requires it on that route), fare type, price, and payment: cash, or MTN MoMo / Airtel Money with the transaction reference (required, unique per company).
- **AC-R2-SAL-04** The ticket gets a readable reference `TKT-YYYY-nnnnnn`; a printable ticket page shows company, trip, stretch, seat, passenger, price, payment and reference. An SMS ticket is queued (logged until a provider is cleared).
- **AC-R2-SAL-05** Sales close at departure (A3). Selling on a cancelled trip is refused.

### 5.6 Cancellation and refunds (R2-6, R2-12)
- **AC-R2-REF-01** An agent cancels a ticket; the seat is free for that stretch at once. The refund due follows the company's policy at the time of cancellation and is shown before confirming.
- **AC-R2-REF-02** A refund needs a Ticket Supervisor's approval (not the requester). It is then paid in cash from the agent's shift or to mobile money with a reference.
- **AC-R2-REF-03** When the company cancels a trip, every passenger is notified, the trip's tickets appear on a *to be resolved* list, and each can be moved to another trip (no charge) or refunded in full regardless of policy.

### 5.7 Boarding (R2-8)
- **AC-R2-BRD-01** The conductor sees a trip's passengers by seat and stop, with status; marks each boarded; searches by ticket reference. Marking is idempotent.
- **AC-R2-BRD-02** After the trip is marked departed, unboarded tickets become no-shows.
- **AC-R2-BRD-03** A printable manifest lists all passengers by seat and stretch.

### 5.8 Shifts and cash-up (R2-7, R-44)
- **AC-R2-CSH-01** An agent opens a shift at one office (one open shift per agent).
- **AC-R2-CSH-02** On closing, TransitHub shows expected cash (cash sales − cash refunds) and the mobile-money references with totals; the agent declares counted cash.
- **AC-R2-CSH-03** A Ticket Supervisor (not the agent) confirms; any difference is recorded with a reason. A closed shift cannot change.
- **AC-R2-CSH-04** When the office was offline, the agent back-captures each numbered manual receipt as a sale with its receipt number; a seat already sold is flagged to the supervisor instead of being double-sold.

### 5.9 Cross-cutting
- Every command audited; optimistic locking; idempotent retries; problem codes on every error; plain-language screens for counter staff.

## 6. Build order (each step ends with working, tested code)

1. **2a Company staff:** company roles and permissions; Company Administrator staff management (API and screen).
2. **2b Network and fleet:** new `operations` module: stops, routes, bus types and layouts, buses, offices (API and screens).
3. **2c Fares, policy, timetable, trips:** fare table, refund policy, timetables, trip generation job, trip commands.
4. **2d Selling:** new `ticketing` module: shifts, seat availability, sale with the seat-overlap constraint, ticket page and SMS queue.
5. **2e Cancellations and refunds**, including trips cancelled by the company.
6. **2f Boarding and manifest.**
7. **2g Cash-up and back-capture.**
8. **2h Demo script test** (the §1 story automated end to end) and a live run.

## 7. Open points for later releases
Payment-API integration and e-tickets (Release 3); offline seat blocks (R-44, later); driver assignment (BP-04); accounting entries and bank deposits (BP-09); cross-company reporting (BP-11).

## 8. Build progress (29 November 2026, overnight)

All build steps 2a–2h are in place; 271 backend tests green, including `ReleaseTwoDemoScriptTest` (the §1 story, steps 3–10).

- **2a** Company staff: roles Operations Manager, Ticket Agent, Ticket Supervisor, Conductor; `/api/v1/company/staff`; V20 lets a company write only its own role assignments; `app_ensure_user` finds or creates a sign-in user without exposing other accounts. Removing someone from a company revokes that company's roles only (they may work elsewhere). Screen: *Your staff*.
- **2b** Network and fleet (`operations` module, V21): stops, routes (fixed stop order; retire and re-create to change), bus types (`AB-CD` row layouts), buses, ticket offices; per-route "passengers give NRC or passport". Screen: *Routes and buses*.
- **2c** Timetables and trips (V22): trips 30 days ahead (nightly job, never duplicated), extra trips, bus assignment (refused if the bus lacks a sold seat, A5), cancellation, ending a timetable (cancels its future trips without tickets). Screen: *Timetable and trips*.
- **2d** Selling (`ticketing` module, V23): fares per stop pair (adult, child, valid-from; insert-only), refund policy bands, shifts per office, seat map per stretch, sale with cash or MoMo/Airtel transaction ID (unique per company), `TKT-YYYY-nnnnnn`, printable ticket, SMS queued (logged until a provider is cleared). **A PostgreSQL exclusion constraint makes overlapping sales of one seat impossible**, tested with two agents at once. Screens: *Counter*, *Fares and refunds*, ticket page.
- **2e** Cancellation and refunds: refund by policy (or full when the company cancelled the trip), supervisor approval (never own request), payment in cash from the shift or by mobile money; passengers of cancelled trips are listed to move free (same route and stretch) or refund in full.
- **2f** Boarding: conductor list with search, "On board" (idempotent), printable manifest, "Bus has left" turns unboarded tickets into no-shows. Screen: *Boarding*.
- **2g** Cash-up and back-capture: blind count declared by the agent, expected = cash sales − cash refunds, MoMo references listed for the supervisor, confirmation by another person with a reason for any difference; manual receipts entered on the shift (a seat sold meanwhile is refused, so the agent picks another). Screen: *Supervisor*.

Known limits to revisit: back-capture only for trips not yet departed; refund "basis" for a moved ticket follows its new trip; SMS sending waits for a cleared Zambian provider (#3).

## 9. Amendments after the Release 3 walkthrough (30 November 2026)

- **R2-13 Departure not recorded.** Two hours after departure time, a trip still *Scheduled* is marked *Departed* by TransitHub: tickets not boarded become no-shows (as when the conductor presses Depart), the trip carries the note "departure not recorded by the conductor", and the Operations Manager sees it. Before that, the conductor can still board late passengers and press Depart. Sales and cancellations already stop at departure time.
- **R2-14 Shift not closed.** An agent can't sell, pay refunds or back-capture on a shift opened on an earlier day (Zambia time). They must close it first by counting the drawer. Shifts open for more than 12 hours show as *overdue* on the supervisor's desk and the Overview. A Ticket Supervisor may close an absent agent's shift on their behalf: the supervisor counts and declares the cash and gives a reason. This is recorded, can't be done on the supervisor's own shift. The cash-up is then confirmed by **someone other than the supervisor who counted it**: another Ticket Supervisor, or the Company Administrator (product owner, 30 November 2026), so a company with only one supervisor isn't stuck.

