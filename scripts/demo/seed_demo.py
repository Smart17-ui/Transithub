"""
TransitHub demo seed: a realistic bus company with staff, routes, buses, fares, a timetable,
two weeks of sales history and a busy "today", for demonstrations.

    python scripts/demo/seed_demo.py

DEVELOPMENT / DEMO ONLY. Needs the local stack (Keycloak, backend on TH_API, PostgreSQL,
Mailpit) as for scripts/system-test/system_test.py, and psql. It:

  1. creates "Mosi Express Coaches" through the real API (sign-up, application, checks by a
     Compliance Officer, approval: company code TH-ZM-…);
  2. adds six staff with demo logins (no authenticator step), the network, buses, offices,
     fares, refund policy and timetable, all through the API;
  3. writes 14 days of past trips, tickets, refunds and closed cash-ups straight into the
     database (the API rightly refuses to sell trips in the past), as the schema owner;
  4. makes today busy through the API: sales by MoMo and cash, a refund waiting for the
     supervisor, a cash-up to check, a cancelled trip with passengers to sort out.

Running it again does nothing if the demo company already exists. All demo accounts use
the password printed at the end (also in DEMO_PASSWORD).
"""
import os
import random
import re
import secrets
import subprocess
import sys
import time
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
DOMAIN = "mosiexpress.example"
ZAMBIA = timezone(timedelta(hours=2))
random.seed(2026)

TEXT = ""
logins = os.environ.get("TH_LOGINS", os.path.expandvars(r"%USERPROFILE%\tools\transithub-dev-logins.txt"))
if os.path.exists(logins):
    TEXT = open(logins, encoding="utf-8").read()
ADMIN_PASSWORD = os.environ.get("KC_ADMIN_PASSWORD") or re.search(r"user: admin\s+password: (\S+)", TEXT).group(1)
VERIFIER = os.environ.get("TH_VERIFIER_USER", "mwila")
VERIFIER_PASSWORD = os.environ.get("TH_VERIFIER_PASSWORD") or re.search(rf"^\s+{VERIFIER}\s+(\S+)", TEXT, re.M).group(1)

STAFF = [  # key, first, last, role
    ("peter", "Peter", "Banda", "OPERATIONS_MANAGER"),
    ("joseph", "Joseph", "Phiri", "TICKET_AGENT"),
    ("natasha", "Natasha", "Zulu", "TICKET_AGENT"),
    ("grace", "Grace", "Tembo", "TICKET_SUPERVISOR"),
    ("moses", "Moses", "Lungu", "CONDUCTOR"),
]
ROUTES = [  # name, [(stop, town, minutes)], fare per minute
    ("Lusaka-Livingstone", [("Lusaka Intercity", "Lusaka", 0), ("Kafue", "Kafue", 60), ("Mazabuka", "Mazabuka", 120),
                            ("Monze", "Monze", 180), ("Choma", "Choma", 250), ("Kalomo", "Kalomo", 330),
                            ("Livingstone", "Livingstone", 420)]),
    ("Lusaka-Chipata", [("Lusaka Intercity", "Lusaka", 0), ("Nyimba", "Nyimba", 240), ("Petauke", "Petauke", 330),
                        ("Katete", "Katete", 420), ("Chipata", "Chipata", 480)]),
    ("Lusaka-Kitwe", [("Lusaka Intercity", "Lusaka", 0), ("Kabwe", "Kabwe", 120), ("Kapiri Mposhi", "Kapiri Mposhi", 180),
                      ("Ndola", "Ndola", 300), ("Kitwe", "Kitwe", 360)]),
]
FIRST = ["Mary", "John", "Ruth", "Chanda", "Mutale", "Bwalya", "Mulenga", "Thandiwe", "Kelvin", "Precious", "Brian", "Esther",
         "Kabwe", "Mwila", "Chilufya", "Lungu", "Nchimunya", "Hope", "Given", "Memory", "Gift", "Patience", "Moses", "Agnes"]
LAST = ["Banda", "Phiri", "Mwale", "Tembo", "Zulu", "Mwansa", "Mulenga", "Sakala", "Chanda", "Lungu", "Daka", "Musonda",
        "Kunda", "Nkhata", "Simwanza", "Hamweemba", "Moonga", "Siame", "Ngoma", "Kalaba"]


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
    user, h = kc_user(email), kc_admin()
    requests.put(f"{KC}/admin/realms/{REALM}/users/{user['id']}/reset-password", headers=h,
                 json={"type": "password", "value": PASSWORD, "temporary": False}).raise_for_status()
    full = requests.get(f"{KC}/admin/realms/{REALM}/users/{user['id']}", headers=h).json()
    full.update({"requiredActions": [], "emailVerified": True})
    requests.put(f"{KC}/admin/realms/{REALM}/users/{user['id']}", headers=h, json=full).raise_for_status()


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


# --- 1. the company ----------------------------------------------------------------

def create_company():
    owner = f"chileshe@{DOMAIN}"
    say("1. Mosi Express Coaches applies and is approved")
    requests.post(f"{KC}/admin/realms/{REALM}/users", headers=kc_admin(), json={
        "username": owner, "email": owner, "firstName": "Chileshe", "lastName": "Mwansa", "enabled": True,
        "emailVerified": True}).raise_for_status()
    ready_to_sign_in(owner)
    A = sign_in(owner)
    call("POST", "/api/v1/me/account", A, json={})
    app = call("POST", "/api/v1/my/applications", A, json={})
    base = f"/api/v1/my/applications/{app['id']}"
    app = call("PUT", f"{base}/details", A, json={"version": app["version"], "details": {
        "legalName": "Mosi Express Coaches Limited", "tradingName": "Mosi Express", "registrationNumber": "120260045871",
        "operatingLicenceNumber": "RSL/LSK/2026/0457", "businessType": "Private limited company", "province": "Lusaka",
        "district": "Lusaka", "physicalAddress": "Stand 14, Intercity Bus Terminus, Dedan Kimathi Road, Lusaka",
        "postalAddress": "P.O. Box 50412, Lusaka", "contactEmail": owner, "contactPhone": "+260 977 410 220"}})
    app = call("POST", f"{base}/representatives", A, json={
        "version": app["version"], "fullName": "Chileshe Mwansa", "idDocumentType": "NRC", "idDocumentNumber": "334512/11/1",
        "capacity": "Managing Director", "phone": "+260 977 410 220", "email": owner, "acknowledgementRequired": True,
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
    for source, ref in (("PACRA", "120260045871"), ("RTSA", "RSL/LSK/2026/0457")):
        r = call("POST", f"{reg}/verification/registry-checks", M, json={
            "version": r["version"], "source": source, "reference": ref, "result": "MATCH", "note": "Checked on the registry portal"})
    for ev in r["evidence"]:
        r = call("POST", f"{reg}/verification/evidence/{ev['id']}/assessment", M,
                 json={"version": r["version"], "outcome": "ACCEPTED", "findings": "Original seen; matches the registry."})
    d = call("POST", f"{reg}/decision/approval", M, json={"version": r["version"],
             "rationale": "PACRA and RTSA records match; licence valid; documents in order."})
    ready_to_sign_in(owner)   # skip the authenticator step for the demo
    say(f"   approved as {d['company']['companyCode']}")
    return owner, d["company"]


# --- 2. staff, network, fares, timetable ----------------------------------------------

def set_up(owner):
    say("2. Staff, routes, buses, offices, fares and timetable")
    ADMIN = sign_in(owner)
    auth = {}
    for key, first, last, role in STAFF:
        email = f"{key}@{DOMAIN}"
        call("POST", "/api/v1/company/staff", ADMIN, json={"email": email, "firstName": first, "lastName": last, "roles": [role]})
        ready_to_sign_in(email)
        auth[key] = sign_in(email)
    P = auth["peter"]
    stops = {}
    for _, legs in ROUTES:
        for name, town, _ in legs:
            if name not in stops:
                stops[name] = call("POST", "/api/v1/network/stops", P, json={"name": name, "town": town})["id"]
    routes = {}
    for name, legs in ROUTES:
        routes[name] = call("POST", "/api/v1/network/routes", P, json={"name": name, "stops": [
            {"stopId": stops[s], "minutesFromStart": m} for s, _, m in legs]})
    coach = call("POST", "/api/v1/network/bus-types", P, json={"name": "Coach 2+2", "seatRows": 15, "seatColumns": "AB-CD"})
    luxury = call("POST", "/api/v1/network/bus-types", P, json={"name": "Luxury 2+1", "seatRows": 12, "seatColumns": "AB-C"})
    buses = [call("POST", "/api/v1/network/buses", P, json={"registrationNumber": reg, "busTypeId": t["id"]})
             for reg, t in (("ALB 4521", coach), ("ALB 7730", coach), ("BAE 1188", coach), ("BCD 9050", luxury), ("BCD 9051", luxury))]
    offices = {name: call("POST", "/api/v1/network/offices", P, json={"name": name, "stopId": stops[stop]})
               for name, stop in (("Intercity Terminus", "Lusaka Intercity"), ("City Market Booth", "Lusaka Intercity"),
                                  ("Livingstone Station", "Livingstone"), ("Kitwe Station", "Kitwe"))}
    today = date.today().isoformat()
    for name, legs in ROUTES:
        prices = []
        for i in range(len(legs)):
            for j in range(i + 1, len(legs)):
                adult = fare(legs[j][2] - legs[i][2])
                prices.append({"fromPosition": i, "toPosition": j, "adult": adult, "child": round(adult / 2)})
        call("POST", "/api/v1/ticketing/fares", P, json={"routeId": routes[name]["id"], "validFrom": today, "prices": prices})
    call("PUT", "/api/v1/ticketing/refund-policy", P,
         json={"version": -1, "bands": [{"hoursBefore": 24, "percent": 100}, {"hoursBefore": 2, "percent": 50}]})
    every_day = ["MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY", "SUNDAY"]
    timetables = []
    for route, hhmm, bus_type in (("Lusaka-Livingstone", "06:00", coach), ("Lusaka-Livingstone", "14:00", luxury),
                                  ("Lusaka-Chipata", "07:00", coach), ("Lusaka-Kitwe", "08:00", coach), ("Lusaka-Kitwe", "16:00", coach)):
        t = call("POST", "/api/v1/timetables", P, json={"routeId": routes[route]["id"], "departureTime": hhmm, "days": every_day,
                                                        "busTypeId": bus_type["id"], "validFrom": today})
        timetables.append((t, route, hhmm, bus_type, len(dict(ROUTES)[route])))
    return auth, routes, buses, offices, timetables, coach, luxury


# --- 3. two weeks of history ----------------------------------------------------------

def history(company, timetables, buses, offices):
    say("3. Fourteen days of sales history")
    ids = psql(f"""SELECT email || '=' || id FROM user_account WHERE email IN
                   ({', '.join(q(f'{k}@{DOMAIN}') for k, *_ in STAFF)});""")
    user = {line.split("=")[0].split("@")[0]: line.split("=")[1] for line in ids.splitlines()}
    sql = ["BEGIN;"]
    company_id = company["id"]
    agent_office = {"joseph": offices["Intercity Terminus"]["id"], "natasha": offices["City Market Booth"]["id"]}
    bus_by_type = {}
    for b in buses:
        bus_by_type.setdefault(b["busTypeId"], []).append(b["id"])
    for days_ago in range(14, 0, -1):
        day = date.today() - timedelta(days=days_ago)
        weekend = day.weekday() >= 4
        shift = {}
        cash_in = {a: 0 for a in agent_office}
        refunds_out = {a: 0 for a in agent_office}
        for agent, office in agent_office.items():
            shift[agent] = uuid7(datetime.combine(day, dtime(5, 0), ZAMBIA))
        tickets_sql, refund_sql = [], []
        for n, (t, route, hhmm, bus_type, stops) in enumerate(timetables):
            hour, minute = map(int, hhmm.split(":"))
            departure = datetime.combine(day, dtime(hour, minute), ZAMBIA)
            trip_id = uuid7(departure - timedelta(days=2))
            cancelled = days_ago == 9 and route == "Lusaka-Chipata"
            bus = bus_by_type[bus_type["id"]][n % len(bus_by_type[bus_type["id"]])]
            sql.append(f"""INSERT INTO trip (id, company_id, route_id, timetable_id, service_date, departure_at, bus_type_id, bus_id,
                status, cancel_reason, cancelled_at, departed_at, created_at, updated_at)
                VALUES ({q(trip_id)}, {q(company_id)}, {q(t['routeId'])}, {q(t['id'])}, {q(day)}, {q(departure.isoformat())},
                {q(bus_type['id'])}, {q(bus)}, {q('CANCELLED' if cancelled else 'COMPLETED')},
                {q('Bus broke down at Rufunsa' if cancelled else None)}, {q((departure - timedelta(hours=3)).isoformat()) if cancelled else 'NULL'},
                {'NULL' if cancelled else q(departure.isoformat())}, now(), now());""")
            if cancelled:
                continue
            seats = bus_type["seatCount"]
            load = random.uniform(0.62, 0.97) if weekend else random.uniform(0.45, 0.85)
            for seat in random.sample(range(1, seats + 1), int(seats * load)):
                full = random.random() < 0.55
                frm = 0 if full or random.random() < 0.7 else random.randint(0, stops - 2)
                to = stops - 1 if full else random.randint(frm + 1, stops - 1)
                legs = dict(ROUTES)[route]
                price = fare(legs[to][2] - legs[frm][2]) * 100
                child = random.random() < 0.06
                if child:
                    price //= 2
                agent = "joseph" if random.random() < 0.62 else "natasha"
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
                    {q(user['moses']) if status == 'BOARDED' else 'NULL'},
                    {q((sold_at + timedelta(minutes=40)).isoformat()) if status == 'CANCELLED' else 'NULL'},
                    {q(user[agent]) if status == 'CANCELLED' else 'NULL'}, {q('Plans changed') if status == 'CANCELLED' else 'NULL'});""")
                if status == "CANCELLED":
                    refunds_out[agent] += price
                    at = sold_at + timedelta(minutes=40)
                    refund_sql.append(f"""INSERT INTO refund (id, company_id, ticket_id, amount_ngwee, basis, status, requested_by, requested_at,
                        decided_by, decided_at, paid_method, paid_shift_id, paid_by, paid_at)
                        VALUES ({q(uuid7(at))}, {q(company_id)}, {q(ticket_id)}, {price}, 'POLICY', 'PAID', {q(user[agent])}, {q(at.isoformat())},
                        {q(user['grace'])}, {q((at + timedelta(minutes=10)).isoformat())}, 'CASH', {q(shift[agent])}, {q(user[agent])},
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
                {q(user['grace'])}, {q((closed + timedelta(minutes=20)).isoformat())}, {q(reason)});""")
        sql.extend(tickets_sql)
        sql.extend(refund_sql)
    sql.append("COMMIT;")
    psql("\n".join(sql))
    say("   " + psql(f"SELECT count(*) || ' past tickets, K' || to_char(sum(price_ngwee)/100.0, 'FM999G999D00') || ' takings' "
                     f"FROM ticket WHERE company_id = {q(company_id)};"))


# --- 4. a busy today --------------------------------------------------------------------

def today(auth, offices, buses, coach):
    say("4. Today: sales, a refund to approve, a cash-up to check, a cancelled trip")
    J, N, P = auth["joseph"], auth["natasha"], auth["peter"]
    now = datetime.now(ZAMBIA)
    trips = call("GET", "/api/v1/trips", P, params={"from": now.date().isoformat(), "to": (now.date() + timedelta(days=1)).isoformat()})
    upcoming = [t for t in trips if t["status"] == "SCHEDULED" and datetime.fromisoformat(t["departureAt"].replace("Z", "+00:00")) > now + timedelta(minutes=30)]
    coach_buses = [b for b in buses if b["busTypeId"] == coach["id"]]
    for i, t in enumerate(upcoming[:4]):
        if t["busTypeName"].startswith("Coach"):
            call("POST", f"/api/v1/trips/{t['id']}/bus", P, json={"version": t["version"], "busId": coach_buses[i % len(coach_buses)]["id"]})
    call("POST", "/api/v1/ticketing/shifts", J, json={"officeId": offices["Intercity Terminus"]["id"]})
    call("POST", "/api/v1/ticketing/shifts", N, json={"officeId": offices["City Market Booth"]["id"]})
    sold = []
    for k in range(22):
        t = upcoming[k % min(len(upcoming), 6)]
        agent = J if k % 3 else N
        method = ["CASH", "MTN_MOMO", "CASH", "AIRTEL_MONEY", "CASH"][k % 5]
        seat = 3 + k // max(1, min(len(upcoming), 6)) * 2 + (k % 2)
        body = {"tripId": t["id"], "fromPosition": 0, "toPosition": 1 + (k % 3) if k % 4 == 0 else len(dict(ROUTES)[t["routeName"]]) - 1,
                "seatNumber": seat, "passengerName": f"{FIRST[k % len(FIRST)]} {LAST[(k * 7) % len(LAST)]}",
                "passengerPhone": f"+260 97{k % 7} 55{k:02d} {100 + k}", "passengerType": "ADULT", "paymentMethod": method,
                "paymentReference": None if method == "CASH" else f"{'MP' if method == 'MTN_MOMO' else 'PP'}{now:%y%m%d}.{4000 + k}.D{k:02d}"}
        r = requests.post(API + "/api/v1/ticketing/sales", headers=dict(agent, **{"Idempotency-Key": str(uuid.uuid4())}), json=body)
        if r.status_code == 201:
            sold.append((agent, r.json()))
    say(f"   {len(sold)} tickets sold today")
    # A refund waiting for Grace.
    agent, ticket = next(s for s in sold if s[0] is J)
    call("POST", f"/api/v1/ticketing/tickets/{ticket['id']}/cancellation", J, json={"version": ticket["version"], "reason": "Passenger travelling next week instead"})
    # Natasha closes her shift K20 short: a cash-up for Grace to check.
    shift = call("GET", "/api/v1/ticketing/shifts/current", N)
    expected = shift["cashIn"] - shift["cashOut"]
    call("POST", "/api/v1/ticketing/shifts/current/closing", N, json={"declaredCash": max(0, round(expected - 20, 2))})
    # Tomorrow's 16:00 to Kitwe is cancelled: its passengers need sorting out.
    tomorrow = [t for t in trips if t["serviceDate"] == (now.date() + timedelta(days=1)).isoformat() and t["routeName"] == "Lusaka-Kitwe"
                and t["departureAt"].endswith("14:00:00Z")]
    if tomorrow:
        t = tomorrow[0]
        call("POST", "/api/v1/ticketing/shifts", N, expect=(201, 409), json={"officeId": offices["City Market Booth"]["id"]})
        for k, name in enumerate(("Thandiwe Moonga", "Kelvin Siame")):
            call("POST", "/api/v1/ticketing/sales", J, json={"tripId": t["id"], "fromPosition": 0, "toPosition": 4, "seatNumber": 20 + k,
                 "passengerName": name, "passengerPhone": f"+260 966 41{k} 77{k}", "passengerType": "ADULT", "paymentMethod": "CASH"})
        fresh = call("GET", "/api/v1/trips", P, params={"from": t["serviceDate"], "to": t["serviceDate"]})
        t = next(x for x in fresh if x["id"] == t["id"])
        call("POST", f"/api/v1/trips/{t['id']}/cancellation", P, json={"version": t["version"], "reason": "Bus ALB 7730 failed its brake inspection"})


# --- 5. online sales (Release 3) ------------------------------------------------------

def go_online(owner):
    """Payout account verified after the phone check (R3-13), online sales on. Safe to run again."""
    say("5. Online sales: payout account and switch")
    A = sign_in(owner)
    settings = call("GET", "/api/v1/company/online-sales", A)
    if settings["listed"]:
        say("   already selling online")
        return
    account = settings.get("payoutAccount")
    if not account or account["status"] != "SUBMITTED":
        account = call("POST", "/api/v1/company/online-sales/payout-account", A, json={
            "method": "MTN_MOMO", "accountNumber": "0966 410 410", "holderKind": "COMPANY",
            "holderName": "Mosi Express Coaches Ltd"})
    # The Compliance Officer phones the number from the approved application before verifying.
    psql("UPDATE companies SET contact_phone = coalesce(nullif(contact_phone, ''), '+260 213 320 000') "
         f"WHERE legal_name LIKE 'Mosi Express%'")
    M = sign_in(VERIFIER, VERIFIER_PASSWORD)
    call("POST", f"/api/v1/payout-accounts/{account['id']}/decision", M, json={
        "version": account["version"], "verify": True, "phoneConfirmedWith": "Chileshe Mwansa, director (demo)"})
    settings = call("GET", "/api/v1/company/online-sales", A)
    call("PUT", "/api/v1/company/online-sales", A, json={
        "version": settings["version"], "enabled": True, "cutoffMinutes": 60})
    say("   selling online; trips appear on Find a bus within a minute")
    say("   test payments: a payer number ending in 8 is declined, in 9 never answers, anything else is approved")


def main():
    owner = f"chileshe@{DOMAIN}"
    if kc_user(owner):
        say("The demo company already exists (sign-ins use DEMO_PASSWORD).")
        go_online(owner)
        say("Logins:")
    else:
        owner, company = create_company()
        auth, routes, buses, offices, timetables, coach, luxury = set_up(owner)
        history(company, timetables, buses, offices)
        today(auth, offices, buses, coach)
        go_online(owner)
        say("\nDone. Logins (all use the same password):")
    say(f"   password: {PASSWORD}")
    say(f"   chileshe@{DOMAIN}  Company Administrator (Mosi Express)")
    for key, first, last, role in STAFF:
        say(f"   {key}@{DOMAIN:<22} {first} {last}, {role.replace('_', ' ').title()}")
    say("   Open http://localhost:5173 and sign in.")


if __name__ == "__main__":
    main()
