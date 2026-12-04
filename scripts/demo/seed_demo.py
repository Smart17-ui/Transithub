"""
TransitHub demo seed: three realistic (made-up) bus companies with staff, drivers, routes, buses,
fares, a timetable, two weeks of sales history and a busy "today", for demonstrations.

    python scripts/demo/seed_demo.py

DEVELOPMENT / DEMO ONLY. Needs the local stack (Keycloak, backend on TH_API, PostgreSQL,
Mailpit) as for scripts/system-test/system_test.py, and psql. For each company it:

  1. creates the company through the real API (sign-up, application, checks by a Compliance
     Officer, approval: company code TH-ZM-…);
  2. adds staff with demo logins (no authenticator step), drivers, the network, buses, offices,
     fares, refund policy and timetable, all through the API;
  3. writes 14 days of past trips (with their crews), tickets, refunds and closed cash-ups
     straight into the database (the API rightly refuses to sell trips in the past);
  4. makes today busy through the API: sales by MoMo and cash, a refund waiting for the
     supervisor, a cash-up to check, a cancelled trip with passengers to sort out;
  5. puts a bus, a driver and a conductor on today's and tomorrow's trips (one trip is left
     without a driver on purpose, so the overview has something to flag);
  6. puts the company on sale online (payout account verified after the phone check).

A company that already exists is not created again: only what it lacks is added (new staff,
drivers, crews on upcoming trips, online sales). Every run sets ALL demo accounts of the three
companies to one password: DEMO_PASSWORD if set, otherwise a new random one. It is printed at
the end with every login.
"""
import os
import random
import re
import secrets
import subprocess
import sys
import uuid
from datetime import date, datetime, time as dtime, timedelta, timezone

import requests

KC = os.environ.get("TH_KEYCLOAK", "http://localhost:8180")
API = os.environ.get("TH_API", "http://localhost:8081")
REALM = "staff"
CLIENT = "transithub-dev-cli"
PSQL = os.environ.get("TH_PSQL", r"C:\Program Files\PostgreSQL\18\bin\psql.exe")
DB = os.environ.get("TH_DEV_DB", "transithub_dev")
# No password lives in the repository: set DEMO_PASSWORD, or a random one is made and printed at the end.
PASSWORD = os.environ.get("DEMO_PASSWORD") or "Demo-" + secrets.token_urlsafe(12)
ZAMBIA = timezone(timedelta(hours=2))

TEXT = ""
logins = os.environ.get("TH_LOGINS", os.path.expandvars(r"%USERPROFILE%\tools\transithub-dev-logins.txt"))
if os.path.exists(logins):
    TEXT = open(logins, encoding="utf-8").read()
ADMIN_PASSWORD = os.environ.get("KC_ADMIN_PASSWORD") or re.search(r"user: admin\s+password: (\S+)", TEXT).group(1)
VERIFIER = os.environ.get("TH_VERIFIER_USER", "mwila")
VERIFIER_PASSWORD = os.environ.get("TH_VERIFIER_PASSWORD") or re.search(rf"^\s+{VERIFIER}\s+(\S+)", TEXT, re.M).group(1)

TODAY = date.today()
SOON = lambda days: (TODAY + timedelta(days=days)).isoformat()   # papers that run out soon, for the warnings

# Three made-up companies. Names, numbers and people are invented for the demo.
COMPANIES = [
    {
        "name": "Mosi Express", "legal": "Mosi Express Coaches Limited", "domain": "mosiexpress.example", "seed": 2026,
        "pacra": "120260045871", "licence": "RSL/LSK/2026/0457", "province": "Lusaka", "district": "Lusaka",
        "address": "Stand 14, Intercity Bus Terminus, Dedan Kimathi Road, Lusaka", "postal": "P.O. Box 50412, Lusaka",
        "phone": "+260 977 410 220", "office_phone": "+260 213 320 000",
        "owner": ("chileshe", "Chileshe", "Mwansa"), "nrc": "334512/11/1",
        "staff": [("peter", "Peter", "Banda", "OPERATIONS_MANAGER"), ("joseph", "Joseph", "Phiri", "TICKET_AGENT"),
                  ("natasha", "Natasha", "Zulu", "TICKET_AGENT"), ("grace", "Grace", "Tembo", "TICKET_SUPERVISOR"),
                  ("moses", "Moses", "Lungu", "CONDUCTOR"), ("abel", "Abel", "Sakala", "CONDUCTOR")],
        "drivers": [("MX-D01", "Daniel Phiri", "0977 301 001", "2029-03-31", "2027-06-30"),
                    ("MX-D02", "Mwila Banda", "0966 301 002", "2028-11-30", SOON(12)),
                    ("MX-D03", "Joseph Tembo", "0977 301 003", "2030-01-31", "2027-09-30"),
                    ("MX-D04", "Kelvin Mulenga", "0955 301 004", "2028-05-31", "2027-02-28"),
                    ("MX-D05", "Brian Chanda", "0977 301 005", SOON(20), "2027-08-31"),
                    ("MX-D06", "Given Musonda", "0966 301 006", "2029-07-31", "2027-12-31")],
        "routes": [
            ("Lusaka-Livingstone", [("Lusaka Intercity", "Lusaka", 0), ("Kafue", "Kafue", 60), ("Mazabuka", "Mazabuka", 120),
                                    ("Monze", "Monze", 180), ("Choma", "Choma", 250), ("Kalomo", "Kalomo", 330),
                                    ("Livingstone", "Livingstone", 420)]),
            ("Lusaka-Chipata", [("Lusaka Intercity", "Lusaka", 0), ("Nyimba", "Nyimba", 240), ("Petauke", "Petauke", 330),
                                ("Katete", "Katete", 420), ("Chipata", "Chipata", 480)]),
            ("Lusaka-Kitwe", [("Lusaka Intercity", "Lusaka", 0), ("Kabwe", "Kabwe", 120), ("Kapiri Mposhi", "Kapiri Mposhi", 180),
                              ("Ndola", "Ndola", 300), ("Kitwe", "Kitwe", 360)]),
        ],
        "buses": [("ALB 4521", "coach"), ("ALB 7730", "coach"), ("BAE 1188", "coach"), ("BCD 9050", "luxury"), ("BCD 9051", "luxury")],
        "offices": [("Intercity Terminus", "Lusaka Intercity"), ("City Market Booth", "Lusaka Intercity"),
                    ("Livingstone Station", "Livingstone"), ("Kitwe Station", "Kitwe")],
        "timetables": [("Lusaka-Livingstone", "06:00", "coach"), ("Lusaka-Livingstone", "14:00", "luxury"),
                       ("Lusaka-Chipata", "07:00", "coach"), ("Lusaka-Kitwe", "08:00", "coach"), ("Lusaka-Kitwe", "16:00", "coach")],
        "agents": {"joseph": "Intercity Terminus", "natasha": "City Market Booth"},
        "supervisor": "grace", "manager": "peter", "conductors": ["moses", "abel"],
        "cancel_route": "Lusaka-Kitwe", "cancel_reason": "Bus ALB 7730 failed its brake inspection",
        "payout": ("MTN_MOMO", "0966 410 410", "Mosi Express Coaches Ltd"), "director": "Chileshe Mwansa",
    },
    {
        "name": "Copper Swift", "legal": "Copperbelt Swift Lines Limited", "domain": "copperswift.example", "seed": 2027,
        "pacra": "120260078214", "licence": "RSL/KTW/2026/0321", "province": "Copperbelt", "district": "Kitwe",
        "address": "Plot 2207, Kitwe Main Bus Station, Independence Avenue, Kitwe", "postal": "P.O. Box 21140, Kitwe",
        "phone": "+260 977 552 100", "office_phone": "+260 212 225 400",
        "owner": ("bwalya", "Bwalya", "Kunda"), "nrc": "221908/66/1",
        "staff": [("mutale", "Mutale", "Ngoma", "OPERATIONS_MANAGER"), ("precious", "Precious", "Mwale", "TICKET_AGENT"),
                  ("kabwe", "Kabwe", "Simwanza", "TICKET_AGENT"), ("esther", "Esther", "Kalaba", "TICKET_SUPERVISOR"),
                  ("gift", "Gift", "Nkhata", "CONDUCTOR"), ("hope", "Hope", "Siame", "CONDUCTOR")],
        "drivers": [("CS-D01", "Chilufya Mwansa", "0977 402 001", "2029-02-28", "2027-04-30"),
                    ("CS-D02", "Lungu Daka", "0966 402 002", "2028-08-31", "2027-10-31"),
                    ("CS-D03", "Mulenga Kunda", "0977 402 003", "2030-06-30", SOON(9)),
                    ("CS-D04", "Nchimunya Moonga", "0955 402 004", "2029-12-31", "2027-03-31"),
                    ("CS-D05", "Patience Hamweemba", "0977 402 005", "2028-09-30", "2027-11-30")],
        "routes": [
            ("Lusaka-Chingola", [("Lusaka Intercity", "Lusaka", 0), ("Kabwe", "Kabwe", 120), ("Kapiri Mposhi", "Kapiri Mposhi", 180),
                                 ("Ndola", "Ndola", 300), ("Kitwe", "Kitwe", 360), ("Chingola", "Chingola", 420)]),
            ("Kitwe-Solwezi", [("Kitwe", "Kitwe", 0), ("Chingola", "Chingola", 60), ("Solwezi", "Solwezi", 240)]),
        ],
        "buses": [("BAK 2210", "coach"), ("BAK 2211", "coach"), ("BAK 2212", "coach"), ("BBF 6040", "luxury")],
        "offices": [("Lusaka Intercity Desk", "Lusaka Intercity"), ("Kitwe Main Station", "Kitwe"), ("Chingola Booth", "Chingola")],
        "timetables": [("Lusaka-Chingola", "06:30", "coach"), ("Lusaka-Chingola", "13:00", "luxury"),
                       ("Kitwe-Solwezi", "07:30", "coach"), ("Kitwe-Solwezi", "15:00", "coach")],
        "agents": {"precious": "Lusaka Intercity Desk", "kabwe": "Kitwe Main Station"},
        "supervisor": "esther", "manager": "mutale", "conductors": ["gift", "hope"],
        "cancel_route": "Kitwe-Solwezi", "cancel_reason": "Road works near Mutanda: the road is closed for the day",
        "payout": ("AIRTEL_MONEY", "0977 552 100", "Copperbelt Swift Lines Ltd"), "director": "Bwalya Kunda",
    },
    {
        "name": "Nsefu Star", "legal": "Nsefu Star Coaches Limited", "domain": "nsefustar.example", "seed": 2028,
        "pacra": "120260091356", "licence": "RSL/CPT/2026/0188", "province": "Eastern", "district": "Chipata",
        "address": "Shop 9, Chipata Bus Station, Umodzi Highway, Chipata", "postal": "P.O. Box 510233, Chipata",
        "phone": "+260 966 880 300", "office_phone": "+260 216 221 900",
        "owner": ("thandiwe", "Thandiwe", "Daka"), "nrc": "418230/52/1",
        "staff": [("agnes", "Agnes", "Phiri", "OPERATIONS_MANAGER"), ("memory", "Memory", "Banda", "TICKET_AGENT"),
                  ("kelvin", "Kelvin", "Mwanza", "TICKET_AGENT"), ("ruth", "Ruth", "Zimba", "TICKET_SUPERVISOR"),
                  ("john", "John", "Lungu", "CONDUCTOR"), ("mary", "Mary", "Tembo", "CONDUCTOR")],
        "drivers": [("NS-D01", "Emmanuel Zulu", "0966 503 001", "2029-05-31", "2027-07-31"),
                    ("NS-D02", "Isaac Banda", "0977 503 002", "2028-10-31", "2027-05-31"),
                    ("NS-D03", "Peter Mbewe", "0966 503 003", SOON(16), "2027-09-30"),
                    ("NS-D04", "Charles Phiri", "0955 503 004", "2030-03-31", "2028-01-31"),
                    ("NS-D05", "Moses Ngulube", "0966 503 005", "2029-08-31", "2027-12-31")],
        "routes": [
            ("Lusaka-Chipata", [("Lusaka Intercity", "Lusaka", 0), ("Nyimba", "Nyimba", 240), ("Petauke", "Petauke", 330),
                                ("Katete", "Katete", 420), ("Chipata", "Chipata", 480)]),
            ("Lusaka-Mongu", [("Lusaka Intercity", "Lusaka", 0), ("Mumbwa", "Mumbwa", 150), ("Kaoma", "Kaoma", 360),
                              ("Mongu", "Mongu", 480)]),
        ],
        "buses": [("ACP 3101", "coach"), ("ACP 3102", "coach"), ("ACP 3103", "coach"), ("BCP 7700", "luxury")],
        "offices": [("Lusaka Intercity Counter", "Lusaka Intercity"), ("Chipata Station", "Chipata"), ("Mongu Station", "Mongu")],
        "timetables": [("Lusaka-Chipata", "05:30", "coach"), ("Lusaka-Chipata", "12:00", "luxury"),
                       ("Lusaka-Mongu", "07:00", "coach"), ("Lusaka-Mongu", "15:00", "coach")],
        "agents": {"memory": "Lusaka Intercity Counter", "kelvin": "Chipata Station"},
        "supervisor": "ruth", "manager": "agnes", "conductors": ["john", "mary"],
        "cancel_route": "Lusaka-Mongu", "cancel_reason": "Driver taken ill: no relief driver available",
        "payout": ("MTN_MOMO", "0966 880 300", "Nsefu Star Coaches Ltd"), "director": "Thandiwe Daka",
    },
]
FIRST = ["Mary", "John", "Ruth", "Chanda", "Mutale", "Bwalya", "Mulenga", "Thandiwe", "Kelvin", "Precious", "Brian", "Esther",
         "Kabwe", "Mwila", "Chilufya", "Lungu", "Nchimunya", "Hope", "Given", "Memory", "Gift", "Patience", "Moses", "Agnes"]
LAST = ["Banda", "Phiri", "Mwale", "Tembo", "Zulu", "Mwansa", "Mulenga", "Sakala", "Chanda", "Lungu", "Daka", "Musonda",
        "Kunda", "Nkhata", "Simwanza", "Hamweemba", "Moonga", "Siame", "Ngoma", "Kalaba"]
BUS_TYPES = {"coach": {"name": "Coach 2+2", "seatRows": 15, "seatColumns": "AB-CD"},
             "luxury": {"name": "Luxury 2+1", "seatRows": 12, "seatColumns": "AB-C"}}


# --- helpers -----------------------------------------------------------------------

def say(text):
    print(text, flush=True)


def kc_admin():
    r = requests.post(f"{KC}/realms/master/protocol/openid-connect/token", data={
        "grant_type": "password", "client_id": "admin-cli", "username": "admin", "password": ADMIN_PASSWORD})
    r.raise_for_status()
    return {"Authorization": "Bearer " + r.json()["access_token"]}


def kc_user(email):
    users = requests.get(f"{KC}/admin/realms/{REALM}/users", headers=kc_admin(), params={"email": email, "exact": "true"}).json()
    return users[0] if users else None


def ready_to_sign_in(email):
    """Sets the demo password and skips the browser-only steps (dev only)."""
    import time
    user, h = kc_user(email), kc_admin()
    url = f"{KC}/admin/realms/{REALM}/users/{user['id']}"
    # A new staff member's set-up email can put the steps back just after they are cleared: check and retry.
    for _ in range(5):
        requests.put(f"{url}/reset-password", headers=h,
                     json={"type": "password", "value": PASSWORD, "temporary": False}).raise_for_status()
        full = requests.get(url, headers=h).json()
        full.update({"requiredActions": [], "emailVerified": True})
        requests.put(url, headers=h, json=full).raise_for_status()
        time.sleep(1)
        if not requests.get(url, headers=h).json().get("requiredActions"):
            return
    sys.exit(f"Could not make {email} ready to sign in: Keycloak keeps asking for set-up steps.")


def sign_in(email, password=PASSWORD):
    r = requests.post(f"{KC}/realms/{REALM}/protocol/openid-connect/token", data={
        "grant_type": "password", "client_id": CLIENT, "username": email, "password": password, "scope": "openid email profile"})
    if not r.ok:
        sys.exit(f"Sign-in failed for {email}: {r.text}")
    return {"Authorization": "Bearer " + r.json()["access_token"]}


def call(method, path, auth, expect=(200, 201, 204), **kwargs):
    r = requests.request(method, API + path, headers=auth, **kwargs)
    if r.status_code not in expect:
        sys.exit(f"{method} {path} -> {r.status_code}: {r.text[:400]}")
    return r.json() if r.content and "json" in r.headers.get("content-type", "") else None


def attempt(method, path, auth, **kwargs):
    """Like call(), but a refusal (409, 422) is an answer, not a failure: returns the JSON or None."""
    r = requests.request(method, API + path, headers=auth, **kwargs)
    if r.status_code in (409, 422):
        return None
    if not r.ok:
        sys.exit(f"{method} {path} -> {r.status_code}: {r.text[:400]}")
    return r.json() if r.content else None


def psql(sql):
    env = dict(os.environ, PGPASSWORD=os.environ.get("DB_PASSWORD") or os.environ.get("TH_DB_PASSWORD", ""))
    if not env["PGPASSWORD"]:
        sys.exit("Set DB_PASSWORD (the transithub_app password) to write the sales history.")
    r = subprocess.run([PSQL, "-U", "transithub_app", "-h", "localhost", "-d", DB, "-v", "ON_ERROR_STOP=1", "-q", "-t", "-A"],
                       input=sql, text=True, capture_output=True, env=env)
    if r.returncode != 0:
        sys.exit("psql failed: " + r.stderr[:2000])
    return r.stdout.strip()


def uuid7(at: datetime):
    ms = int(at.timestamp() * 1000)
    rand = random.getrandbits(74)
    value = (ms << 80) | (0x7 << 76) | ((rand >> 62) << 64) | (0b10 << 62) | (rand & ((1 << 62) - 1))
    return str(uuid.UUID(int=value))


def q(value):
    return "NULL" if value is None else "'" + str(value).replace("'", "''") + "'"


def pdf(title):
    return b"%PDF-1.4\n1 0 obj<</Type/Catalog>>endobj\n% " + title.encode() + b"\ntrailer<</Root 1 0 R>>\n%%EOF\n"


def png():
    import struct
    import zlib
    raw = b"".join(b"\x00" + b"\x00\x00\x00" * 40 for _ in range(10))
    chunk = lambda t, d: struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xFFFFFFFF)
    return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 40, 10, 8, 2, 0, 0, 0))
            + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))


def fare(minutes):
    return max(50, round(minutes * 0.62 / 5) * 5)


def email(C, key):
    return f"{key}@{C['domain']}"


def owner_email(C):
    return email(C, C["owner"][0])


def all_emails(C):
    return [owner_email(C)] + [email(C, key) for key, *_ in C["staff"]]


# --- 1. the company ----------------------------------------------------------------

def create_company(C):
    owner = owner_email(C)
    _, first, last = C["owner"]
    say(f"1. {C['legal']} applies and is approved")
    requests.post(f"{KC}/admin/realms/{REALM}/users", headers=kc_admin(), json={
        "username": owner, "email": owner, "firstName": first, "lastName": last, "enabled": True,
        "emailVerified": True}).raise_for_status()
    ready_to_sign_in(owner)
    A = sign_in(owner)
    call("POST", "/api/v1/me/account", A, json={})
    app = call("POST", "/api/v1/my/applications", A, json={})
    base = f"/api/v1/my/applications/{app['id']}"
    app = call("PUT", f"{base}/details", A, json={"version": app["version"], "details": {
        "legalName": C["legal"], "tradingName": C["name"], "registrationNumber": C["pacra"],
        "operatingLicenceNumber": C["licence"], "businessType": "Private limited company", "province": C["province"],
        "district": C["district"], "physicalAddress": C["address"], "postalAddress": C["postal"],
        "contactEmail": owner, "contactPhone": C["phone"]}})
    app = call("POST", f"{base}/representatives", A, json={
        "version": app["version"], "fullName": C["director"], "idDocumentType": "NRC", "idDocumentNumber": C["nrc"],
        "capacity": "Managing Director", "phone": C["phone"], "email": owner, "acknowledgementRequired": True,
        "primaryContact": True})
    for kind in ("CERTIFICATE_OF_INCORPORATION", "OPERATING_LICENCE"):
        app = call("POST", f"{base}/evidence", A, params={"version": app["version"], "evidenceType": kind},
                   files={"file": (f"{kind.lower()}.pdf", pdf(kind), "application/pdf")})
    decl = call("GET", "/api/v1/my/applications/declaration", A)
    app = call("POST", f"{base}/representatives/{app['representatives'][0]['id']}/acknowledgement", A,
               params={"version": app["version"], "declarationVersion": decl["version"]},
               files={"signature": ("signature.png", png(), "image/png")})
    app = call("POST", f"{base}/submission", A, json={"version": app["version"]})
    M = sign_in(VERIFIER, VERIFIER_PASSWORD)
    reg = f"/api/v1/registrations/{app['id']}"
    r = call("GET", reg, M)
    r = call("POST", f"{reg}/verification/take", M, json={"version": r["version"]})
    for source, ref in (("PACRA", C["pacra"]), ("RTSA", C["licence"])):
        r = call("POST", f"{reg}/verification/registry-checks", M, json={
            "version": r["version"], "source": source, "reference": ref, "result": "MATCH", "note": "Checked on the registry portal"})
    for ev in r["evidence"]:
        r = call("POST", f"{reg}/verification/evidence/{ev['id']}/assessment", M,
                 json={"version": r["version"], "outcome": "ACCEPTED", "findings": "Original seen; matches the registry."})
    d = call("POST", f"{reg}/decision/approval", M, json={"version": r["version"],
             "rationale": "PACRA and RTSA records match; licence valid; documents in order."})
    ready_to_sign_in(owner)   # skip the authenticator step for the demo
    say(f"   approved as {d['company']['companyCode']}")
    return d["company"]


# --- 2. staff, drivers, network, fares, timetable --------------------------------------

def add_staff(C):
    """Adds the staff the company doesn't have yet; returns a sign-in for each."""
    ADMIN = sign_in(owner_email(C))
    auth = {}
    for key, first, last, role in C["staff"]:
        address = email(C, key)
        if not kc_user(address):
            call("POST", "/api/v1/company/staff", ADMIN, json={"email": address, "firstName": first, "lastName": last, "roles": [role]})
            say(f"   added {first} {last} ({role.replace('_', ' ').title()})")
        ready_to_sign_in(address)
        auth[key] = sign_in(address)
    return auth


def add_drivers(C, P):
    """The company's drivers, added once."""
    if call("GET", "/api/v1/drivers", P):
        return
    for number, name, phone, licence, psv in C["drivers"]:
        call("POST", "/api/v1/drivers", P, json={"employeeNumber": number, "fullName": name, "phone": phone,
             "licenceNumber": "DL" + number.replace("-", ""), "licenceClass": "C1", "licenceExpiresOn": licence, "psvExpiresOn": psv})
    say(f"   {len(C['drivers'])} drivers (some with papers running out soon)")


def set_up(C, auth):
    say("2. Staff, drivers, routes, buses, offices, fares and timetable")
    P = auth[C["manager"]]
    add_drivers(C, P)
    stops = {}
    for _, legs in C["routes"]:
        for name, town, _ in legs:
            if name not in stops:
                stops[name] = call("POST", "/api/v1/network/stops", P, json={"name": name, "town": town})["id"]
    routes = {name: call("POST", "/api/v1/network/routes", P, json={"name": name, "stops": [
        {"stopId": stops[s], "minutesFromStart": m} for s, _, m in legs]}) for name, legs in C["routes"]}
    types = {key: call("POST", "/api/v1/network/bus-types", P, json=body) for key, body in BUS_TYPES.items()}
    buses = [call("POST", "/api/v1/network/buses", P, json={"registrationNumber": reg, "busTypeId": types[kind]["id"]})
             for reg, kind in C["buses"]]
    offices = {name: call("POST", "/api/v1/network/offices", P, json={"name": name, "stopId": stops[stop]})
               for name, stop in C["offices"]}
    for name, legs in C["routes"]:
        prices = []
        for i in range(len(legs)):
            for j in range(i + 1, len(legs)):
                adult = fare(legs[j][2] - legs[i][2])
                prices.append({"fromPosition": i, "toPosition": j, "adult": adult, "child": round(adult / 2)})
        call("POST", "/api/v1/ticketing/fares", P, json={"routeId": routes[name]["id"], "validFrom": TODAY.isoformat(), "prices": prices})
    call("PUT", "/api/v1/ticketing/refund-policy", P,
         json={"version": -1, "bands": [{"hoursBefore": 24, "percent": 100}, {"hoursBefore": 2, "percent": 50}]})
    every_day = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"]
    timetables = []
    for route, hhmm, kind in C["timetables"]:
        t = call("POST", "/api/v1/timetables", P, json={"routeId": routes[route]["id"], "departureTime": hhmm, "days": every_day,
                                                        "busTypeId": types[kind]["id"], "validFrom": TODAY.isoformat()})
        timetables.append((t, route, hhmm, types[kind]))
    return buses, offices, timetables


# --- 3. two weeks of history ----------------------------------------------------------

def free(busy, who, departs, arrives):
    """First of `who` not on the road (plus an hour to turn round) during the trip; records the trip."""
    for person in who:
        if all(arrives + timedelta(hours=1) <= start or departs >= end + timedelta(hours=1) for start, end in busy.get(person, [])):
            busy.setdefault(person, []).append((departs, arrives))
            return person
    return None


def history(C, company, timetables, buses, offices):
    say("3. Fourteen days of sales history, with each trip's crew")
    staff_keys = [key for key, *_ in C["staff"]]
    ids = psql(f"""SELECT email || '=' || id FROM user_account WHERE email IN ({', '.join(q(email(C, k)) for k in staff_keys)});""")
    user = {line.split("=")[0].split("@")[0]: line.split("=")[1] for line in ids.splitlines()}
    drivers = psql(f"SELECT id FROM driver WHERE company_id = {q(company['id'])} ORDER BY employee_number;").splitlines()
    conductors = [user[k] for k in C["conductors"]]
    supervisor, first_conductor = user[C["supervisor"]], user[C["conductors"][0]]
    legs_of = dict(C["routes"])
    sql = ["BEGIN;"]
    company_id = company["id"]
    agent_office = {a: offices[o]["id"] for a, o in C["agents"].items()}
    agents = list(agent_office)
    bus_by_type = {}
    for b in buses:
        bus_by_type.setdefault(b["busTypeId"], []).append(b["id"])
    for days_ago in range(14, 0, -1):
        day = TODAY - timedelta(days=days_ago)
        weekend = day.weekday() >= 4
        shift = {a: uuid7(datetime.combine(day, dtime(5, 0), ZAMBIA)) for a in agents}
        cash_in = {a: 0 for a in agents}
        refunds_out = {a: 0 for a in agents}
        busy = {}
        tickets_sql, refund_sql = [], []
        for n, (t, route, hhmm, bus_type) in enumerate(sorted(timetables, key=lambda x: x[2])):
            legs = legs_of[route]
            stops = len(legs)
            hour, minute = map(int, hhmm.split(":"))
            departure = datetime.combine(day, dtime(hour, minute), ZAMBIA)
            arrival = departure + timedelta(minutes=legs[-1][2])
            trip_id = uuid7(departure - timedelta(days=2))
            cancelled = days_ago == 9 and route == C["cancel_route"]
            bus = bus_by_type[bus_type["id"]][n % len(bus_by_type[bus_type["id"]])]
            driver = None if cancelled else free(busy, drivers, departure, arrival)
            conductor = None if cancelled else free(busy, conductors, departure, arrival)
            sql.append(f"""INSERT INTO trip (id, company_id, route_id, timetable_id, service_date, departure_at, bus_type_id, bus_id,
                driver_id, conductor_id, status, cancel_reason, cancelled_at, departed_at, created_at, updated_at)
                VALUES ({q(trip_id)}, {q(company_id)}, {q(t['routeId'])}, {q(t['id'])}, {q(day)}, {q(departure.isoformat())},
                {q(bus_type['id'])}, {q(bus)}, {q(driver)}, {q(conductor)}, {q('CANCELLED' if cancelled else 'COMPLETED')},
                {q(C['cancel_reason'] if cancelled else None)}, {q((departure - timedelta(hours=3)).isoformat()) if cancelled else 'NULL'},
                {'NULL' if cancelled else q(departure.isoformat())}, now(), now());""")
            if cancelled:
                continue
            seats = bus_type["seatCount"]
            load = random.uniform(0.62, 0.97) if weekend else random.uniform(0.45, 0.85)
            for seat in random.sample(range(1, seats + 1), int(seats * load)):
                full = random.random() < 0.55
                frm = 0 if full or random.random() < 0.7 else random.randint(0, stops - 2)
                to = stops - 1 if full else random.randint(frm + 1, stops - 1)
                price = fare(legs[to][2] - legs[frm][2]) * 100
                child = random.random() < 0.06
                if child:
                    price //= 2
                agent = agents[0] if random.random() < 0.62 else agents[1]
                sold_at = departure - timedelta(minutes=random.randint(20, 300))
                if sold_at.date() != day:
                    sold_at = datetime.combine(day, dtime(5, 10), ZAMBIA) + timedelta(minutes=random.randint(0, 40))
                r = random.random()
                method = "CASH" if r < 0.58 else "MTN_MOMO" if r < 0.88 else "AIRTEL_MONEY"
                ref = None if method == "CASH" else ("MP" if method == "MTN_MOMO" else "PP") + f"{day:%y%m%d}.{random.randint(1000, 9999)}.{uuid.uuid4().hex[:6].upper()}"
                fate = random.random()
                status = "CANCELLED" if fate < 0.03 else "NO_SHOW" if fate < 0.08 else "BOARDED"
                ticket_id = uuid7(sold_at)
                name = f"{random.choice(FIRST)} {random.choice(LAST)}"
                phone = f"+260 9{random.choice('67')}{random.randint(1, 9)} {random.randint(100, 999)} {random.randint(100, 999)}"
                if method == "CASH":
                    cash_in[agent] += price
                tickets_sql.append(f"""INSERT INTO ticket (id, company_id, reference, trip_id, from_position, to_position, seat_number,
                    passenger_name, passenger_phone, passenger_type, price_ngwee, payment_method, payment_reference, shift_id,
                    sold_by, sold_at, status, boarded_at, boarded_by, cancelled_at, cancelled_by, cancel_reason)
                    VALUES ({q(ticket_id)}, {q(company_id)}, 'TKT-' || {day.year} || '-' || lpad(nextval('ticket_reference_seq')::text, 6, '0'),
                    {q(trip_id)}, {frm}, {to}, {seat}, {q(name)}, {q(None if child else phone)}, {q('CHILD' if child else 'ADULT')},
                    {price}, {q(method)}, {q(ref)}, {q(shift[agent])}, {q(user[agent])}, {q(sold_at.isoformat())}, {q(status)},
                    {q((departure - timedelta(minutes=15)).isoformat()) if status == 'BOARDED' else 'NULL'},
                    {q(conductor or first_conductor) if status == 'BOARDED' else 'NULL'},
                    {q((sold_at + timedelta(minutes=40)).isoformat()) if status == 'CANCELLED' else 'NULL'},
                    {q(user[agent]) if status == 'CANCELLED' else 'NULL'}, {q('Plans changed') if status == 'CANCELLED' else 'NULL'});""")
                if status == "CANCELLED":
                    refunds_out[agent] += price
                    at = sold_at + timedelta(minutes=40)
                    refund_sql.append(f"""INSERT INTO refund (id, company_id, ticket_id, amount_ngwee, basis, status, requested_by, requested_at,
                        decided_by, decided_at, paid_method, paid_shift_id, paid_by, paid_at)
                        VALUES ({q(uuid7(at))}, {q(company_id)}, {q(ticket_id)}, {price}, 'POLICY', 'PAID', {q(user[agent])}, {q(at.isoformat())},
                        {q(supervisor)}, {q((at + timedelta(minutes=10)).isoformat())}, 'CASH', {q(shift[agent])}, {q(user[agent])},
                        {q((at + timedelta(minutes=15)).isoformat())});""")
        for agent, office in agent_office.items():
            expected = cash_in[agent] - refunds_out[agent]
            diff = random.choice([0, 0, 0, 0, 0, -1000, -500, 500])
            reason = None if diff == 0 else ("Change given in error" if diff < 0 else "Customer left change")
            closed = datetime.combine(day, dtime(18, 30), ZAMBIA)
            sql.append(f"""INSERT INTO sales_shift (id, company_id, agent_user_id, office_id, status, opened_at, declared_cash_ngwee,
                declared_at, expected_cash_ngwee, confirmed_by, confirmed_at, difference_reason)
                VALUES ({q(shift[agent])}, {q(company_id)}, {q(user[agent])}, {q(office)}, 'CLOSED',
                {q(datetime.combine(day, dtime(5, 0), ZAMBIA).isoformat())}, {expected + diff}, {q(closed.isoformat())}, {expected},
                {q(supervisor)}, {q((closed + timedelta(minutes=20)).isoformat())}, {q(reason)});""")
        sql.extend(tickets_sql)
        sql.extend(refund_sql)
    sql.append("COMMIT;")
    psql("\n".join(sql))
    say("   " + psql(f"SELECT count(*) || ' past tickets, K' || to_char(sum(price_ngwee)/100.0, 'FM999G999D00') || ' takings' "
                     f"FROM ticket WHERE company_id = {q(company_id)};"))


def backfill_crews(C):
    """For a company seeded before crews existed: puts drivers and conductors on its past trips."""
    legal = q(C["legal"])
    rows = psql(f"""SELECT t.id || '|' || t.departure_at || '|' || r.name FROM trip t JOIN route r ON r.id = t.route_id
        JOIN companies c ON c.id = t.company_id WHERE c.legal_name = {legal} AND t.status = 'COMPLETED'
        AND t.driver_id IS NULL ORDER BY t.departure_at;""").splitlines()
    if not rows:
        return
    drivers = psql(f"""SELECT d.id FROM driver d JOIN companies c ON c.id = d.company_id WHERE c.legal_name = {legal}
        ORDER BY d.employee_number;""").splitlines()
    conductors = psql(f"""SELECT id FROM user_account WHERE email IN ({', '.join(q(email(C, k)) for k in C['conductors'])})
        ORDER BY email;""").splitlines()
    minutes = {name: legs[-1][2] for name, legs in C["routes"]}
    busy, sql = {}, ["BEGIN;"]
    for row in rows:
        trip, at, route = row.split("|")
        departs = datetime.fromisoformat(at.replace(" ", "T"))
        arrives = departs + timedelta(minutes=minutes.get(route, 360))
        driver, conductor = free(busy, drivers, departs, arrives), free(busy, conductors, departs, arrives)
        sql.append(f"UPDATE trip SET driver_id = {q(driver)}, conductor_id = {q(conductor)} WHERE id = {q(trip)};")
    psql("\n".join(sql + ["COMMIT;"]))
    say(f"   crews put on {len(rows)} past trips")


# --- 4. a busy today --------------------------------------------------------------------

def busy_today(C, auth, offices):
    say("4. Today: sales, a refund to approve, a cash-up to check, a cancelled trip")
    first, second = list(C["agents"])
    A1, A2, P = auth[first], auth[second], auth[C["manager"]]
    legs_of = dict(C["routes"])
    now = datetime.now(ZAMBIA)
    trips = call("GET", "/api/v1/trips", P, params={"from": now.date().isoformat(), "to": (now.date() + timedelta(days=1)).isoformat()})
    upcoming = [t for t in trips if t["status"] == "SCHEDULED" and datetime.fromisoformat(t["departureAt"].replace("Z", "+00:00")) > now + timedelta(minutes=30)]
    if not upcoming:
        say("   no trips left today to sell on")
        return
    call("POST", "/api/v1/ticketing/shifts", A1, json={"officeId": offices[C["agents"][first]]["id"]})
    call("POST", "/api/v1/ticketing/shifts", A2, json={"officeId": offices[C["agents"][second]]["id"]})
    sold = []
    for k in range(22):
        t = upcoming[k % min(len(upcoming), 6)]
        agent = A1 if k % 3 else A2
        method = ["CASH", "MTN_MOMO", "CASH", "AIRTEL_MONEY", "CASH"][k % 5]
        seat = 3 + k // max(1, min(len(upcoming), 6)) * 2 + (k % 2)
        stops = len(legs_of[t["routeName"]])
        body = {"tripId": t["id"], "fromPosition": 0, "toPosition": min(stops - 1, 1 + (k % 3)) if k % 4 == 0 else stops - 1,
                "seatNumber": seat, "passengerName": f"{FIRST[k % len(FIRST)]} {LAST[(k * 7) % len(LAST)]}",
                "passengerPhone": f"+260 97{k % 7} 55{k:02d} {100 + k}", "passengerType": "ADULT", "paymentMethod": method,
                "paymentReference": None if method == "CASH" else f"{'MP' if method == 'MTN_MOMO' else 'PP'}{now:%y%m%d}.{4000 + k}.D{k:02d}"}
        r = requests.post(API + "/api/v1/ticketing/sales", headers=dict(agent, **{"Idempotency-Key": str(uuid.uuid4())}), json=body)
        if r.status_code == 201:
            sold.append((agent, r.json()))
    say(f"   {len(sold)} tickets sold today")
    mine = [s for s in sold if s[0] is A1]
    if mine:   # a refund waiting for the supervisor
        _, ticket = mine[0]
        call("POST", f"/api/v1/ticketing/tickets/{ticket['id']}/cancellation", A1, json={"version": ticket["version"], "reason": "Passenger travelling next week instead"})
    # The second agent closes their shift K20 short: a cash-up for the supervisor to check.
    shift = call("GET", "/api/v1/ticketing/shifts/current", A2)
    expected = shift["cashIn"] - shift["cashOut"]
    call("POST", "/api/v1/ticketing/shifts/current/closing", A2, json={"declaredCash": max(0, round(expected - 20, 2))})
    # Tomorrow's last trip on one route is cancelled: its passengers need sorting out.
    tomorrow = sorted([t for t in trips if t["serviceDate"] == (now.date() + timedelta(days=1)).isoformat() and t["routeName"] == C["cancel_route"]],
                      key=lambda t: t["departureAt"])
    if tomorrow:
        t = tomorrow[-1]
        stops = len(legs_of[t["routeName"]])
        for k, name in enumerate(("Thandiwe Moonga", "Kelvin Siame")):
            call("POST", "/api/v1/ticketing/sales", A1, json={"tripId": t["id"], "fromPosition": 0, "toPosition": stops - 1, "seatNumber": 20 + k,
                 "passengerName": name, "passengerPhone": f"+260 966 41{k} 77{k}", "passengerType": "ADULT", "paymentMethod": "CASH"})
        fresh = call("GET", "/api/v1/trips", P, params={"from": t["serviceDate"], "to": t["serviceDate"]})
        t = next(x for x in fresh if x["id"] == t["id"])
        call("POST", f"/api/v1/trips/{t['id']}/cancellation", P, json={"version": t["version"], "reason": C["cancel_reason"]})


# --- 5. crews on today's and tomorrow's trips --------------------------------------------

def crews(C, P):
    """A bus, a driver and a conductor on each trip still to leave today and tomorrow, where free.
    The last trip of tomorrow is left without a driver, so the overview has something to flag."""
    say("5. Crews on today's and tomorrow's trips")
    now = datetime.now(ZAMBIA)
    trips = call("GET", "/api/v1/trips", P, params={"from": now.date().isoformat(), "to": (now.date() + timedelta(days=1)).isoformat()})
    trips = sorted([t for t in trips if t["status"] == "SCHEDULED"
                    and datetime.fromisoformat(t["departureAt"].replace("Z", "+00:00")) > now], key=lambda t: t["departureAt"])
    types = {t["name"]: t["id"] for t in call("GET", "/api/v1/network/bus-types", P)}
    buses = [b for b in call("GET", "/api/v1/network/buses", P) if b["active"]]
    drivers = [d for d in call("GET", "/api/v1/drivers", P) if d["active"]]
    conductors = call("GET", "/api/v1/conductors", P)
    full = 0
    for i, t in enumerate(trips):
        version = t["version"]
        if not t["busId"]:
            for b in [b for b in buses if b["busTypeId"] == types.get(t["busTypeName"])]:
                done = attempt("POST", f"/api/v1/trips/{t['id']}/bus", P, json={"version": version, "busId": b["id"]})
                if done:
                    version = done["version"]
                    break
        if not t["driverId"] and i < len(trips) - 1:
            for d in drivers[i % len(drivers):] + drivers[:i % len(drivers)]:
                done = attempt("POST", f"/api/v1/trips/{t['id']}/driver", P, json={"version": version, "driverId": d["id"]})
                if done:
                    version = done["version"]
                    break
        if not t["conductorId"]:
            for c in conductors[i % max(1, len(conductors)):] + conductors[:i % max(1, len(conductors))]:
                done = attempt("POST", f"/api/v1/trips/{t['id']}/conductor", P, json={"version": version, "conductorId": c["id"]})
                if done:
                    version = done["version"]
                    full += 1
                    break
    say(f"   {len(trips)} trips to come; {full} given a conductor (overlapping trips can't share one)")


# --- 6. online sales (Release 3) ------------------------------------------------------

def go_online(C):
    """Payout account verified after the phone check (R3-13), online sales on. Safe to run again."""
    say("6. Online sales: payout account and switch")
    A = sign_in(owner_email(C))
    settings = call("GET", "/api/v1/company/online-sales", A)
    if settings["listed"]:
        say("   already selling online")
        return
    account = settings.get("payoutAccount")
    if not account or account["status"] != "SUBMITTED":
        method, number, holder = C["payout"]
        account = call("POST", "/api/v1/company/online-sales/payout-account", A, json={
            "method": method, "accountNumber": number, "holderKind": "COMPANY", "holderName": holder})
    # The Compliance Officer phones the number from the approved application before verifying.
    psql(f"UPDATE companies SET contact_phone = coalesce(nullif(contact_phone, ''), {q(C['office_phone'])}) "
         f"WHERE legal_name = {q(C['legal'])}")
    M = sign_in(VERIFIER, VERIFIER_PASSWORD)
    call("POST", f"/api/v1/payout-accounts/{account['id']}/decision", M, json={
        "version": account["version"], "verify": True, "phoneConfirmedWith": f"{C['director']}, director (demo)"})
    settings = call("GET", "/api/v1/company/online-sales", A)
    call("PUT", "/api/v1/company/online-sales", A, json={"version": settings["version"], "enabled": True, "cutoffMinutes": 60})
    say("   selling online; trips appear on Find a bus within a minute")


def seed(C):
    random.seed(C["seed"])
    say(f"\n=== {C['legal']} ===")
    if kc_user(owner_email(C)):
        say("Already set up: adding only what is missing (staff, drivers, crews, online sales).")
        ready_to_sign_in(owner_email(C))
        auth = add_staff(C)
        add_drivers(C, auth[C["manager"]])
        backfill_crews(C)
    else:
        company = create_company(C)
        auth = add_staff(C)
        buses, offices, timetables = set_up(C, auth)
        history(C, company, timetables, buses, offices)
        busy_today(C, auth, offices)
    crews(C, auth[C["manager"]])
    go_online(C)


def check_stack():
    """Stops early, in plain words, when a part of the local stack isn't running."""
    down = []
    for name, url in (("Keycloak (sign-in, port 8180)", f"{KC}/realms/{REALM}"), ("the backend (port 8081)", f"{API}/actuator/health")):
        try:
            requests.get(url, timeout=5)
        except requests.ConnectionError:
            down.append(name)
    if not (os.environ.get("DB_PASSWORD") or os.environ.get("TH_DB_PASSWORD")):
        down.append("DB_PASSWORD is not set (the transithub_app database password)")
    if down:
        sys.exit("Can't seed yet. Not running or not set:\n  - " + "\n  - ".join(down))


def main():
    check_stack()
    say(f"All demo accounts will use the password: {PASSWORD}")
    for C in COMPANIES:
        seed(C)
    say("\nDone. Every demo account below uses this password:")
    say(f"   {PASSWORD}")
    for C in COMPANIES:
        say(f"\n{C['legal']} ({C['name']})")
        key, first, last = C["owner"]
        say(f"   {owner_email(C):<32} {first} {last}, Company Administrator")
        for key, first, last, role in C["staff"]:
            say(f"   {email(C, key):<32} {first} {last}, {role.replace('_', ' ').title()}")
    say("\nTransitHub team (Compliance Officer): the platform sign-ins in your dev logins file.")
    say("Test payments online: a payer number ending in 8 is declined, in 9 never answers, anything else is approved.")
    say("Open http://localhost:5173 and sign in.")


if __name__ == "__main__":
    main()
