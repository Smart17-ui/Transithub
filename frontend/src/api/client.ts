import type {
  CompanyStaffMember, Conductor, Driver, PhotoStamp, DriverDetails, Overview, ActivityFeed, SalesReport, Refund, ShiftReview, Fare, RefundPolicy, SalesShift, SeatMap, Ticket, SaleInput, Timetable, TripSummary, NetworkStop, NetworkRoute, BusType, Bus, TicketOffice,
  DraftSnapshot, QuarantinedItem, SyncConflict, StaffUser, Application, ApplicationSummary, AssessmentOutcome, AuditPage, Company, CompanyDetails, Declaration, DecisionSummary, DuplicateFlag, Enquiry, EnquiryPage, EvidenceType, Me, NewEnquiry,
  Registration, RegistrationList, RegistrationStatus, RegistryResult, RegistrySource, RepresentativeInput, StaffMember,
  VerificationSummary, OnlineSalesSettings, PayoutAccount, PayoutMethod, PayoutReview, CommissionRate, TripOffer, PublicSeatMap, HoldPassenger, OnlineBooking, TicketSet, ManagedBooking, CommissionStatement, CommissionCompanyRow, Profile, MySettings,
} from './types'

const baseUrl = import.meta.env.VITE_API_BASE_URL || ''

/** An error from the API, carrying the RFC 9457 problem `code` the backend sets on every error. */
export class ApiProblem extends Error {
  readonly status: number
  readonly code?: string
  readonly missing?: string[]

  constructor(message: string, status: number, code?: string, missing?: string[]) {
    super(message)
    this.status = status
    this.code = code
    this.missing = missing
  }
}

/**
 * Called when the sign-in is really over: the server refused the token (401) and a fresh
 * one couldn't be had, because the sign-in service ended the session (30 minutes idle,
 * 10 hours at most). The app then signs the person out and sends them to the sign-in page,
 * instead of leaving them on a page that can no longer load anything.
 */
let sessionEndedHandler: (() => void) | null = null
export function onSessionEnded(handler: () => void) {
  sessionEndedHandler = handler
}

/**
 * Gets a fresh access token from the sign-in service, or null if the session is over. Set
 * by the app. An access token lasts only minutes and is renewed in the background, but a
 * browser slows timers in a tab left in the background (or a sleeping laptop), so a page
 * can wake up holding an expired one: that is not the end of the session.
 */
let tokenRenewer: (() => Promise<string | null>) | null = null
export function onRenewToken(renew: () => Promise<string | null>) {
  tokenRenewer = renew
}

// Pages that wake up together share one renewal.
let renewing: Promise<string | null> | null = null
function renewOnce(): Promise<string | null> {
  if (!tokenRenewer) return Promise.resolve(null)
  renewing ??= tokenRenewer().catch(() => null).finally(() => { renewing = null })
  return renewing
}

async function send(path: string, token: string, init: RequestInit = {}): Promise<Response> {
  const isForm = init.body instanceof FormData
  const attempt = (bearer: string) => fetch(`${baseUrl}${path}`, {
    ...init,
    headers: {
      Accept: 'application/json',
      Authorization: `Bearer ${bearer}`,
      ...(init.body && !isForm ? { 'Content-Type': 'application/json' } : {}),
      ...init.headers,
    },
  })
  let response = await attempt(token)
  if (response.status === 401) {
    // The token may just have expired: renew it once and try again before giving up.
    const fresh = await renewOnce()
    if (fresh) response = await attempt(fresh)
    if (response.status === 401 && sessionEndedHandler) sessionEndedHandler()
  }
  if (!response.ok) {
    const body = await response.json().catch(() => null) as
      | { title?: string; detail?: string; code?: string; missing?: string[] }
      | null
    throw new ApiProblem(body?.detail || body?.title || `Request failed (${response.status})`,
      response.status, body?.code, body?.missing)
  }
  return response
}

async function request<T>(path: string, token: string, init: RequestInit = {}): Promise<T> {
  return (await send(path, token, init)).json() as Promise<T>
}

/** A GET for visitors who are not signed in (the public marketplace and online bookings). */
async function publicGet<T>(path: string, headers: Record<string, string> = {}): Promise<T> {
  return publicSend<T>(path, 'GET', undefined, headers)
}

async function publicSend<T>(path: string, method: 'GET' | 'POST', body?: unknown, headers: Record<string, string> = {}): Promise<T> {
  const response = await fetch(`${baseUrl}${path}`, {
    method,
    headers: { Accept: 'application/json', ...(body !== undefined ? { 'Content-Type': 'application/json' } : {}), ...headers },
    body: body !== undefined ? JSON.stringify(body) : undefined,
  })
  if (!response.ok) {
    const body = await response.json().catch(() => null) as { detail?: string; title?: string; code?: string } | null
    throw new ApiProblem(body?.detail || body?.title || `Request failed (${response.status})`, response.status, body?.code)
  }
  return response.json() as Promise<T>
}

const reg = (id: string) => `/api/v1/registrations/${encodeURIComponent(id)}`

/**
 * Where a registration's commands go: the staff API, or for a self-service
 * application the applicant's own API (`basePath`), so the same capture dialogs
 * serve both.
 */
const at = (r: { id: string; basePath?: string }) =>
  `${r.basePath ?? '/api/v1/registrations'}/${encodeURIComponent(r.id)}`

function post<T>(path: string, token: string, body: unknown): Promise<T> {
  return request<T>(path, token, { method: 'POST', body: JSON.stringify(body) })
}

export type ListQuery = { statuses: RegistrationStatus[]; search?: string; page?: number; size?: number }

export const APPLICATIONS = '/api/v1/my/applications'

/** Hands a file to the browser's download. */
export function saveBlob(blob: Blob, fileName: string) {
  const url = URL.createObjectURL(blob)
  const link = document.createElement('a')
  link.href = url
  link.download = fileName
  link.click()
  setTimeout(() => URL.revokeObjectURL(url), 10_000)
}

export const api = {
  // Registrations
  listRegistrations: (token: string, query: ListQuery) => {
    const params = new URLSearchParams()
    query.statuses.forEach((status) => params.append('status', status))
    if (query.search?.trim()) params.set('search', query.search.trim())
    params.set('page', String(query.page ?? 0))
    params.set('size', String(query.size ?? 25))
    return request<RegistrationList>(`/api/v1/registrations?${params}`, token)
  },
  startRegistration: (token: string, details: CompanyDetails) =>
    post<Registration>('/api/v1/registrations', token, { channel: 'ONLINE', details }),
  getRegistration: (token: string, id: string) => request<Registration>(reg(id), token),
  updateDetails: (token: string, registration: Registration, details: CompanyDetails) =>
    request<Registration>(`${at(registration)}/details`, token, {
      method: 'PUT',
      body: JSON.stringify({ version: registration.version, details }),
    }),
  submit: (token: string, registration: Registration) =>
    post<{ registration: Registration }>(`${reg(registration.id)}/submission`, token, { version: registration.version }),
  withdraw: (token: string, registration: Registration, reason: string) =>
    post<Registration>(`${reg(registration.id)}/withdrawal`, token,
      { version: registration.version, reason, representativeInstructionConfirmed: true }),
  // Draft capture: representatives, evidence, signatures (AC-R1-CAP-02, -06, AC-R1-ACK-01…04)
  addRepresentative: (token: string, r: Registration, rep: RepresentativeInput) =>
    post<Registration>(`${at(r)}/representatives`, token, { version: r.version, ...rep }),
  updateRepresentative: (token: string, r: Registration, representativeId: string, rep: RepresentativeInput) =>
    request<Registration>(`${at(r)}/representatives/${encodeURIComponent(representativeId)}`, token,
      { method: 'PUT', body: JSON.stringify({ version: r.version, ...rep }) }),
  removeRepresentative: (token: string, r: Registration, representativeId: string) =>
    request<Registration>(`${at(r)}/representatives/${encodeURIComponent(representativeId)}?version=${r.version}`, token,
      { method: 'DELETE' }),
  attachEvidence: (token: string, r: Registration, evidenceType: EvidenceType, file: File) => {
    const form = new FormData()
    form.set('version', String(r.version))
    form.set('evidenceType', evidenceType)
    form.set('file', file)
    return request<Registration>(`${at(r)}/evidence`, token, { method: 'POST', body: form })
  },
  removeEvidence: (token: string, r: Registration, evidenceId: string) =>
    request<Registration>(`${at(r)}/evidence/${encodeURIComponent(evidenceId)}?version=${r.version}`, token,
      { method: 'DELETE' }),
  declaration: (token: string) => request<Declaration>('/api/v1/registrations/declaration', token),
  acknowledge: (token: string, r: Registration, representativeId: string, declarationVersion: string, signature: Blob) => {
    const form = new FormData()
    form.set('version', String(r.version))
    form.set('declarationVersion', declarationVersion)
    form.set('signature', signature, 'signature.png')
    return request<Registration>(`${at(r)}/representatives/${encodeURIComponent(representativeId)}/acknowledgement`, token,
      { method: 'POST', body: form })
  },
  refuse: (token: string, r: Registration, representativeId: string, reason: string) =>
    post<Registration>(`${at(r)}/representatives/${encodeURIComponent(representativeId)}/refusal`, token,
      { version: r.version, reason }),

  duplicateFlags: (token: string, id: string) => request<DuplicateFlag[]>(`${reg(id)}/duplicate-flags`, token),
  audit: (token: string, id: string) => request<AuditPage>(`${reg(id)}/audit-events?limit=100&offset=0`, token),

  /** An evidence file's bytes, fetched with the user's token (for preview or download). */
  evidenceBlob: async (token: string, registrationId: string, evidenceId: string, basePath?: string) =>
    (await send(`${at({ id: registrationId, basePath })}/evidence/${encodeURIComponent(evidenceId)}/content`,
      token, { headers: { Accept: '*/*' } })).blob(),

  /** Downloads an evidence file through the authenticated API and hands it to the browser. */
  downloadEvidence: async (token: string, registrationId: string, evidenceId: string, fileName: string, basePath?: string) => {
    const blob = await api.evidenceBlob(token, registrationId, evidenceId, basePath)
    saveBlob(blob, fileName)
  },

  // Verification (AC-R1-VER-01…07)
  verification: (token: string, id: string) => request<VerificationSummary>(`${reg(id)}/verification`, token),
  verifierCandidates: (token: string, id: string) => request<StaffMember[]>(`${reg(id)}/verifier-candidates`, token),
  assignVerifier: (token: string, r: Registration, verifierId: string, reason: string) =>
    post<Registration>(`${reg(r.id)}/verification/assignment`, token,
      { version: r.version, verifierId, reason: reason || null }),
  assessEvidence: (token: string, r: Registration, evidenceId: string, outcome: AssessmentOutcome, findings: string) =>
    post<Registration>(`${reg(r.id)}/verification/evidence/${encodeURIComponent(evidenceId)}/assessment`, token,
      { version: r.version, outcome, findings: findings || null }),
  reviewDuplicate: (token: string, r: Registration, flagId: string, outcome: 'NOT_DUPLICATE' | 'DUPLICATE', note: string) =>
    post<Registration>(`${reg(r.id)}/duplicate-flags/${encodeURIComponent(flagId)}/review`, token,
      { version: r.version, outcome, note }),
  requestInformation: (token: string, r: Registration, description: string, dueDate: string) =>
    post<Registration>(`${reg(r.id)}/information-requests`, token, { version: r.version, description, dueDate }),
  attachRequestedEvidence: (token: string, r: Registration, requestId: string, evidenceType: EvidenceType, file: File) => {
    const form = new FormData()
    form.set('version', String(r.version))
    form.set('evidenceType', evidenceType)
    form.set('file', file)
    return request<Registration>(`${reg(r.id)}/information-requests/${encodeURIComponent(requestId)}/evidence`, token,
      { method: 'POST', body: form })
  },
  provideInformation: (token: string, r: Registration, requestId: string, response: string) =>
    post<Registration>(`${reg(r.id)}/information-requests/${encodeURIComponent(requestId)}/response`, token,
      { version: r.version, response }),
  takeVerification: (token: string, r: Registration) =>
    post<Registration>(`${reg(r.id)}/verification/take`, token, { version: r.version }),
  recordRegistryCheck: (token: string, r: Registration, source: RegistrySource, reference: string, result: RegistryResult, note: string) =>
    post<Registration>(`${reg(r.id)}/verification/registry-checks`, token,
      { version: r.version, source, reference, result, note: note || null }),

  // Decision by the checker (AC-R1-DEC-03…05)
  decision: (token: string, id: string) => request<DecisionSummary>(`${reg(id)}/decision`, token),
  approve: (token: string, r: Registration, rationale: string) =>
    post<{ registration: Registration; company: Company }>(`${reg(r.id)}/decision/approval`, token,
      { version: r.version, rationale }),
  reject: (token: string, r: Registration, reasons: string) =>
    post<Registration>(`${reg(r.id)}/decision/rejection`, token, { version: r.version, reasons }),

  getCompany: (token: string, companyId: string) =>
    request<Company>(`/api/v1/companies/${encodeURIComponent(companyId)}`, token),

  // The public marketplace (Release 3 §5.2): no sign-in, so no token is attached.
  publicTowns: () => publicGet<string[]>('/api/v1/public/towns'),
  publicTrips: (from: string, to: string, date: string) =>
    publicGet<TripOffer[]>(`/api/v1/public/trips?${new URLSearchParams({ from, to, date })}`),
  publicSeatMap: (tripId: string, from: number, to: number) =>
    publicGet<PublicSeatMap>(`/api/v1/public/trips/${encodeURIComponent(tripId)}/seats?from=${from}&to=${to}`),
  holdSeats: (body: { tripId: string; fromPosition: number; toPosition: number; phone: string; passengers: HoldPassenger[] }) =>
    publicSend<{ booking: OnlineBooking; accessToken: string }>('/api/v1/public/bookings', 'POST', body),
  publicBooking: (id: string, token: string) =>
    publicGet<OnlineBooking>(`/api/v1/public/bookings/${encodeURIComponent(id)}`, { 'X-Booking-Token': token }),
  /** Only the network and the payer's number are sent: the amount and where the money goes are the server's. */
  payBooking: (id: string, token: string, network: 'MTN_MOMO' | 'AIRTEL_MONEY' | 'ZAMTEL_MONEY', payerPhone: string | null) =>
    publicSend<OnlineBooking>(`/api/v1/public/bookings/${encodeURIComponent(id)}/payment`, 'POST', { network, payerPhone }, { 'X-Booking-Token': token }),
  checkBooking: (id: string, token: string) =>
    publicSend<OnlineBooking>(`/api/v1/public/bookings/${encodeURIComponent(id)}/check`, 'POST', {}, { 'X-Booking-Token': token }),
  manageCode: (reference: string, phone: string) =>
    publicSend<{ message: string }>('/api/v1/public/manage/code', 'POST', { reference, phone }),
  manageSession: (reference: string, phone: string, code: string) =>
    publicSend<{ token: string; expiresAt: string }>('/api/v1/public/manage/session', 'POST', { reference, phone, code }),
  managedBooking: (session: string) => publicGet<ManagedBooking>('/api/v1/public/manage/booking', { 'X-Manage-Token': session }),
  manageCancel: (session: string, ticketReference: string) =>
    publicSend<ManagedBooking>(`/api/v1/public/manage/tickets/${encodeURIComponent(ticketReference)}/cancellation`, 'POST', {}, { 'X-Manage-Token': session }),
  manageName: (session: string, ticketReference: string, name: string, idNumber: string | null) =>
    publicSend<ManagedBooking>(`/api/v1/public/manage/tickets/${encodeURIComponent(ticketReference)}/name`, 'POST', { name, idNumber }, { 'X-Manage-Token': session }),
  ticketsByLink: (link: string) => publicGet<TicketSet>(`/api/v1/public/tickets/${encodeURIComponent(link)}`),
  releaseBooking: (id: string, token: string) =>
    publicSend<OnlineBooking>(`/api/v1/public/bookings/${encodeURIComponent(id)}/release`, 'POST', {}, { 'X-Booking-Token': token }),

  // Website enquiries
  /** Sent by visitors who are not signed in, so no token is attached. */
  submitEnquiry: async (enquiry: NewEnquiry) => {
    const response = await fetch(`${baseUrl}/api/v1/public/enquiries`, {
      method: 'POST',
      headers: { Accept: 'application/json', 'Content-Type': 'application/json' },
      body: JSON.stringify(enquiry),
    })
    if (!response.ok) {
      const body = await response.json().catch(() => null) as { detail?: string; title?: string; code?: string } | null
      throw new ApiProblem(body?.detail || body?.title || `Request failed (${response.status})`, response.status, body?.code)
    }
    return response.json() as Promise<{ reference: string | null }>
  },
  enquiries: (token: string, status: 'NEW' | 'RESOLVED' | null) =>
    request<EnquiryPage>(`/api/v1/enquiries?limit=200${status ? `&status=${status}` : ''}`, token),
  resolveEnquiry: (token: string, id: string) =>
    post<Enquiry>(`/api/v1/enquiries/${encodeURIComponent(id)}/resolution`, token, {}),

  // Self-service applications (Release 1 §9): the applicant's own, nothing else.
  myApplications: (token: string) => request<ApplicationSummary[]>(APPLICATIONS, token),
  startApplication: (token: string) => post<Application>(APPLICATIONS, token, {}),
  getApplication: (token: string, id: string) => request<Application>(`${APPLICATIONS}/${encodeURIComponent(id)}`, token),
  submitApplication: (token: string, a: Application) =>
    post<Application>(`${APPLICATIONS}/${encodeURIComponent(a.id)}/submission`, token, { version: a.version }),
  takeBackApplication: (token: string, a: Application) =>
    post<Application>(`${APPLICATIONS}/${encodeURIComponent(a.id)}/take-back`, token, { version: a.version }),
  attachRequestedDocument: (token: string, a: Application, requestId: string, evidenceType: EvidenceType, file: File) => {
    const form = new FormData()
    form.set('version', String(a.version))
    form.set('evidenceType', evidenceType)
    form.set('file', file)
    return request<Application>(`${APPLICATIONS}/${encodeURIComponent(a.id)}/information-requests/${encodeURIComponent(requestId)}/evidence`,
      token, { method: 'POST', body: form })
  },
  respondToRequest: (token: string, a: Application, requestId: string, response: string) =>
    post<Application>(`${APPLICATIONS}/${encodeURIComponent(a.id)}/information-requests/${encodeURIComponent(requestId)}/response`,
      token, { version: a.version, response }),
  withdrawApplication: (token: string, a: Application, reason: string) =>
    post<Application>(`${APPLICATIONS}/${encodeURIComponent(a.id)}/withdrawal`, token, { version: a.version, reason }),

  /** AC-R1-EST-05: the signed-in person accepts a Company Administrator invitation. */
  acceptInvitation: (token: string, invitationToken: string) =>
    post<{ companyId: string; userId: string }>('/api/v1/invitations/acceptance', token, { token: invitationToken }),

  // Offline sync: quarantine (#7a) and conflicts (AC-R1-SYN-05, -06)
  quarantine: (token: string) => request<QuarantinedItem[]>('/api/v1/sync/quarantine', token),
  quarantinedData: (token: string, id: string) => request<DraftSnapshot>(`/api/v1/sync/quarantine/${encodeURIComponent(id)}`, token),
  syncOfficers: (token: string) => request<StaffMember[]>('/api/v1/sync/officers', token),
  releaseQuarantineAsDraft: (token: string, id: string, officerId: string, note: string) =>
    post<Registration>(`/api/v1/sync/quarantine/${encodeURIComponent(id)}/draft`, token, { officerId, note }),
  closeQuarantine: (token: string, id: string, reason: string) =>
    send(`/api/v1/sync/quarantine/${encodeURIComponent(id)}/closure`, token, { method: 'POST', body: JSON.stringify({ reason }) }).then(() => undefined),
  syncConflicts: (token: string, id: string) => request<SyncConflict[]>(`${reg(id)}/sync-conflicts`, token),
  resolveConflict: (token: string, r: Registration, conflictId: string, resolution: 'KEEP_SERVER' | 'USE_DEVICE', reason: string) =>
    post<Registration>(`${reg(r.id)}/sync-conflicts/${encodeURIComponent(conflictId)}/resolution`, token, { resolution, reason }),

  // Staff management (backlog #4): Platform Administrators only
  staffUsers: (token: string) => request<StaffUser[]>('/api/v1/staff/users', token),
  addStaff: (token: string, body: { email: string; firstName: string; lastName: string; roles: string[] }) =>
    post<{ userId: string; reusedExistingAccount: boolean }>('/api/v1/staff/users', token, body),
  grantStaffRole: (token: string, userId: string, role: string) =>
    send(`/api/v1/staff/users/${encodeURIComponent(userId)}/roles`, token, { method: 'POST', body: JSON.stringify({ role }) }).then(() => undefined),
  revokeStaffRole: (token: string, userId: string, role: string, reason: string) =>
    send(`/api/v1/staff/users/${encodeURIComponent(userId)}/roles/${role}/revocation`, token, { method: 'POST', body: JSON.stringify({ reason }) }).then(() => undefined),
  setStaffEnabled: (token: string, userId: string, enabled: boolean, reason: string) =>
    send(`/api/v1/staff/users/${encodeURIComponent(userId)}/${enabled ? 'enable' : 'disable'}`, token, { method: 'POST', body: JSON.stringify({ reason }) }).then(() => undefined),
  resendStaffSetup: (token: string, userId: string) =>
    send(`/api/v1/staff/users/${encodeURIComponent(userId)}/setup-email`, token, { method: 'POST' }).then(() => undefined),

  // A company's network and fleet (Release 2 §5.2)
  stops: (token: string) => request<NetworkStop[]>('/api/v1/network/stops', token),
  createStop: (token: string, body: { name: string; town: string }) => post<NetworkStop>('/api/v1/network/stops', token, body),
  updateStop: (token: string, id: string, body: { version: number; name: string; town: string; active: boolean }) =>
    request<NetworkStop>(`/api/v1/network/stops/${encodeURIComponent(id)}`, token, { method: 'PUT', body: JSON.stringify(body) }),
  routes: (token: string) => request<NetworkRoute[]>('/api/v1/network/routes', token),
  createRoute: (token: string, body: { name: string; stops: { stopId: string; minutesFromStart: number }[] }) =>
    post<NetworkRoute>('/api/v1/network/routes', token, body),
  setRouteActive: (token: string, id: string, body: { version: number; active: boolean }) =>
    request<NetworkRoute>(`/api/v1/network/routes/${encodeURIComponent(id)}/active`, token, { method: 'PUT', body: JSON.stringify(body) }),
  busTypes: (token: string) => request<BusType[]>('/api/v1/network/bus-types', token),
  createBusType: (token: string, body: { name: string; seatRows: number; seatColumns: string }) =>
    post<BusType>('/api/v1/network/bus-types', token, body),
  buses: (token: string) => request<Bus[]>('/api/v1/network/buses', token),
  createBus: (token: string, body: { registrationNumber: string; busTypeId: string }) => post<Bus>('/api/v1/network/buses', token, body),
  updateBus: (token: string, id: string, body: { version: number; busTypeId: string; active: boolean }) =>
    request<Bus>(`/api/v1/network/buses/${encodeURIComponent(id)}`, token, { method: 'PUT', body: JSON.stringify(body) }),
  offices: (token: string) => request<TicketOffice[]>('/api/v1/network/offices', token),
  createOffice: (token: string, body: { name: string; stopId: string }) => post<TicketOffice>('/api/v1/network/offices', token, body),
  updateOffice: (token: string, id: string, body: { version: number; name: string; stopId: string; active: boolean }) =>
    request<TicketOffice>(`/api/v1/network/offices/${encodeURIComponent(id)}`, token, { method: 'PUT', body: JSON.stringify(body) }),

  // Fares, refund policy and the counter (Release 2 §5.3, §5.5)
  fares: (token: string, routeId: string) => request<Fare[]>(`/api/v1/ticketing/fares?routeId=${encodeURIComponent(routeId)}`, token),
  setFares: (token: string, body: { routeId: string; validFrom: string; prices: { fromPosition: number; toPosition: number; adult: number; child: number | null }[] }) =>
    post<Fare[]>('/api/v1/ticketing/fares', token, body),
  refundPolicy: (token: string) => request<RefundPolicy>('/api/v1/ticketing/refund-policy', token),
  setRefundPolicy: (token: string, body: RefundPolicy) =>
    request<RefundPolicy>('/api/v1/ticketing/refund-policy', token, { method: 'PUT', body: JSON.stringify(body) }),
  setPassengerIdRequired: (token: string, routeId: string, version: number, required: boolean) =>
    request<NetworkRoute>(`/api/v1/network/routes/${encodeURIComponent(routeId)}/passenger-id`, token, { method: 'PUT', body: JSON.stringify({ version, required }) }),
  currentShift: async (token: string) => {
    const response = await send('/api/v1/ticketing/shifts/current', token)
    return response.status === 204 ? null : (await response.json() as SalesShift)
  },
  openShift: (token: string, officeId: string) => post<SalesShift>('/api/v1/ticketing/shifts', token, { officeId }),
  seatMap: (token: string, tripId: string, from: number, to: number) =>
    request<SeatMap>(`/api/v1/ticketing/trips/${encodeURIComponent(tripId)}/seats?from=${from}&to=${to}`, token),
  tripTickets: (token: string, tripId: string) => request<Ticket[]>(`/api/v1/ticketing/trips/${encodeURIComponent(tripId)}/tickets`, token),
  sell: (token: string, sale: SaleInput, idempotencyKey: string) =>
    request<Ticket>('/api/v1/ticketing/sales', token, { method: 'POST', body: JSON.stringify(sale), headers: { 'Idempotency-Key': idempotencyKey } }),
  ticket: (token: string, id: string) => request<Ticket>(`/api/v1/ticketing/tickets/${encodeURIComponent(id)}`, token),
  searchTickets: (token: string, f: { from: string; to: string; status?: string }) =>
    request<Ticket[]>(`/api/v1/ticketing/tickets?${new URLSearchParams(Object.entries(f).filter(([, v]) => v) as [string, string][])}`, token),
  ticketByReference: (token: string, reference: string) =>
    request<Ticket>(`/api/v1/ticketing/tickets?reference=${encodeURIComponent(reference)}`, token),

  overview: (token: string) => request<Overview>('/api/v1/ticketing/overview', token),
  report: (token: string, from: string, to: string) => request<SalesReport>(`/api/v1/ticketing/reports?${new URLSearchParams({ from, to })}`, token),
  profile: (token: string) => request<Profile>('/api/v1/me/profile', token),
  updateProfile: (token: string, body: { displayName: string; phone: string | null }) =>
    request<Profile>('/api/v1/me/profile', token, { method: 'PUT', body: JSON.stringify(body) }),
  mySettings: (token: string) => request<MySettings>('/api/v1/me/settings', token),
  updateMySettings: (token: string, body: { hiddenCategories: string[]; emailAlerts: boolean }) =>
    request<MySettings>('/api/v1/me/settings', token, { method: 'PUT', body: JSON.stringify(body) }),
  signOutEverywhere: (token: string) => send('/api/v1/me/sign-out-everywhere', token, { method: 'POST' }),
  activity: (token: string, limit = 40) => request<ActivityFeed>(`/api/v1/activity?limit=${limit}`, token),
  markActivityRead: (token: string, id: string) => send(`/api/v1/activity/${encodeURIComponent(id)}/read`, token, { method: 'POST' }),
  markAllActivityRead: (token: string) => send('/api/v1/activity/read-all', token, { method: 'POST' }),
  /** Removes it from this person's list only; the audit trail keeps it. */
  dismissActivity: (token: string, id: string) => send(`/api/v1/activity/${encodeURIComponent(id)}/dismissal`, token, { method: 'POST' }),

  // Refunds, boarding and cash-up (Release 2 §5.6-5.8)
  refundQuote: (token: string, ticketId: string) => request<{ amount: number }>(`/api/v1/ticketing/tickets/${encodeURIComponent(ticketId)}/refund-quote`, token),
  cancelTicket: (token: string, ticketId: string, version: number, reason: string) =>
    post<{ ticket: Ticket; refund: Refund | null }>(`/api/v1/ticketing/tickets/${encodeURIComponent(ticketId)}/cancellation`, token, { version, reason }),
  refunds: (token: string, status: string) => request<Refund[]>(`/api/v1/ticketing/refunds?status=${status}`, token),
  decideRefund: (token: string, id: string, version: number, approve: boolean, note: string | null) =>
    post<Refund>(`/api/v1/ticketing/refunds/${encodeURIComponent(id)}/decision`, token, { version, approve, note }),
  payRefund: (token: string, id: string, version: number, method: string, reference: string | null) =>
    post<Refund>(`/api/v1/ticketing/refunds/${encodeURIComponent(id)}/payment`, token, { version, method, reference }),
  toResolve: (token: string) => request<Ticket[]>('/api/v1/ticketing/to-resolve', token),
  moveTicket: (token: string, ticketId: string, version: number, tripId: string, seatNumber: number) =>
    post<Ticket>(`/api/v1/ticketing/tickets/${encodeURIComponent(ticketId)}/move`, token, { version, tripId, seatNumber }),
  board: (token: string, ticketId: string) => post<Ticket>(`/api/v1/ticketing/tickets/${encodeURIComponent(ticketId)}/boarding`, token, {}),
  departTrip: (token: string, tripId: string) => post<TripSummary>(`/api/v1/trips/${encodeURIComponent(tripId)}/departure`, token, {}),
  closeShift: (token: string, declaredCash: number) => post<ShiftReview>('/api/v1/ticketing/shifts/current/closing', token, { declaredCash }),
  closeShiftOnBehalf: (token: string, id: string, version: number, declaredCash: number, reason: string) =>
    post<ShiftReview>(`/api/v1/ticketing/shifts/${encodeURIComponent(id)}/closing-on-behalf`, token, { version, declaredCash, reason }),
  shifts: (token: string, status: string) => request<ShiftReview[]>(`/api/v1/ticketing/shifts?status=${status}`, token),
  confirmShift: (token: string, id: string, version: number, differenceReason: string | null) =>
    post<ShiftReview>(`/api/v1/ticketing/shifts/${encodeURIComponent(id)}/confirmation`, token, { version, differenceReason }),
  backCapture: (token: string, sale: SaleInput, manualReceiptNumber: string, idempotencyKey: string) =>
    request<Ticket>('/api/v1/ticketing/sales/back-capture', token, { method: 'POST', body: JSON.stringify({ sale, manualReceiptNumber }), headers: { 'Idempotency-Key': idempotencyKey } }),

  // Online sales set-up (Release 3 §5.1)
  onlineSales: (token: string) => request<OnlineSalesSettings>('/api/v1/company/online-sales', token),
  updateOnlineSales: (token: string, body: { version: number; enabled: boolean; cutoffMinutes: number }) =>
    request<OnlineSalesSettings>('/api/v1/company/online-sales', token, { method: 'PUT', body: JSON.stringify(body) }),
  submitPayoutAccount: (token: string, body: { method: PayoutMethod; accountNumber: string; bankName: string | null; holderKind: 'COMPANY' | 'DIRECTOR'; holderName: string }) =>
    post<PayoutAccount>('/api/v1/company/online-sales/payout-account', token, body),
  payoutAccountsWaiting: (token: string) => request<PayoutReview[]>('/api/v1/payout-accounts', token),
  decidePayoutAccount: (token: string, id: string, version: number, verify: boolean, note: string | null, phoneConfirmedWith: string | null) =>
    post<PayoutReview>(`/api/v1/payout-accounts/${encodeURIComponent(id)}/decision`, token, { version, verify, note, phoneConfirmedWith }),
  commissionStatement: (token: string, month: string) =>
    request<CommissionStatement>(`/api/v1/ticketing/commission-statement?month=${encodeURIComponent(month)}`, token),
  commissionStatements: (token: string, month: string) =>
    request<CommissionCompanyRow[]>(`/api/v1/commission-statements?month=${encodeURIComponent(month)}`, token),
  commissionRates: (token: string) => request<CommissionRate[]>('/api/v1/commission-rates', token),
  setCommissionRate: (token: string, companyId: string, ratePercent: number) =>
    request<CommissionRate>(`/api/v1/commission-rates/${encodeURIComponent(companyId)}`, token, { method: 'PUT', body: JSON.stringify({ ratePercent }) }),

  // Timetable and trips (Release 2 §5.4)
  timetables: (token: string) => request<Timetable[]>('/api/v1/timetables', token),
  createTimetable: (token: string, body: { routeId: string; departureTime: string; days: string[]; busTypeId: string; validFrom: string }) =>
    post<Timetable>('/api/v1/timetables', token, body),
  endTimetable: (token: string, id: string, version: number) =>
    post<{ timetable: Timetable; tripsCancelled: number; tripsKeptWithTickets: number }>(`/api/v1/timetables/${encodeURIComponent(id)}/end`, token, { version }),
  trips: (token: string, from: string, to: string) =>
    request<TripSummary[]>(`/api/v1/trips?${new URLSearchParams({ from, to })}`, token),
  addExtraTrip: (token: string, body: { routeId: string; departure: string; busTypeId: string }) => post<TripSummary>('/api/v1/trips', token, body),
  assignBus: (token: string, id: string, version: number, busId: string) =>
    post<TripSummary>(`/api/v1/trips/${encodeURIComponent(id)}/bus`, token, { version, busId }),
  assignDriver: (token: string, id: string, version: number, driverId: string) =>
    post<TripSummary>(`/api/v1/trips/${encodeURIComponent(id)}/driver`, token, { version, driverId }),

  assignConductor: (token: string, id: string, version: number, conductorId: string) =>
    post<TripSummary>(`/api/v1/trips/${encodeURIComponent(id)}/conductor`, token, { version, conductorId }),
  conductors: (token: string) => request<Conductor[]>('/api/v1/conductors', token),

  // Crew photos (Release 4 step 3): drivers and conductors
  crewPhotos: (token: string) => request<PhotoStamp[]>('/api/v1/crew/photos', token),
  /** A photo's bytes, fetched with the user's token; the change time in the address keeps the browser's copy fresh. */
  crewPhoto: async (token: string, personId: string, stamp: string) =>
    (await send(`/api/v1/crew/${encodeURIComponent(personId)}/photo?v=${encodeURIComponent(stamp)}`, token, { headers: { Accept: 'image/*' } })).blob(),
  setCrewPhoto: (token: string, personId: string, photo: Blob) => {
    const form = new FormData()
    form.append('file', photo, 'photo.jpg')
    return request<PhotoStamp>(`/api/v1/crew/${encodeURIComponent(personId)}/photo`, token, { method: 'PUT', body: form })
  },
  removeCrewPhoto: async (token: string, personId: string) => {
    await send(`/api/v1/crew/${encodeURIComponent(personId)}/photo`, token, { method: 'DELETE' })
  },

  // Drivers (Release 4 step 1)
  drivers: (token: string) => request<Driver[]>('/api/v1/drivers', token),
  addDriver: (token: string, body: DriverDetails & { employeeNumber: string }) => post<Driver>('/api/v1/drivers', token, body),
  updateDriver: (token: string, id: string, body: DriverDetails & { version: number; active: boolean }) =>
    request<Driver>(`/api/v1/drivers/${encodeURIComponent(id)}`, token, { method: 'PUT', body: JSON.stringify(body) }),
  cancelTrip: (token: string, id: string, version: number, reason: string) =>
    post<TripSummary>(`/api/v1/trips/${encodeURIComponent(id)}/cancellation`, token, { version, reason }),

  // A company's own staff (Release 2 §5.1): Company Administrators only
  companyStaff: (token: string) => request<CompanyStaffMember[]>('/api/v1/company/staff', token),
  addCompanyStaff: (token: string, body: { email: string; firstName: string; lastName: string; roles: string[] }) =>
    post<{ userId: string; reusedExistingAccount: boolean }>('/api/v1/company/staff', token, body),
  grantCompanyStaffRole: (token: string, userId: string, role: string) =>
    send(`/api/v1/company/staff/${encodeURIComponent(userId)}/roles`, token, { method: 'POST', body: JSON.stringify({ role }) }).then(() => undefined),
  revokeCompanyStaffRole: (token: string, userId: string, role: string, reason: string) =>
    send(`/api/v1/company/staff/${encodeURIComponent(userId)}/roles/${role}/revocation`, token, { method: 'POST', body: JSON.stringify({ reason }) }).then(() => undefined),
  removeCompanyStaff: (token: string, userId: string, reason: string) =>
    send(`/api/v1/company/staff/${encodeURIComponent(userId)}/removal`, token, { method: 'POST', body: JSON.stringify({ reason }) }).then(() => undefined),
  resendCompanyStaffSetup: (token: string, userId: string) =>
    send(`/api/v1/company/staff/${encodeURIComponent(userId)}/setup-email`, token, { method: 'POST' }).then(() => undefined),

  // Staff
  me: (token: string) => request<Me>('/api/v1/me', token),
  /** Self-service sign-up: makes a newly signed-up person a TransitHub user (no roles). Safe to repeat. */
  createAccount: (token: string) => post<{ userId: string; created: boolean }>('/api/v1/me/account', token, {}),
  closeAccount: async (token: string) => { await send('/api/v1/me/account', token, { method: 'DELETE' }) },
  staffNames: (token: string, ids: string[]) => {
    const params = new URLSearchParams()
    ids.forEach((id) => params.append('ids', id))
    return request<Record<string, string>>(`/api/v1/staff/names?${params}`, token)
  },
}
