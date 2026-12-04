export type CompanyDetails = {
  legalName: string | null
  tradingName: string | null
  registrationNumber: string | null
  /** RTSA Road Service Licence number. */
  operatingLicenceNumber: string | null
  businessType: string | null
  province: string | null
  district: string | null
  physicalAddress: string | null
  postalAddress: string | null
  contactEmail: string | null
  contactPhone: string | null
}

export type RegistrationStatus =
  | 'DRAFT' | 'SUBMITTED' | 'UNDER_VERIFICATION' | 'AWAITING_INFORMATION'
  | 'RECOMMENDED' | 'APPROVED' | 'REJECTED' | 'WITHDRAWN'

export type Acknowledgement = {
  outcome: string
  declarationVersion: string | null
  contentRevision: number
  refusalReason: string | null
  recordedBy: string
  recordedAt: string
}

export type Representative = {
  id: string
  position: number
  fullName: string
  idDocumentType: string | null
  idDocumentNumber: string | null
  capacity: string | null
  phone: string | null
  email: string | null
  acknowledgementRequired: boolean
  primaryContact: boolean
  acknowledgement: Acknowledgement | null
}

export type IdDocumentType = 'NRC' | 'PASSPORT' | 'OTHER'

/** What the officer enters for a representative; the server adds ids and signatures. */
export type RepresentativeInput = {
  fullName: string
  idDocumentType: IdDocumentType | null
  idDocumentNumber: string | null
  capacity: string | null
  phone: string | null
  email: string | null
  acknowledgementRequired: boolean
  primaryContact: boolean
}

export type Declaration = { version: string; text: string }

export type EvidenceType =
  | 'CERTIFICATE_OF_INCORPORATION' | 'TAX_CLEARANCE' | 'OPERATING_LICENCE'
  | 'REPRESENTATIVE_IDENTITY' | 'PROOF_OF_ADDRESS' | 'OTHER'

export type Evidence = {
  id: string
  evidenceType: EvidenceType
  fileName: string
  contentType: string
  sizeBytes: number
  sha256: string
  uploadedBy: string
  uploadedAt: string
}

export type Registration = {
  id: string
  reference: string
  status: RegistrationStatus
  channel: string
  capturedBy: string
  contentRevision: number
  version: number
  details: CompanyDetails
  representatives: Representative[]
  evidence: Evidence[]
  missingForSubmission: string[]
  allowedActions: string[]
  createdAt: string
  updatedAt: string
  /** Set by the app for a self-service application: its commands go to the applicant's own API. */
  basePath?: string
}

/** A self-service application as its applicant sees it (Release 1 §9, SS-7). */
export type Application = Omit<Registration, 'channel' | 'capturedBy' | 'contentRevision'> & {
  timeline: { status: RegistrationStatus; at: string; note: string | null }[]
  informationRequests: ApplicantInformationRequest[]
  appealDeadline: string | null
}

/** SS-8: something TransitHub asked the applicant for, and their answer. */
export type ApplicantInformationRequest = {
  id: string
  description: string
  dueDate: string
  requestedAt: string
  status: 'OPEN' | 'ANSWERED'
  response: string | null
  respondedAt: string | null
  documents: Evidence[]
}

export type ApplicationSummary = {
  id: string
  reference: string
  status: RegistrationStatus
  legalName: string | null
  createdAt: string
  updatedAt: string
}

export type RegistrationListItem = {
  id: string
  reference: string
  status: RegistrationStatus
  legalName: string | null
  district: string | null
  capturedBy: string
  capturedByName: string | null
  assignedVerifier: string | null
  assignedVerifierName: string | null
  updatedAt: string
}

export type RegistrationList = { items: RegistrationListItem[]; total: number; page: number; size: number }

export type StaffMember = { id: string; displayName: string }

export type VerificationAssignment = {
  id: string
  assignee: string
  assignedBy: string
  reason: string | null
  assignedAt: string
  endedAt: string | null
  endReason: string | null
}

export type AssessmentOutcome = 'ACCEPTED' | 'INSUFFICIENT' | 'INVALID'

export type Assessment = {
  id: string
  evidenceId: string
  outcome: AssessmentOutcome
  findings: string | null
  assessedBy: string
  assessedAt: string
}

export type InformationRequest = {
  id: string
  description: string
  dueDate: string
  requestedBy: string
  requestedAt: string
  status: 'OPEN' | 'ANSWERED' | string
  response: string | null
  respondedBy: string | null
  respondedAt: string | null
}

export type Recommendation = {
  id: string
  recommendation: 'APPROVE' | 'REJECT'
  reasons: string
  recommendedBy: string
  recommendedAt: string
  supersededAt: string | null
}

export type VerificationSummary = {
  assignedVerifier: string | null
  assignments: VerificationAssignment[]
  assessments: Assessment[]
  informationRequests: InformationRequest[]
  recommendations: Recommendation[]
  unreviewedDuplicateFlags: string[]
  registryChecks: RegistryCheck[]
  /** What still blocks approval; empty when the checker may approve. */
  outstandingForApproval: string[]
}

export type RegistrySource = 'PACRA' | 'RTSA' | 'ZRA' | 'OTHER'
export type RegistryResult = 'MATCH' | 'MISMATCH' | 'NOT_FOUND' | 'COULD_NOT_CHECK'

export type RegistryCheck = {
  id: string
  source: RegistrySource
  reference: string
  result: RegistryResult
  note: string | null
  checkedBy: string
  checkedAt: string
}

export type DuplicateFlag = {
  id: string
  matchKind: string
  matchedId: string
  matchedReference: string
  matchReason: string
  flaggedAt: string
}

export type RecommendationReview = {
  id: string
  recommendationId: string
  outcome: 'ENDORSE' | 'CHALLENGE'
  comments: string | null
  reviewedBy: string
  reviewedAt: string
}

export type Decision = {
  id: string
  outcome: 'APPROVED' | 'REJECTED' | string
  reasons: string
  decidedBy: string
  decidedAt: string
  appealDeadline: string | null
  companyId: string | null
}

export type DecisionSummary = { reviews: RecommendationReview[]; decision: Decision | null }

export type Company = {
  id: string
  companyCode: string
  legalName: string
  operatingLicenceNumber: string | null
  operationalStatus: string
  registrationId: string
}

export type AuditEvent = {
  id: string
  occurredAt: string
  actorId: string
  action: string
  entityType: string
  entityId: string
  companyId: string | null
  reason: string | null
  details: unknown
  correlationId: string | null
}

export type AuditPage = { events: AuditEvent[]; total: number; limit: number; offset: number }

/** The signed-in user (GET /api/v1/me): used to shape screens; the server still checks every command. */
export type Me = {
  registered: boolean
  userId: string | null
  displayName: string | null
  active: boolean
  roles: string[]
  permissions: string[]
  /** Companies the user holds a role in (e.g. as Company Administrator). */
  companyIds: string[]
  /** Set by the app, not the server: signed up, but the email address is not confirmed yet. */
  emailNotConfirmed?: boolean
}

export type EnquiryTopic = 'COMPANY_REGISTRATION' | 'TRAVEL' | 'PARTNERSHIP' | 'OTHER'

/** What a visitor sends from the Contact page. `website` is a hidden anti-spam field; people leave it empty. */
export type NewEnquiry = {
  topic: EnquiryTopic
  fullName: string
  email: string
  phone: string | null
  companyName: string | null
  message: string
  consentGiven: boolean
  website: string
}

export type Enquiry = {
  id: string
  reference: string
  topic: EnquiryTopic
  fullName: string
  email: string
  phone: string | null
  companyName: string | null
  message: string
  status: 'NEW' | 'RESOLVED'
  receivedAt: string
  resolvedAt: string | null
  resolvedBy: string | null
}

export type EnquiryPage = { items: Enquiry[]; total: number; limit: number; offset: number }

/** A TransitHub staff member as Platform Administrators manage them (backlog #4). */
export type NetworkStop = { id: string; name: string; town: string; active: boolean; version: number }
export type NetworkRoute = {
  id: string; name: string; active: boolean; requiresPassengerId: boolean; version: number
  stops: { position: number; stopId: string; stopName: string; town: string; minutesFromStart: number }[]
}
export type BusType = { id: string; name: string; seatRows: number; seatColumns: string; seatCount: number; active: boolean }
export type Bus = { id: string; registrationNumber: string; busTypeId: string; busTypeName: string; seatCount: number; active: boolean; version: number }
export type TicketOffice = { id: string; name: string; stopId: string; stopName: string; active: boolean; version: number }

export type Timetable = {
  id: string; routeId: string; routeName: string; departureTime: string; days: string[]; busTypeId: string
  busTypeName: string; validFrom: string; validUntil: string | null; active: boolean; version: number
}
export type TripSummary = {
  id: string; routeId: string; routeName: string; serviceDate: string; departureAt: string; status: 'SCHEDULED' | 'DEPARTED' | 'COMPLETED' | 'CANCELLED'
  arrivalAt: string; busTypeName: string; seatCount: number; busId: string | null; busRegistration: string | null
  /** R4-1 */ driverId: string | null; driverName: string | null; extra: boolean
  cancelReason: string | null; version: number; ticketsSold: number
  /** R2-13: marked departed by TransitHub because the conductor didn't. */ departureRecordedBySystem: boolean
  /** R4-2..R4-4: why a scheduled trip can't leave yet ("needs a driver", …); empty when it may leave. */ notReady: string[]
  /** The crew: driver (above) and conductor, with phones */
  driverPhone: string | null; conductorId: string | null; conductorName: string | null; conductorPhone: string | null
}

/** A staff member with the Conductor role, for a trip's crew. */
export type Conductor = { id: string; name: string; phone: string | null; upcomingTrips: number }

/** A company's driver (R4-1): a record of a person, not a sign-in. */
export type Driver = {
  id: string; employeeNumber: string; fullName: string; phone: string; licenceNumber: string; licenceClass: string
  licenceExpiresOn: string; psvExpiresOn: string; active: boolean; upcomingTrips: number
  /** "PSV permit expires on 10 Dec 2026" when either paper runs out within 30 days */ papersWarning: string | null; version: number
}
export type DriverDetails = {
  fullName: string; phone: string; licenceNumber: string; licenceClass: string; licenceExpiresOn: string; psvExpiresOn: string
}

export type Fare = { fromPosition: number; toPosition: number; passengerType: 'ADULT' | 'CHILD'; amount: number; validFrom: string }
export type RefundPolicy = { bands: { hoursBefore: number; percent: number }[]; version: number }
export type SalesShift = {
  id: string; officeId: string; officeName: string; status: 'OPEN' | 'CLOSING' | 'CLOSED'; openedAt: string; ticketsSold: number
  cashIn: number; cashOut: number; mobileMoney: number; version: number
}
export type SeatMap = {
  tripId: string; routeName: string; departureAt: string; status: string; seatRows: number; seatColumns: string; seatCount: number
  taken: number[]; stops: { position: number; stopId: string; name: string; town: string; minutesFromStart: number }[]
  adultFare: number | null; childFare: number | null; requiresPassengerId: boolean
}
export type Ticket = {
  id: string; reference: string; status: 'ISSUED' | 'BOARDED' | 'NO_SHOW' | 'CANCELLED' | 'MOVED'; tripId: string; routeName: string
  tripDepartureAt: string; fromStop: string; toStop: string; departsFromStopAt: string; seatNumber: number; passengerName: string
  passengerPhone: string | null; passengerIdNumber: string | null; passengerType: 'ADULT' | 'CHILD'; price: number
  paymentMethod: string; paymentReference: string | null; manualReceiptNumber: string | null; soldAt: string; soldBy: string
  officeName: string | null; companyName: string; companyCode: string; busRegistration: string | null; cancelReason: string | null
  version: number; soldById: string | null; officeId: string | null
}
export type SaleInput = {
  tripId: string; fromPosition: number; toPosition: number; seatNumber: number; passengerName: string
  passengerPhone: string | null; passengerIdNumber: string | null; passengerType: 'ADULT' | 'CHILD'
  paymentMethod: 'CASH' | 'MTN_MOMO' | 'AIRTEL_MONEY' | 'ZAMTEL_MONEY'; paymentReference: string | null
}

export type Refund = {
  id: string; ticketId: string | null; ticketReference: string; passengerName: string; passengerPhone: string | null
  amount: number; ticketPrice: number; basis: 'POLICY' | 'TRIP_CANCELLED' | 'LATE_PAYMENT'; status: 'REQUESTED' | 'APPROVED' | 'REFUSED' | 'PAID'
  requestedBy: string; requestedAt: string; decidedBy: string | null; decisionNote: string | null
  paidMethod: string | null; paidReference: string | null; version: number
  /** Paid online: the refund may only go back to this network and number (R3-14). */
  payToNetwork: 'MTN_MOMO' | 'AIRTEL_MONEY' | 'ZAMTEL_MONEY' | null; payToPhone: string | null
}
export type ShiftReview = {
  id: string; agent: string; officeName: string; status: 'OPEN' | 'CLOSING' | 'CLOSED'; openedAt: string; declaredAt: string | null
  ticketsSold: number; manualReceipts: number; cashSales: number; cashRefunds: number; expectedCash: number
  declaredCash: number | null; difference: number | null
  mobilePayments: { ticketReference: string; method: string; reference: string; amount: number }[]
  differenceReason: string | null; confirmedBy: string | null; version: number
  /** R2-14: open more than 12 hours; closed by a supervisor for an absent agent. */
  overdue: boolean; closedOnBehalfBy: string | null; closedOnBehalfReason: string | null
}

export type Overview = {
  date: string; companyName: string; companyCode: string; tripsToday: number; tripsDeparted: number; tripsCancelled: number
  seatsSoldToday: number; seatsToday: number; ticketsSoldToday: number; cashToday: number | null; mobileMoneyToday: number | null
  refundsToApprove: number; refundsToPay: number; cashUpsToCheck: number; shiftsOpen: number; passengersToResolve: number
  /** R2-14, R2-13 */ shiftsOverdue: number; departuresNotRecorded: number
  /** Trips in the next 7 days that can't leave yet (R4-2); drivers whose licence or PSV permit runs out within 30 days (R4-4) */
  tripsWithoutBus: number; tripsWithoutDriver: number; driversPapersExpiring: number
  /** Online payments with no final answer from the provider (staff must check the statement) */
  paymentsUnresolved: number
  nextDepartures: {
    tripId: string; routeName: string; departureAt: string; busRegistration: string | null; driverName: string | null
    conductorName: string | null
    /** seats taken (a seat sold for two stretches counts once) */ sold: number; boarded: number; seats: number
  }[]
  lastSevenDays: { date: string; tickets: number; counterTickets: number; onlineTickets: number; takings: number | null }[]
  routesToday: { routeName: string; trips: number; sold: number; seats: number }[]
  /** Yesterday up to the same time of day, for like-for-like changes */
  yesterdaySoFar: { tickets: number; takings: number | null }
  /** Only for people who may see sales */
  channelsToday: {
    counterCashTickets: number; counterCash: number; counterMobileTickets: number; counterMobile: number
    onlineTickets: number; online: number; commission: number
  } | null
}

export type ActivityFeed = {
  events: { id: string; at: string; action: string; category: string; actor: string; entityType: string; entityId: string; reason: string | null; details: string | null; read: boolean }[]
  /** How many of these this person hasn't read (WS-1). */
  unread: number
  messages: { id: string; createdAt: string; template: string; recipient: string; channel: 'SMS' | 'Email'; status: 'SENT' | 'QUEUED' | 'RETRYING'; sentAt: string | null; attempts: number; error: string | null }[]
}
export type SalesReport = {
  from: string; to: string
  totals: { tickets: number; takings: number; cash: number; mobileMoney: number; refundsPaid: number; net: number; averageFare: number | null
    trips: number; seatsSold: number; seatsOffered: number; boarded: number; noShows: number; cancelledTickets: number; tripsCancelled: number }
  byDay: { date: string; tickets: number; takings: number }[]
  byRoute: { route: string; trips: number; tickets: number; takings: number; seatsSold: number; seatsOffered: number }[]
  byOffice: { name: string; tickets: number; takings: number }[]
  byAgent: { agent: string; shifts: number; tickets: number; takings: number; cashDifference: number }[]
  byPayment: { name: string; tickets: number; takings: number }[]
  topJourneys: { from: string; to: string; tickets: number; takings: number }[]
  /** Counter and online side by side (Release 3); online with TransitHub's commission. */
  byChannel: { channel: 'COUNTER' | 'ONLINE'; tickets: number; takings: number; commission: number }[]
}

/** Release 3 §5.5: TransitHub's commission on a company's online tickets for a month. */
export type CommissionTotals = { onlineTickets: number; onlineTakings: number; commission: number; refunds: number; reversed: number; netDue: number }
export type CommissionStatement = {
  companyId: string; companyName: string; companyCode: string; month: string; ratePercentNow: number; totals: CommissionTotals
  lines: { ticketReference: string; at: string; kind: 'SALE' | 'REVERSAL'; fare: number; commission: number }[]
}
export type CommissionCompanyRow = { companyId: string; companyName: string; companyCode: string; totals: CommissionTotals }

export type CompanyStaffMember = {
  id: string
  displayName: string
  email: string | null
  status: string
  roles: string[]
  since: string | null
}

export type StaffUser = {
  id: string
  displayName: string
  email: string | null
  status: 'ACTIVE' | 'DISABLED'
  roles: { role: string; grantedAt: string; grantedBy: string }[]
  createdAt: string
}

/** What a tablet sent: company details and representatives (offline capture). */
export type DraftSnapshot = {
  details: CompanyDetails
  representatives: { id: string; details: { fullName: string; capacity: string | null; phone: string | null; email: string | null; idDocumentNumber: string | null } }[]
}

/** Synced data that could not be applied, waiting for a supervisor (#7a). */
export type QuarantinedItem = { id: string; registrationId: string; deviceId: string; userId: string; reason: string; receivedAt: string }

/** Two versions of one draft, from a tablet and on the server (AC-R1-SYN-05). */
export type SyncConflict = {
  id: string; deviceId: string; deviceUser: string; serverEditor: string; baseVersion: number | null; serverVersion: number
  deviceSnapshot: DraftSnapshot; serverSnapshot: DraftSnapshot; detectedAt: string; open: boolean
  resolution: string | null; resolutionReason: string | null; resolvedBy: string | null; resolvedAt: string | null
}

/** Release 3 §5.1: where online ticket money is paid (BP-03 K). */
export type PayoutMethod = 'MTN_MOMO' | 'AIRTEL_MONEY' | 'ZAMTEL_MONEY' | 'BANK'
export type PayoutAccount = {
  id: string; method: PayoutMethod; accountNumber: string; bankName: string | null
  holderKind: 'COMPANY' | 'DIRECTOR'; holderName: string
  status: 'SUBMITTED' | 'VERIFIED' | 'REJECTED' | 'REPLACED'
  submittedAt: string; decidedAt: string | null; decisionNote: string | null; version: number
}
export type OnlineSalesSettings = {
  enabled: boolean; cutoffMinutes: number; commissionRatePercent: number
  payoutAccount: PayoutAccount | null; lastRejected: PayoutAccount | null
  listed: boolean; notListedBecause: string | null; version: number
}
export type PayoutReview = {
  account: PayoutAccount; companyId: string; companyCode: string; legalName: string; tradingName: string | null
  /** The number from the approved application, to phone before verifying (R3-13). */
  companyPhone: string | null
  people: { fullName: string; capacity: string | null; phone: string | null }[]
}
export type CommissionRate = { companyId: string; companyCode: string; legalName: string; ratePercent: number; defaultRate: boolean; listed: boolean }

/** Release 3 §5.2: a trip on the public marketplace, for the passenger's stretch. */
export type TripOffer = {
  tripId: string; companyName: string; routeName: string
  fromPosition: number; fromStop: string; fromTown: string; departsAt: string
  toPosition: number; toStop: string; toTown: string; arrivesAt: string
  adultFare: number; childFare: number | null; freeSeats: number; seatCount: number
  requiresPassengerId: boolean; onlineClosesAt: string
}

/** Release 3 §5.2: the live seat map of a stretch on sale online. */
export type PublicSeatMap = {
  tripId: string; companyName: string; routeName: string; fromStop: string; toStop: string; departsAt: string; arrivesAt: string
  seatRows: number; seatColumns: string; seatCount: number; taken: number[]
  adultFare: number; childFare: number | null; requiresPassengerId: boolean; onlineClosesAt: string
  holdMinutes: number; maxSeats: number
}
export type HoldPassenger = { seatNumber: number; name: string; type: 'ADULT' | 'CHILD'; idNumber: string | null }
export type OnlineBooking = {
  id: string; reference: string; status: 'HELD' | 'PAYING' | 'PAID' | 'EXPIRED' | 'FAILED' | 'RELEASED' | 'REFUND_DUE'
  tripId: string; companyName: string; routeName: string; fromStop: string; toStop: string; departsAt: string; arrivesAt: string
  seats: { seatNumber: number; name: string; type: 'ADULT' | 'CHILD'; price: number }[]
  total: number; heldUntil: string; contactPhone: string; version: number
  /** Once paid. */
  tickets: IssuedTicket[]
  /** Before paying: a paid booking with the same phone on the same trip (R3-11). */
  paidBookingOnSameTrip: string | null
}
export type IssuedTicket = { reference: string; seatNumber: number; name: string; type: 'ADULT' | 'CHILD'; status: string }
/** What the link in the passenger's SMS shows (AC-R3-TKT-01). */
export type TicketSet = {
  bookingReference: string; status: string; companyName: string; routeName: string; fromStop: string; toStop: string
  departsAt: string; arrivesAt: string; busRegistration: string | null; tickets: IssuedTicket[]
}

/** Release 3 §5.4: a booking opened with its SMS code. */
export type ManagedTicket = {
  reference: string; seatNumber: number; name: string; type: 'ADULT' | 'CHILD'; status: string; price: number
  refundIfCancelled: number | null; canCancel: boolean; canChangeName: boolean; refundStatus: string | null
}
export type ManagedBooking = {
  reference: string; companyName: string; routeName: string; fromStop: string; toStop: string; departsAt: string
  arrivesAt: string; busRegistration: string | null
  changesUntil: string; requiresPassengerId: boolean; tickets: ManagedTicket[]
}

/** WS-2: the signed-in person's own profile. */
export type Profile = {
  userId: string; displayName: string; email: string | null; phone: string | null
  roles: { role: string; companyName: string | null }[]; memberSince: string
}
/** WS-3: the signed-in person's own settings. */
export type MySettings = { hiddenCategories: string[]; emailAlerts: boolean; categories: string[] }

/** Who has a crew photo, and when it last changed (Release 4 step 3). */
export type PhotoStamp = { personId: string; updatedAt: string }
