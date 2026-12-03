# Release 3: Online Booking (the marketplace)

**Status:** **Approved for build** by the product owner (30 November 2026), including assumptions B1–B6.
**Basis:** R-36 (ticket office first, marketplace second), R-37 (guest booking), R-38 (confirm only on confirmed payment; design for slow mobile money), R-40 (marketplace as a platform read model; bookings stay with the company), R-41 (sales channel and commission snapshot), R-21 (payment and SMS behind adapters; MTN MoMo and Airtel Money first), BP-03 decisions A–L, Release 2 (same trips, seats, fares and refund policy), and the Release 3 decisions R3-1 to R3-12 in the [decision log](../engineering/recommendations.md) (30 November 2026). BP-03 has no official rule IDs yet, so the criteria below are numbered `AC-R3-…`. They will cite `BR-BKG-nnn` once those IDs are assigned (never back-dated).

## 1. Goal

A passenger anywhere in Zambia finds a bus on TransitHub, picks a seat and pays from their phone with MTN MoMo or Airtel Money. They get the ticket straight away by SMS and a secure link. No account and no visit to a ticket office are needed. Online and counter sales share **one** set of seats (BP-03 B and C). The money goes to the bus company's own verified account (K). TransitHub records its commission on each online ticket and bills it monthly.

Release 3 is for **guests**. Passenger accounts ("My trips") follow in Release 3.1 (R3-10).

### Demo script (the definition of done for Release 3)

Kafue Express Coaches runs its ticket office on TransitHub (Release 2). Mutale Phiri is its Company Administrator, Grace is its Ticket Supervisor and Joseph is a Ticket Agent. Ruth is a TransitHub Compliance Officer.

1. **Payout account.** Mutale adds the company's MTN MoMo merchant account, which is in Kafue Express's name. Ruth checks it against the company's records and verifies it.
2. **Online sales on.** Mutale switches online sales on and keeps the default cut-off of 1 hour before departure. The commission is the default 5%.
3. **Search.** Mary Banda, in Kitwe, opens TransitHub on her phone and searches *Lusaka → Livingstone, tomorrow*. Kafue Express's 06:00 and 14:00 buses appear, with fares and free seats. Seats sold at the counter are already shown as taken.
4. **Hold.** Mary chooses the 06:00 bus and seats 14 and 15 for herself and her son. She enters names (adult and child) and one phone number. The seats are held for 10 minutes, with a countdown. Joseph, at the counter, now sees seats 14 and 15 as taken.
5. **Pay.** Mary chooses MTN MoMo and confirms her number. The payment request goes out (to the test provider in Release 3). TransitHub shows *Approve the payment on your phone*.
6. **Ticket.** The payment is confirmed. TransitHub issues two tickets (channel **online**), records a commission of 5% of K370 (adult K250 plus child K120), which is K18.50, and shows the tickets with a reference. An SMS is sent with the reference and a secure link (logged until an SMS provider is cleared).
7. **Late payment.** Peter's hold on seat 20 expires. Joseph sells seat 20 at the counter, and then Peter's payment arrives. TransitHub moves Peter to free seat 21 and tells him by SMS. On a full bus he would get an automatic full refund instead.
8. **Name change.** Mary misspelt her own surname. She opens *Manage booking*, enters her reference and phone number, receives an SMS code, and corrects the name. The ticket keeps its seat, and the old name stays in the ticket's history.
9. **Cancel online.** Peter cancels two days ahead. TransitHub shows K250 due under the company's policy. Grace approves the refund, and Joseph pays it back to Peter's MoMo number and records the transaction ID. The commission on Peter's ticket is reversed.
10. **Boarding and reports.** Moses's boarding list shows the online passengers with the others. The company report splits takings into counter and online. The monthly statement shows the commission due to TransitHub.

## 2. Scope

| In Release 3 | Not in Release 3 |
|---|---|
| Public search across companies: from town, to town, date; trips with fares and free seats (R-40) | Search by price or operator rating; maps |
| Seat map and hold of up to **6 seats** for **10 minutes** (R3-2, R3-4) | Unpaid reservations beyond checkout (BP-03 C) |
| Payment through a **payment adapter**, with a **test provider** that behaves like mobile money (R3-1) | A live MTN/Airtel/aggregator contract (plugs in later, when one exists) |
| Ticket on confirmed payment only (D, F); secure ticket link; SMS logged until a provider is cleared (L) | Email tickets (needs a cleared email provider for passengers), PDF download, QR scanning |
| Late payment: another free seat, else automatic full refund (R3-3) | Waiting lists |
| Guest *Manage booking* with reference + phone + SMS code (J): view, cancel, name change (R3-6, R3-12) | Passenger accounts and *My trips* (Release 3.1, R3-10) |
| Online cancellation under the company's refund policy, supervisor approval, paid back to the same number (R3-6) | Automatic refund payouts through the provider's API |
| Company opt-in, verified payout account, online cut-off setting (R3-5, R3-8) | Per-route or per-trip online quotas |
| Commission recorded per online ticket, reversed on refund; monthly statement (R3-7, R3-9) | Invoicing, payment of commission, accounting entries (BP-09) |
| Duplicate-booking warning (R3-11) | Automatic blocking of duplicates |
| Counter and online in the same reports, split by channel | Cross-company analytics (BP-11) |

**Assumptions (defaults; say if any is wrong):**
- **B1.** The passenger pays the normal fare, the same as at the counter, with no booking fee (R3-9).
- **B2.** One phone number per booking (for SMS, the code and refunds). Each passenger has a name. An ID number is required where the route requires it (Release 2), and children are listed by name only.
- **B3.** A booking belongs to one trip and one stretch (boarding and drop-off stops). Return journeys are two bookings.
- **B4.** To stop seat hoarding, one phone number may hold at most 2 unpaid bookings at a time. Holds are also limited per device and network address.
- **B5.** A name change keeps the fare type. Changing between adult and child is a cancellation and a new booking.
- **B6.** The marketplace shows only trips that are **scheduled**, open for online sale (before the cut-off) and on a route with fares.

## 3. Roles and permissions

| Who | May |
|---|---|
| Guest passenger (no sign-in) | Search; hold seats; pay; view a booking through its secure link; *Manage booking* after an SMS code: cancel, name change |
| Company Administrator | Add and change the company's payout account; switch online sales on and off; set the online cut-off (30 minutes to 3 hours, default 1 hour) |
| Ticket Supervisor (exists) | Approve or refuse online cancellations' refunds (as at the counter) |
| Ticket Agent (exists) | Pay approved refunds back to the passenger's number and record the reference; see online tickets in lists |
| Operations Manager, Conductor (exist) | As in Release 2; online tickets appear on trips, manifests and boarding lists |
| Compliance Officer (TransitHub) | Verify or reject a company's payout account (K) |
| Platform Administrator (TransitHub) | Set a company's commission rate (default 5%); see commission statements |

**Separation of duties:** whoever adds a payout account cannot verify it. Release 2's rules still apply: nobody approves their own refund request, and an online passenger's cancellation request counts as made by the passenger.

## 4. Lifecycles

- **Booking:** `Held → Paying → Paid (tickets issued)`, `Held/Paying → Expired` (no payment in time), `Paying → Failed` (declined). A payment that is confirmed after expiry follows R3-3: `Paid` on another seat, or `Refund due`.
- **Payment:** `Requested → Confirmed`, or `Requested → Declined`, or `Requested → Timed out`. *Pending* is never treated as paid (D).
- **Ticket:** as in Release 2, plus the channel (`COUNTER` or `ONLINE`) and a name-change history.
- **Payout account:** `Submitted → Verified`, or `Submitted → Rejected` (with a reason). Changing it starts again at `Submitted`, and online sales pause until it is verified.
- **Commission entry:** `Recorded` on sale, then `Reversed` on refund. It is never deleted.

## 5. Acceptance criteria

### 5.1 Company set-up (R3-5, R3-8, K)
- AC-R3-SET-01: The Company Administrator adds a payout account (MTN MoMo, Airtel Money or bank), with the holder's name, which must be the company or one of its directors. It is `Submitted` until a Compliance Officer verifies it.
- AC-R3-SET-02: Online sales can be switched on only with a verified payout account. Changing the account pauses online sales until the new one is verified.
- AC-R3-SET-03: The online cut-off is set by the company (30–180 minutes, default 60). Platform staff set the commission rate (default 5%). Both changes are audited.

### 5.2 Search and seats (B, C, R3-2, R3-4)
- AC-R3-SRC-01: Anyone, without signing in, can search by from town, to town and date. The results are trips of listed companies serving that stretch, with departure and arrival times, the fare and the number of free seats for that stretch.
- AC-R3-SRC-02: Free seats are the same seats the counter sees. Seats sold at the counter or held online are taken for that stretch.
- AC-R3-HLD-01: A hold of 1–6 seats lasts 10 minutes. Held seats can't be sold by anyone else, online or at the counter. When the time runs out they are released automatically.
- AC-R3-HLD-02: The rule in B4 limits how many bookings may be held at once. Search and hold requests are rate-limited.

### 5.3 Payment and tickets (D, F, L, R3-1, R3-3)
- AC-R3-PAY-01: Payment goes through the payment adapter. Release 3's test provider can approve, decline, answer slowly or never answer.
- AC-R3-PAY-02: Tickets are issued only when the provider confirms the payment. A provider message is accepted only if it is genuine (signed or checked back with the provider) and matches the booking's amount and number. A repeated message changes nothing.
- AC-R3-PAY-03: A payment confirmed after the hold expired gets other free seats on the same stretch if there are any, and the passenger is told. Otherwise a full refund is created automatically, and no money is ever left without a ticket or a refund.
- AC-R3-TKT-01: Each ticket records the channel `ONLINE`, the booking reference and the payment reference. The passenger gets an SMS with the reference and a secure link. The link shows the tickets but no more personal data than the passenger entered.
- AC-R3-DUP-01: Before paying, a passenger with a paid booking on the same trip under the same phone number is warned and shown its reference. They may continue (R3-11).

### 5.4 Manage booking (J, G, H, R3-6, R3-12)
- AC-R3-MNG-01: The booking reference plus phone number triggers a one-time SMS code (6 digits, valid 10 minutes, a few attempts). Only with the code can the passenger cancel or change names.
- AC-R3-MNG-02: Cancellation shows the refund due under the company's policy first. Confirming it frees the seat, creates a refund request for the supervisor, and later the agent pays it to the same number. The commission is reversed when the refund is paid.
- AC-R3-MNG-03: A name change is allowed until the online cut-off, keeps the seat and the fare type, and is kept in the ticket's history. Where the route requires an ID, the new ID is required too.

### 5.5 Commission and reports (I, R3-7, R3-9)
- AC-R3-COM-01: Each online ticket records a commission from the company's rate at the time of sale (a snapshot). Counter tickets record none.
- AC-R3-COM-02: The company and TransitHub see a monthly statement: online tickets, takings, commission and reversals, net commission due.
- AC-R3-RPT-01: The Release 2 reports split tickets and takings by channel.

### 5.5a Protecting the money (R3-13, R3-14; product owner, 30 November 2026)
- AC-R3-SEC-01: A payment request names the company's **currently verified** payout account and records which one; nothing from the passenger's browser can change the destination or the amount (amounts come from the fares held with the booking).
- AC-R3-SEC-02: A payment counts only when TransitHub has asked the provider itself and the answer matches the amount and our reference; a booking can have at most one confirmed payment, and its tickets are issued once.
- AC-R3-SEC-03: Changing the payout account alerts every Company Administrator and the company's primary contact at once (R3-13). A Compliance Officer verifies only after phoning the company on the number from its approved application, recording who confirmed it.
- AC-R3-SEC-04: An online refund is paid only back to the number that paid, on the same network; no cash refunds of online tickets (R3-14).
- AC-R3-SEC-06: Passengers pay with MTN MoMo, Airtel Money or Zamtel Money (R3-15); the counter, payout accounts and refunds accept all three.
- AC-R3-SEC-05: The test payment provider runs only where development or test settings switch it on, and refuses to start in production; provider keys live in environment variables, never in the code.

### 5.6 Cross-cutting
- Personal data stays in Zambia (ADR-0017). The SMS provider for codes and tickets must be cleared before go-live (checklist #3), and SMS is logged until then.
- Public endpoints are rate-limited and expose no staff or company-internal data. Bookings stay company data under row-level security (R-40). Public search reads a marketplace view.
- Every state change is audited and every retry is idempotent (ADR-0006, ADR-0007, ADR-0008).

## 6. Build order (each step ends with working, tested code)

1. **3a Set-up:** payout accounts with verification, the online sales switch, the cut-off, and the commission rate.
2. **3b Marketplace search:** a public read model of listed companies' sellable trips, and the public search API and page.
3. **3c Holds:** bookings with held seats in the same seat constraint as tickets. Holds expire on time, and the counter sees them as taken.
4. **3d Payments:** the payment adapter and test provider, confirmation, issuing tickets, and the late-payment rule.
5. **3e Tickets to the passenger:** the secure ticket link, the SMS (logged) and the duplicate warning.
6. **3f Manage booking:** the SMS code, cancellation with supervisor refund, and name change.
7. **3g Commission and reports:** commission entries, reversals, the monthly statement, and the channel split in reports.
8. **3h Demo test:** `ReleaseThreeDemoScriptTest` following §1, then a live run in the browser.

## 7. Open points for later releases

Passenger accounts and *My trips* (Release 3.1). A live payment provider contract and automatic refund payouts. Email tickets and QR boarding checks (R-39). Commission invoicing and settlement (BP-09). USSD and feature-phone booking (R-43). Ticket transfers between companies, and waiting lists.

## 8. Build progress

- **3a Set-up (30 November 2026): done.** Migration V24 adds payout accounts, online-sales settings and commission rates, with row-level security. There are new permissions `online-sales.manage` (Company Administrator), `payout.verify` (Compliance Officer) and `commission.manage` (Platform Administrator). The `marketplace` module's `OnlineSalesSetupService` covers: a new account replaces the old one and pauses online sales until it is verified; a rejection needs a reason; whoever added an account cannot verify it; MTN and Airtel numbers are checked by prefix. Onboarding exposes `CompanyRecords`, so officers see the company's legal name and directors beside the account. Emails go to the officers (`payout.submitted`) and to the person who added the account (`payout.verified` / `payout.rejected`). New screens: *Online sales* (company), *Payout accounts* (Compliance Officer) and *Commission rates* (Platform Administrator). Tests: `OnlineSalesSetupIntegrationTest`.
- **3b Marketplace search (30 November 2026): done.** Migration V25 adds the public read model (`marketplace_trip`, `_trip_stop`, `_fare`, `_seat_use`, with no passenger data). V26 gives it row-level security: anyone reads, only the platform-scope publisher writes. `MarketplacePublisher` rebuilds it every 60 seconds (`transithub.marketplace.publish-interval`) from listed companies' scheduled trips that are still before their cut-off and have today's adult fare for the stretch. `GET /api/v1/public/towns` and `GET /api/v1/public/trips?from&to&date` need no sign-in and are rate-limited per address (`SlidingWindowRateLimiter` in shared). The public *Find a bus* page (`/find-a-bus`) is linked from the header, footer and home page. Its "Choose seats" button reads *Booking opens soon* until 3c–3d. Tests: `MarketplaceSearchIntegrationTest`.
- **3c Holds (30 November 2026): done.** Migration V27 moves the seat rule into one table, `seat_claim` (exclusion constraint `ex_seat_claim`), shared by every channel. A trigger keeps it in step with tickets, so the ticket code didn't change. Online holds are claims that expire, and expired holds are released before any new claim on the trip. It also adds `booking` and `booking_passenger`. The public endpoints are `GET /api/v1/public/trips/{id}/seats` (the live seat map), `POST /api/v1/public/bookings` (hold 1–6 seats for 10 minutes; returns the reference `BK…` and a secret access token), and `GET /api/v1/public/bookings/{id}` and `POST …/release` (both need the token in `X-Booking-Token`). These run in the bus company's own scope, found through the published trip. Rules: one seat per passenger, a Zambian mobile number, at most 2 unpaid bookings per phone per company (B4), and holds rate-limited per address. `BookingExpiry` marks lapsed holds EXPIRED every 30 seconds. The counter's seat map and the published search both count held seats as taken. New screens: *Choose your seats* (`/find-a-bus/{tripId}`) and *Your booking* (`/booking/{id}`, with a countdown). Payment shows as *opens soon* until 3d. Tests: `OnlineHoldIntegrationTest`.
- **3d Payments (30 November 2026): done, with the money protections in §5.5a.** Migration V28 adds `payment`, `ticket.channel`/`booking_id`/`commission_ngwee`, booking-level refunds (`LATE_PAYMENT`), the "TransitHub online" seller account (disabled, so nobody can sign in as it), Zamtel Money (R3-15), the phone-check record on payout accounts (R3-13), `payment.payout_account_id`, and `refund.paid_to`. The payment plug is `MobileMoneyCollections` (in shared). The test provider is `SimulatedMobileMoney`: a payer number ending in 8 is declined, one ending in 9 never answers, anything else is confirmed after a short delay. It starts only when `transithub.payments.provider: simulated` is set, and refuses to run under a production profile. `OnlinePaymentService`:
  - pays only to the company's verified payout account, and the amount comes from the booking;
  - believes only the provider's own answer, and only when the amount matches;
  - locks the payment row, so tickets are issued once;
  - gives up after 30 minutes without an answer;
  - handles late payments (R3-3): another free seat, or a full refund plus an SMS.

  `PaymentChecker` asks the provider every 5 seconds. Payout account changes alert every administrator and the primary contact, and verification requires a recorded phone call to the number from the approved application. Online refunds go only back to the number that paid (R3-14). Screens: pay on *Your booking* (with network detected from the number, and a waiting state that refreshes itself); the phone-check step for Compliance Officers; online refunds locked to the paying number. Tests: `OnlinePaymentIntegrationTest` (plus additions to `OnlineSalesSetupIntegrationTest`).
- **3e Tickets to the passenger (30 November 2026): done.** V29 adds `booking.ticket_link_hash`. A paid booking gets **one** SMS (`booking.paid`), not one per ticket. It contains no names or phone numbers, just a secure link `/t/{link}`. The link has its own secret, separate from the booking's access token: it can only show the tickets. Only the secret's hash is stored, and it travels sealed in the outbox and is removed once sent. `GET /api/v1/public/tickets/{link}` shows the journey and tickets without phone or ID numbers. The passenger's booking page lists the tickets once paid. The duplicate warning (R3-11): before paying, a booking shows any paid booking with the same phone on the same trip. Logged SMS (no provider yet) hide links unless `transithub.notifications.log-sms-links` is on, which is set only in development. New screen: *Your tickets* (`/t/{link}`, printable). Tests: additions to `OnlinePaymentIntegrationTest`, `SmsLogSecretsTest`.
- **3f Manage booking (30 November 2026): done.** V30 adds `booking_access_code` and `ticket_name_change`. The flow:
  - `POST /api/v1/public/manage/code` (reference + phone) always gives the same answer, and sends a 6-digit SMS code only when they match a paid booking. Each code lasts 10 minutes, with at most 3 codes per booking per half hour.
  - `POST …/session` exchanges the code for a 30-minute session. Each code allows 5 tries, and wrong tries are counted even though the request fails. An unknown reference looks the same as a wrong code.
  - With the session (`X-Manage-Token`), the passenger can view the booking, cancel a ticket or change a name.

  Cancellation shares one core with the counter (`RefundService.cancel`), so the policy, the supervisor's approval and refunds only to the paying number all apply. It is recorded as by "TransitHub online". A name change is allowed until online sales close, keeps the seat and fare type, and is kept in the history. Only hashes are stored, and codes are hidden in logged SMS. New screen: *Manage booking* (`/manage-booking`, linked in the footer and on the paid booking). Tests: `ManageBookingIntegrationTest`.
- **3g Commission and reports (30 November 2026): done.** `CommissionStatementService` builds the monthly statement in Zambia time. Each online ticket's commission (kept at its rate on the day of sale) counts in the month it was sold. When a refund of an online ticket is **paid**, the commission is reversed in the same share as the refund, in the month of payment. Net due = commission − reversals. The company (`sales.view`, `GET /api/v1/ticketing/commission-statement?month=`) and TransitHub (`commission.manage`, `GET /api/v1/commission-statements?month=` and `/{companyId}`) see the same figures from the same query. Reports gain `byChannel` (counter vs online, with commission), and online sales appear as "Online (TransitHub)" under ticket offices. Screens: *Counter and online* table and *TransitHub commission* card on Reports; *Monthly statements* on Commission rates. Invoicing and collection belong to BP-09 (R3-16). Tests: `CommissionStatementIntegrationTest`.
- **3h Demo test (30 November 2026): done.** `ReleaseThreeDemoScriptTest` walks through all 10 steps of §1 against the real database and API: payout account verified after the phone check, online sales on, search showing counter-sold seats taken, a hold the counter can't sell, payment and online tickets with 5% commission and one booking SMS, a late payment re-seated, a name change with an SMS code, an online cancellation refunded only to the paying number, online passengers on the conductor's list, the channel split in reports, and the statement netting the reversal (K31.00 − K12.50 = K18.50 due). The demo seed (`scripts/demo/seed_demo.py`) now also puts Mosi Express online, and is safe to re-run on an existing demo company. **Release 3 is built (341 backend tests green).** Still to do: a live run in the browser and the go-live steps in R3-16 (gateway contract, Bank of Zambia position).
- **Payment review (3 December 2026): done.** Two gaps fixed, both of which would have mattered only with a real provider:
  - **No false "nothing was charged".** Every payment adapter must now be able to find a request by TransitHub's reference (`MobileMoneyCollections.findRequest` has no default). The passenger is told nothing was charged only when the provider says it never got the request. If the provider can't say, the payment stays open, the passenger sees the waiting state, and the checks keep asking. A request the provider confirms it never got is given up after 2 minutes, so the passenger can try again.
  - **No payment dropped silently.** V34 adds two final states. At the end of the two-day watch, a payment still without a final answer becomes `UNRESOLVED`: it appears on the booking's activity, and the company's refund approvers get an email alert asking them to check their mobile-money statement. A request the provider never got becomes `NOT_SENT`.

  Tests: 2 new cases in `PaymentSafetyIntegrationTest` (355 backend tests green). Left for when a real provider is connected: provider calls during a payment check still happen while the payment row is locked; a screen for staff to settle an `UNRESOLVED` payment.
