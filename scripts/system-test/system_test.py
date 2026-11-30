"""
TransitHub system test: drives the whole running stack (Keycloak sign-in, backend,
PostgreSQL, Mailpit) the way real people use it, through Release 1 and Release 2.

    python scripts/system-test/system_test.py

DEVELOPMENT ONLY. It uses the Keycloak admin account to create test people and to skip
the steps a person would do in a browser (choosing a password from the set-up email,
scanning the authenticator QR code). It needs:

  * Keycloak at TH_KEYCLOAK (default http://localhost:8180), realm "staff", with the
    dev-only password-grant client "transithub-dev-cli";
  * the backend at TH_API (default http://localhost:8081), started with
    OIDC_CLIENT_IDS=transithub-backoffice,transithub-dev-cli;
  * Mailpit at TH_MAILPIT (default http://localhost:8025);
  * a Compliance Officer login (TH_VERIFIER_USER / TH_VERIFIER_PASSWORD) and the Keycloak
    admin password (KC_ADMIN_PASSWORD). When these are not set, they are read from the
    local logins file TH_LOGINS (default %USERPROFILE%\\tools\\transithub-dev-logins.txt).

Exit code 0 when every check passes.
"""
import os
import re
import struct
import sys
import time
import uuid
import zlib
from datetime import date, timedelta

import requests

KC = os.environ.get("TH_KEYCLOAK", "http://localhost:8180")
API = os.environ.get("TH_API", "http://localhost:8081")
MAILPIT = os.environ.get("TH_MAILPIT", "http://localhost:8025")
REALM = "staff"
CLIENT = "transithub-dev-cli"

passed, failed = [], []


def check(name, ok, detail=""):
    (passed if ok else failed).append(name)
    print(("  PASS " if ok else "  FAIL ") + name + ("" if ok else f"  -> {detail}"))
    return ok


def expect(name, response, status=(200, 201, 204)):
    statuses = status if isinstance(status, tuple) else (status,)
    ok = response.status_code in statuses
    check(name, ok, f"HTTP {response.status_code}: {response.text[:300]}")
    if not ok and response.status_code >= 500:
        sys.exit(report())
    try:
        return response.json()
    except ValueError:
        return None


def section(title):
    print(f"\n== {title}")


def report():
    print(f"\n{len(passed)} passed, {len(failed)} failed")
    for f in failed:
        print("  failed:", f)
    return 0 if not failed else 1


# --- credentials -------------------------------------------------------------------

def logins():
    path = os.environ.get("TH_LOGINS", os.path.expandvars(r"%USERPROFILE%\tools\transithub-dev-logins.txt"))
    return open(path, encoding="utf-8").read() if os.path.exists(path) else ""


TEXT = logins()
ADMIN_PASSWORD = os.environ.get("KC_ADMIN_PASSWORD") or re.search(r"user: admin\s+password: (\S+)", TEXT).group(1)
VERIFIER = os.environ.get("TH_VERIFIER_USER", "mwila")
VERIFIER_PASSWORD = os.environ.get("TH_VERIFIER_PASSWORD") or re.search(rf"^\s+{VERIFIER}\s+(\S+)", TEXT, re.M).group(1)


def kc_admin():
    r = requests.post(f"{KC}/realms/master/protocol/openid-connect/token", data={
        "grant_type": "password", "client_id": "admin-cli", "username": "admin", "password": ADMIN_PASSWORD})
    r.raise_for_status()
    return {"Authorization": "Bearer " + r.json()["access_token"]}


def sign_in(username, password):
    r = requests.post(f"{KC}/realms/{REALM}/protocol/openid-connect/token", data={
        "grant_type": "password", "client_id": CLIENT, "username": username, "password": password,
        "scope": "openid email profile"})
    if not r.ok:
        raise RuntimeError(f"sign-in failed for {username}: {r.text}")
    return {"Authorization": "Bearer " + r.json()["access_token"]}


def kc_user(email):
    users = requests.get(f"{KC}/admin/realms/{REALM}/users", headers=kc_admin(),
                         params={"email": email, "exact": "true"}).json()
    return users[0] if users else None


def finish_setup_as_the_person(email, password):
    """What the person does from the set-up email and authenticator prompt, done for them (dev only)."""
    user = kc_user(email)
    headers = kc_admin()
    requests.put(f"{KC}/admin/realms/{REALM}/users/{user['id']}/reset-password", headers=headers,
                 json={"type": "password", "value": password, "temporary": False}).raise_for_status()
    full = requests.get(f"{KC}/admin/realms/{REALM}/users/{user['id']}", headers=headers).json()
    full["requiredActions"] = []
    full["emailVerified"] = True
    requests.put(f"{KC}/admin/realms/{REALM}/users/{user['id']}", headers=headers, json=full).raise_for_status()


def pdf(title):
    return b"%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\n% " + title.encode() + b"\ntrailer<</Root 1 0 R>>\n%%EOF\n"


def png():
    raw = b"".join(b"\x00" + b"\x00\x00\x00" * 40 for _ in range(10))
    chunk = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 40, 10, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


# --- the run -----------------------------------------------------------------------

def main():
    run = time.strftime("%H%M%S")
    password = f"System-{run}-Test!"
    today = date.today()

    section("Stack is up")
    health = expect("backend health", requests.get(f"{API}/actuator/health"))
    check("backend reports UP", health and health.get("status") == "UP", health)
    expect("Keycloak staff realm", requests.get(f"{KC}/realms/{REALM}/.well-known/openid-configuration"))
    expect("Mailpit inbox", requests.get(f"{MAILPIT}/api/v1/messages", params={"limit": 1}))
    expect("API description published", requests.get(f"{API}/v3/api-docs"))
    expect("no token, no data", requests.get(f"{API}/api/v1/registrations"), 401)

    # --- Release 1 -------------------------------------------------------------------
    section("Release 1: a bus company signs up, applies and is approved")
    owner = f"owner-{run}@kafue-system.example"
    r = requests.post(f"{KC}/admin/realms/{REALM}/users", headers=kc_admin(), json={
        "username": owner, "email": owner, "firstName": "Mutale", "lastName": "Phiri", "enabled": True,
        "emailVerified": True, "requiredActions": []})
    expect("owner creates a sign-in account", r, 201)
    finish_setup_as_the_person(owner, password)
    A = sign_in(owner, password)
    expect("owner becomes a TransitHub applicant", requests.post(f"{API}/api/v1/me/account", headers=A, json={}), 201)
    me = expect("applicant has no roles", requests.get(f"{API}/api/v1/me", headers=A))
    check("applicant cannot see staff work", me["roles"] == [], me)
    expect("applicant is refused the staff queue", requests.get(f"{API}/api/v1/registrations", headers=A), 403)

    app = expect("start application", requests.post(f"{API}/api/v1/my/applications", headers=A, json={}), 201)
    base = f"{API}/api/v1/my/applications/{app['id']}"
    app = expect("company details", requests.put(f"{base}/details", headers=A, json={"version": app["version"], "details": {
        "legalName": f"Kafue System Coaches {run} Limited", "tradingName": "Kafue System",
        "registrationNumber": f"9100{run}", "operatingLicenceNumber": f"RSL-S{run}", "businessType": "Private limited company",
        "province": "Lusaka", "district": "Lusaka", "physicalAddress": "Plot 12, Intercity, Lusaka",
        "postalAddress": "P.O. Box 1, Lusaka", "contactEmail": owner, "contactPhone": "+260 977 100 200"}}))
    app = expect("director added", requests.post(f"{base}/representatives", headers=A, json={
        "version": app["version"], "fullName": "Mutale Phiri", "idDocumentType": "NRC", "idDocumentNumber": "222333/10/1",
        "capacity": "Director", "phone": "+260 977 100 200", "email": owner, "acknowledgementRequired": True,
        "primaryContact": True}), 201)
    for kind in ("CERTIFICATE_OF_INCORPORATION", "OPERATING_LICENCE"):
        app = expect(f"upload {kind}", requests.post(f"{base}/evidence", headers=A,
                     params={"version": app["version"], "evidenceType": kind},
                     files={"file": (f"{kind}.pdf", pdf(kind), "application/pdf")}), 201)
    bad = requests.post(f"{base}/evidence", headers=A, params={"version": app["version"], "evidenceType": "TAX_CLEARANCE"},
                        files={"file": ("virus.pdf", b"MZ\x90\x00 not a pdf", "application/pdf")})
    expect("a disguised non-PDF upload is refused", bad, (400, 415, 422))
    decl = requests.get(f"{API}/api/v1/my/applications/declaration", headers=A).json()
    app = expect("director signs", requests.post(f"{base}/representatives/{app['representatives'][0]['id']}/acknowledgement",
                 headers=A, params={"version": app["version"], "declarationVersion": decl["version"]},
                 files={"signature": ("sig.png", png(), "image/png")}), 201)
    app = expect("submit", requests.post(f"{base}/submission", headers=A, json={"version": app["version"]}))
    check("application submitted", app.get("status") == "SUBMITTED", app.get("status"))

    M = sign_in(VERIFIER, VERIFIER_PASSWORD)
    reg = f"{API}/api/v1/registrations/{app['id']}"
    r = expect("Compliance Officer opens it", requests.get(reg, headers=M))
    r = expect("takes it", requests.post(f"{reg}/verification/take", headers=M, json={"version": r["version"]}))
    early = requests.post(f"{reg}/decision/approval", headers=M, json={"version": r["version"], "rationale": "too early"})
    expect("approval blocked before checks are done", early, 422)
    for source, ref in (("PACRA", f"9100{run}"), ("RTSA", f"RSL-S{run}")):
        r = expect(f"{source} check recorded", requests.post(f"{reg}/verification/registry-checks", headers=M, json={
            "version": r["version"], "source": source, "reference": ref, "result": "MATCH", "note": "System test"}), 201)
    for ev in r["evidence"]:
        r = expect(f"document {ev['evidenceType']} accepted", requests.post(
            f"{reg}/verification/evidence/{ev['id']}/assessment", headers=M,
            json={"version": r["version"], "outcome": "ACCEPTED", "findings": "OK"}))
    d = expect("approve", requests.post(f"{reg}/decision/approval", headers=M,
               json={"version": r["version"], "rationale": "All checks passed"}))
    company_code = d["company"]["companyCode"]
    check("company code issued", re.fullmatch(r"TH-ZM-\d{6}", company_code or "") is not None, company_code)
    check("authenticator required for the new administrator", "CONFIGURE_TOTP" in (kc_user(owner).get("requiredActions") or []))

    # --- Release 2 -------------------------------------------------------------------
    section("Release 2: the administrator sets up staff")
    finish_setup_as_the_person(owner, password)   # stands in for scanning the authenticator QR code
    ADMIN = sign_in(owner, password)
    me = expect("administrator signs in", requests.get(f"{API}/api/v1/me", headers=ADMIN))
    check("is Company Administrator", "COMPANY_ADMINISTRATOR" in me["roles"], me["roles"])
    staff = {}
    for key, first, roles in (("peter", "Peter", ["OPERATIONS_MANAGER"]), ("joseph", "Joseph", ["TICKET_AGENT"]),
                              ("grace", "Grace", ["TICKET_SUPERVISOR"]), ("moses", "Moses", ["CONDUCTOR"])):
        email = f"{key}-{run}@kafue-system.example"
        expect(f"add {first} ({roles[0]})", requests.post(f"{API}/api/v1/company/staff", headers=ADMIN, json={
            "email": email, "firstName": first, "lastName": "Tester", "roles": roles}), 201)
        finish_setup_as_the_person(email, password)
        staff[key] = sign_in(email, password)
    time.sleep(3)
    mails = requests.get(f"{MAILPIT}/api/v1/search", params={"query": f"to:joseph-{run}@kafue-system.example"}).json()
    check("set-up email reached Mailpit", mails.get("messages_count", len(mails.get("messages", []))) >= 1, mails)
    P, J, G, MO = staff["peter"], staff["joseph"], staff["grace"], staff["moses"]
    expect("an agent can't manage staff", requests.get(f"{API}/api/v1/company/staff", headers=J), 403)

    section("Release 2: network, fares, timetable")
    N = f"{API}/api/v1/network"
    stops = [expect(f"stop {n}", requests.post(f"{N}/stops", headers=P, json={"name": n, "town": t}), 201)["id"]
             for n, t in (("Lusaka Intercity", "Lusaka"), ("Mazabuka", "Mazabuka"), ("Choma", "Choma"), ("Livingstone", "Livingstone"))]
    route = expect("route Lusaka-Livingstone", requests.post(f"{N}/routes", headers=P, json={"name": "Lusaka-Livingstone",
                   "stops": [{"stopId": s, "minutesFromStart": m} for s, m in zip(stops, (0, 90, 240, 420))]}), 201)
    coach = expect("bus type 2+2 x 15", requests.post(f"{N}/bus-types", headers=P,
                   json={"name": "Coach 2+2", "seatRows": 15, "seatColumns": "AB-CD"}), 201)
    check("60 seats", coach["seatCount"] == 60, coach)
    bus = expect("bus", requests.post(f"{N}/buses", headers=P, json={"registrationNumber": f"ABS {run[-4:]}", "busTypeId": coach["id"]}), 201)
    office = expect("ticket office", requests.post(f"{N}/offices", headers=P, json={"name": "Intercity", "stopId": stops[0]}), 201)
    T = f"{API}/api/v1/ticketing"
    expect("fares", requests.post(f"{T}/fares", headers=P, json={"routeId": route["id"], "validFrom": today.isoformat(), "prices": [
        {"fromPosition": 0, "toPosition": 3, "adult": 250, "child": 125}, {"fromPosition": 0, "toPosition": 1, "adult": 120},
        {"fromPosition": 1, "toPosition": 3, "adult": 150}, {"fromPosition": 0, "toPosition": 2, "adult": 200}]}), 201)
    expect("refund policy", requests.put(f"{T}/refund-policy", headers=P,
           json={"version": -1, "bands": [{"hoursBefore": 24, "percent": 100}, {"hoursBefore": 2, "percent": 50}]}))
    expect("timetable daily 23:59", requests.post(f"{API}/api/v1/timetables", headers=P, json={
        "routeId": route["id"], "departureTime": "23:59", "busTypeId": coach["id"], "validFrom": today.isoformat(),
        "days": ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"]}), 201)
    trips = expect("trips listed", requests.get(f"{API}/api/v1/trips", headers=P,
                   params={"from": today.isoformat(), "to": (today + timedelta(days=30)).isoformat()}))
    check("timetable created about 30 days of trips", 30 <= len(trips) <= 31, len(trips))
    day = (today + timedelta(days=2)).isoformat()
    early_trip = expect("extra trip 06:00", requests.post(f"{API}/api/v1/trips", headers=P,
                        json={"routeId": route["id"], "departure": f"{day}T06:00", "busTypeId": coach["id"]}), 201)
    late_trip = expect("extra trip 14:00", requests.post(f"{API}/api/v1/trips", headers=P,
                       json={"routeId": route["id"], "departure": f"{day}T14:00", "busTypeId": coach["id"]}), 201)
    expect("bus on the 06:00", requests.post(f"{API}/api/v1/trips/{early_trip['id']}/bus", headers=P,
           json={"version": early_trip["version"], "busId": bus["id"]}))

    section("Release 2: selling at the counter")
    expect("Joseph opens his shift", requests.post(f"{T}/shifts", headers=J, json={"officeId": office["id"]}), 201)

    def sell(seat, frm, to, name, method="CASH", ref=None, key=None, trip=early_trip):
        headers = dict(J, **({"Idempotency-Key": key} if key else {}))
        return requests.post(f"{T}/sales", headers=headers, json={
            "tripId": trip["id"], "fromPosition": frm, "toPosition": to, "seatNumber": seat, "passengerName": name,
            "passengerPhone": "+260 977 300 400", "passengerType": "ADULT", "paymentMethod": method, "paymentReference": ref})

    key = str(uuid.uuid4())
    mary = expect("Mary, seat 3, MoMo", sell(3, 0, 3, "Mary Banda", "MTN_MOMO", f"MP{run}A1", key), 201)
    retry = sell(3, 0, 3, "Mary Banda", "MTN_MOMO", f"MP{run}A1", key)
    check("retried sale returns the same ticket", retry.status_code == 201 and retry.json()["id"] == mary["id"],
          f"{retry.status_code} {retry.text[:200]}")
    check("price K250", mary["price"] == 250.0, mary["price"])
    john = expect("John seat 7 Lusaka-Mazabuka", sell(7, 0, 1, "John Phiri"), 201)
    expect("Ruth seat 7 Mazabuka-Livingstone", sell(7, 1, 3, "Ruth Zulu"), 201)
    expect("seat 3 Lusaka-Choma refused (taken)", sell(3, 0, 2, "Late Comer"), 409)
    expect("same MoMo ID twice refused", sell(9, 0, 3, "Copy Cat", "MTN_MOMO", f"MP{run}A1"), 409)
    seats = expect("seat map Mazabuka-Choma", requests.get(f"{T}/trips/{early_trip['id']}/seats", headers=J, params={"from": 1, "to": 2}))
    check("seats 3 and 7 shown taken", sorted(seats["taken"]) == [3, 7], seats["taken"])

    section("Release 2: refund, boarding, cash-up")
    c = expect("John cancels", requests.post(f"{T}/tickets/{john['id']}/cancellation", headers=J,
               json={"version": john["version"], "reason": "Plans changed"}))
    refund = c["refund"]
    check("K120 due (more than 24 h ahead)", refund and refund["amount"] == 120.0, refund)
    expect("agent can't approve", requests.post(f"{T}/refunds/{refund['id']}/decision", headers=J,
           json={"version": refund["version"], "approve": True}), 403)
    refund = expect("Grace approves", requests.post(f"{T}/refunds/{refund['id']}/decision", headers=G,
                    json={"version": refund["version"], "approve": True}))
    expect("Joseph pays cash", requests.post(f"{T}/refunds/{refund['id']}/payment", headers=J,
           json={"version": refund["version"], "method": "CASH"}))
    expect("Moses boards Mary", requests.post(f"{T}/tickets/{mary['id']}/boarding", headers=MO, json={}))
    expect("John's cancelled ticket can't board", requests.post(f"{T}/tickets/{john['id']}/boarding", headers=MO, json={}), 422)
    review = expect("Joseph closes with K150 counted", requests.post(f"{T}/shifts/current/closing", headers=J, json={"declaredCash": 150}))
    check("expected cash K150 (270 in - 120 out)", review["expectedCash"] == 150.0, review)
    check("MoMo payment listed for checking", len(review["mobilePayments"]) == 1, review["mobilePayments"])
    review = expect("Grace confirms", requests.post(f"{T}/shifts/{review['id']}/confirmation", headers=G, json={"version": review["version"]}))
    check("shift closed", review["status"] == "CLOSED", review["status"])

    section("Release 2: the company cancels a trip")
    expect("Joseph opens a new shift", requests.post(f"{T}/shifts", headers=J, json={"officeId": office["id"]}), 201)
    anna = expect("Anna on the 14:00", sell(10, 0, 3, "Anna Mwale", trip=late_trip), 201)
    expect("Peter cancels the 14:00", requests.post(f"{API}/api/v1/trips/{late_trip['id']}/cancellation", headers=P,
           json={"version": late_trip["version"], "reason": "Bus broke down"}))
    todo = expect("passengers to sort out", requests.get(f"{T}/to-resolve", headers=J))
    check("Anna is on the list", any(t["id"] == anna["id"] for t in todo), todo)
    moved = expect("Anna moved free to the 06:00", requests.post(f"{T}/tickets/{anna['id']}/move", headers=J,
                   json={"version": anna["version"], "tripId": early_trip["id"], "seatNumber": 12}), 201)
    check("moved ticket keeps the price, no new payment", moved["paymentMethod"] == "MOVED" and moved["price"] == 250.0, moved)
    expect("Moses marks the 06:00 departed", requests.post(f"{API}/api/v1/trips/{early_trip['id']}/departure", headers=MO, json={}))

    section("Isolation between companies")
    other = f"other-{run}@rival-system.example"
    requests.post(f"{KC}/admin/realms/{REALM}/users", headers=kc_admin(), json={
        "username": other, "email": other, "firstName": "Rival", "lastName": "Owner", "enabled": True, "emailVerified": True})
    finish_setup_as_the_person(other, password)
    R = sign_in(other, password)
    requests.post(f"{API}/api/v1/me/account", headers=R, json={})
    expect("someone else can't open Mary's ticket", requests.get(f"{T}/tickets/{mary['id']}", headers=R), (403, 404))
    expect("someone else can't see the trips", requests.get(f"{API}/api/v1/trips", headers=R,
           params={"from": today.isoformat(), "to": day}), 403)

    return report()


if __name__ == "__main__":
    sys.exit(main())
