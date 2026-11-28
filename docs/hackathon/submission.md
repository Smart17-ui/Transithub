# Hackathon submission: TransitHub

Copy the parts the form asks for. Trim to fit any character limits.

## Project name
TransitHub

## Tagline (one line)
Bus travel in Zambia, made simple: one trusted platform for bus companies and the people who ride with them.

## Short description (about 50 words)
TransitHub brings Zambia's intercity bus companies onto one platform. Release 1, which works today, gets companies on board properly: they apply online or with our field team (even with no signal), we check them against PACRA and RTSA, and approved companies get their own secure workspace. Ticket sales come next.

## Full description

**The problem.** Intercity bus travel in Zambia runs largely on paper and cash. Every company keeps its own records, tickets are handwritten, seats get double-sold, and travellers have no single trusted place to see who runs which route. Most companies can't afford to build their own system.

**Our approach.** One platform that many bus companies share, each in its own walled-off space. Before travellers trust it with their money, every company on it must be real and licensed. So we started with onboarding, done properly.

**What works today:**
- A bus company owner creates an account and applies online: company details, directors and the PACRA and RTSA documents. Directors sign on screen.
- Our field officers can capture applications on a tablet with no signal; data syncs safely later.
- A Compliance Officer checks the company against PACRA and RTSA, reviews every document, and can ask the applicant for more information, which they answer in their account.
- Approval is blocked until every check is done. The approved company gets its permanent code (e.g. TH-ZM-000007), and the applicant becomes its administrator, protected by an authenticator app.
- Emails at every step, a full history of who did what, staff management, and automatic clean-up of unused accounts.

**What's next:** the ticket office (routes, timetables, buses, and selling seats for cash or MTN MoMo / Airtel Money with an SMS ticket), then online booking for travellers.

## How we built it
- Backend: Java 25, Spring Boot 4.2, PostgreSQL 18, as a modular monolith with architecture tests that enforce module boundaries.
- Frontend: React, TypeScript, Vite and Mantine, as one installable web app (PWA).
- Sign-in: self-hosted Keycloak, so personal data stays in Zambia (Data Protection Act 2021).
- Each company's data is isolated twice: by the application and by PostgreSQL row-level security.
- Offline capture with idempotent sync and conflict handling; optimistic locking; an append-only audit trail.
- 246 automated tests, including the whole journey from sign-up to approved company. CI, CodeQL and Dependabot on GitHub.

## Challenges
- **Offline first in the field.** Field officers work where there is no signal. We had to make sync safe: retries never apply twice, and two people editing the same application never silently overwrite each other. Clashes go to a supervisor.
- **Trust and separation of duties.** The person who captures an application can't also approve it, and approval is impossible until every registry check and document review is done.
- **Data protection.** Zambian law means personal data must stay in Zambia, which ruled out the usual foreign cloud sign-in services. We self-host Keycloak instead.

## What we learned
Starting with trust (who is allowed on the platform) made every later feature simpler: tickets, payments and parcels all depend on knowing the company is real.

## Links
- Repository: https://github.com/Smart17-ui/Transithub
- Demo video: _add link_

---

## Demo video script (about 2½ minutes)

**0:00 to 0:20. The problem.** Show the home page.
"Bus travel in Zambia still runs on paper tickets and cash. TransitHub is one platform where bus companies run their business, and travellers will book with any of them. It starts with trust: every company on it is checked."

**0:20 to 1:00. A company applies.** Sign up as a new company owner, then open "Your application".
"Mutale runs Kafue Express. She creates an account and applies: company details, her directors, and the PACRA certificate and RTSA licence. Each director signs on screen. She can stop and come back at any time." Show the checklist turning complete, then **Submit**.

**1:00 to 1:15. Field capture (optional).** Show the Offline sync page.
"Our field officers can also capture applications on a tablet with no signal. It syncs safely later, and clashes go to a supervisor."

**1:15 to 2:00. Checking.** Sign in as Mwila (Compliance Officer).
"Mwila takes the application, checks PACRA and RTSA, and reviews each document." Try **Approve** before the documents are reviewed, so the block shows on screen: "TransitHub won't let her approve until every check is done." Accept the documents, then **Approve**.

**2:00 to 2:20. The result.** Show the company code TH-ZM-… and the approval email in Mailpit.
"Kafue Express now has its permanent code, and Mutale is its administrator, protected by an authenticator app."

**2:20 to 2:30. What's next.**
"Next: the ticket office, selling seats for cash or mobile money with an SMS ticket, then online booking for travellers. TransitHub: bus travel in Zambia, made simple."

**Before recording:** restart the backend so it runs the latest code; use a fresh company name; have Mailpit (http://localhost:8025) open in a tab; and sign in to the authenticator app once beforehand so that step doesn't surprise you on camera.
