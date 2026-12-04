import { useEffect, useMemo, useState } from 'react'
import {
  Alert, Badge, Button, Group, Loader, Paper, Progress, SegmentedControl, SimpleGrid, Stack, Text, TextInput, Title,
} from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { IconArmchair, IconCircleCheck, IconClockHour4, IconClockX, IconLock, IconPrinter, IconReceiptRefund, IconSteeringWheel } from '@tabler/icons-react'
import { api } from '../api/client'
import type { HoldPassenger, OnlineBooking, PublicSeatMap } from '../api/types'
import { BookingSteps } from '../components/BookingSteps'
import { ApiError } from '../components/common'
import { PublicPage } from '../components/PublicPage'
import { formatPhone, kwacha, seatRows, timeOf } from '../lib/ticketing'

/**
 * Online booking for guests (Release 3 §5.2, R3-2, R3-4): choose up to six seats on the
 * live seat map, give each passenger's name and one phone number, and the seats are held
 * for ten minutes while paying. The browser keeps the booking's access token; nothing
 * else identifies the passenger.
 */
const tokenKey = (id: string) => `transithub.booking.${id}`

const dayTime = (iso: string) =>
  new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' })
    .format(new Date(iso))

type Draft = { name: string; type: 'ADULT' | 'CHILD'; idNumber: string }

export function BookTripPage() {
  const { tripId = '' } = useParams()
  const [params] = useSearchParams()
  const from = Number(params.get('from') ?? 0)
  const to = Number(params.get('to') ?? 1)
  const map = useQuery({ queryKey: ['public-seats', tripId, from, to], queryFn: () => api.publicSeatMap(tripId, from, to), refetchInterval: 30_000 })
  return (
    <PublicPage eyebrow="Book your seats" title={map.data ? `${map.data.fromStop} to ${map.data.toStop}` : 'Choose your seats'}
      lead={map.data ? `${map.data.companyName} · ${dayTime(map.data.departsAt)}, arriving ${timeOf(map.data.arrivesAt)}` : 'Loading the bus…'}>
      <section className="landing-section" aria-label="Seats and passengers">
        {map.error && <ApiError error={map.error} />}
        {map.data && <Choose map={map.data} from={from} to={to} />}
      </section>
    </PublicPage>
  )
}

function Choose({ map, from, to }: { map: PublicSeatMap; from: number; to: number }) {
  const navigate = useNavigate()
  const qc = useQueryClient()
  const [chosen, setChosen] = useState<number[]>([])
  const [drafts, setDrafts] = useState<Record<number, Draft>>({})
  const [phone, setPhone] = useState('')
  const rows = useMemo(() => seatRows(map.seatRows, map.seatColumns), [map])
  const taken = new Set(map.taken)

  const toggle = (seat: number) => setChosen((c) => c.includes(seat) ? c.filter((s) => s !== seat)
    : c.length >= map.maxSeats ? c : [...c, seat].sort((a, b) => a - b))
  const draft = (seat: number): Draft => drafts[seat] ?? { name: '', type: 'ADULT', idNumber: '' }
  const setDraft = (seat: number, d: Partial<Draft>) => setDrafts((all) => ({ ...all, [seat]: { ...draft(seat), ...d } }))
  const total = chosen.reduce((sum, s) => sum + (draft(s).type === 'CHILD' && map.childFare != null ? map.childFare : map.adultFare), 0)

  const hold = useMutation({
    mutationFn: () => api.holdSeats({
      tripId: map.tripId, fromPosition: from, toPosition: to, phone: phone.trim(),
      passengers: chosen.map((s): HoldPassenger => ({
        seatNumber: s, name: draft(s).name.trim(), type: draft(s).type,
        idNumber: draft(s).type === 'ADULT' && map.requiresPassengerId ? draft(s).idNumber.trim() : null,
      })),
    }),
    onSuccess: ({ booking, accessToken }) => {
      localStorage.setItem(tokenKey(booking.id), accessToken)
      navigate(`/booking/${booking.id}`)
    },
    onError: () => qc.invalidateQueries({ queryKey: ['public-seats', map.tripId] }),
  })
  const ready = chosen.length > 0 && phone.trim().length >= 9
    && chosen.every((s) => draft(s).name.trim() && (!map.requiresPassengerId || draft(s).type === 'CHILD' || draft(s).idNumber.trim()))

  const free = map.seatCount - map.taken.length
  return (
    <>
      <BookingSteps current={chosen.length === 0 ? 0 : 1} />
      <div className="book-layout">
        <Paper className="panel" p="lg">
          <Group justify="space-between" align="flex-start" mb="sm" wrap="nowrap">
            <div>
              <Text fw={700} size="lg">Choose up to {map.maxSeats} seats</Text>
              <Text size="sm" c="dimmed">Tap a seat for each passenger. Grey seats are taken for your journey.</Text>
            </div>
            <Badge variant="light" color={free <= 5 ? 'orange' : 'teal'} size="lg" style={{ flexShrink: 0 }}>{free} free</Badge>
          </Group>
          <div className="seat-legend">
            <span><i className="legend-swatch legend-free" />Free</span>
            <span><i className="legend-swatch legend-chosen" />Your seats</span>
            <span><i className="legend-swatch legend-taken" />Taken</span>
          </div>
          <div className="bus-shell">
            <div className="bus-front"><IconSteeringWheel size={18} stroke={1.6} /><span>Front of the bus</span></div>
            <div className="seat-map seat-map-lg">
              {rows.map((row, r) => (
                <div key={r} className="seat-row">
                  {row.map((n, i) => n === null ? <span key={i} className="seat-aisle" /> : (
                    <button key={i} type="button" disabled={taken.has(n)} aria-pressed={chosen.includes(n)}
                      aria-label={taken.has(n) ? `Seat ${n}, taken` : `Seat ${n}`}
                      className={`seat${taken.has(n) ? ' seat-taken' : ''}${chosen.includes(n) ? ' seat-selected' : ''}`}
                      onClick={() => toggle(n)}>{n}</button>
                  ))}
                </div>
              ))}
            </div>
          </div>
        </Paper>

        <Paper className="panel book-summary" p="lg">
          <Text size="xs" c="dimmed" tt="uppercase" fw={700} lts={0.6}>Your trip</Text>
          <Text fw={800} size="lg" mt={2}>{map.companyName}</Text>
          <div className="trip-line">
            <div><Text fw={800} size="xl" className="tabular">{timeOf(map.departsAt)}</Text><Text size="sm">{map.fromStop}</Text></div>
            <div className="trip-line-track" aria-hidden />
            <div style={{ textAlign: 'right' }}><Text fw={800} size="xl" className="tabular">{timeOf(map.arrivesAt)}</Text><Text size="sm">{map.toStop}</Text></div>
          </div>
          <Text size="xs" c="dimmed">{dayTime(map.departsAt).split(',')[0]} · {map.routeName}</Text>

          <div className="book-summary-section">
            <Text fw={700} mb="xs">Who is travelling</Text>
            {chosen.length === 0 && (
              <div className="empty-hint"><IconArmchair size={22} stroke={1.5} /><Text size="sm">Choose a seat on the bus to add a passenger.</Text></div>
            )}
            <Stack gap="sm">
              {chosen.map((seat) => (
                <div key={seat} className="passenger-row">
                  <Group justify="space-between" mb={6}>
                    <Badge variant="filled" color="teal" leftSection={<IconArmchair size={12} />}>Seat {seat}</Badge>
                    <Button variant="subtle" color="gray" size="compact-xs" onClick={() => toggle(seat)}>Remove</Button>
                  </Group>
                  <Stack gap={6}>
                    <TextInput placeholder="Full name, as on their ID" aria-label={`Name for seat ${seat}`} value={draft(seat).name}
                      onChange={(e) => setDraft(seat, { name: e.currentTarget.value })} />
                    {map.childFare != null
                      ? <SegmentedControl size="xs" fullWidth value={draft(seat).type} onChange={(v) => setDraft(seat, { type: v as Draft['type'] })}
                          data={[{ value: 'ADULT', label: `Adult · ${kwacha(map.adultFare)}` }, { value: 'CHILD', label: `Child · ${kwacha(map.childFare)}` }]} />
                      : <Text size="xs" c="dimmed">Adult fare {kwacha(map.adultFare)}</Text>}
                    {map.requiresPassengerId && draft(seat).type === 'ADULT' && (
                      <TextInput placeholder="NRC or passport number" aria-label={`ID for seat ${seat}`} value={draft(seat).idNumber}
                        onChange={(e) => setDraft(seat, { idNumber: e.currentTarget.value })} />
                    )}
                  </Stack>
                </div>
              ))}
            </Stack>
          </div>

          <div className="book-summary-section">
            <TextInput label="Your mobile number" required placeholder="0977 123 456" value={phone} onChange={(e) => setPhone(e.currentTarget.value)}
              description="Your tickets and booking updates come by SMS to this number." />
          </div>

          <div className="book-summary-total">
            <Text c="dimmed" size="sm">{chosen.length} seat{chosen.length === 1 ? '' : 's'}</Text>
            <Text fw={800} size="xl" className="tabular">{kwacha(total)}</Text>
          </div>
          {hold.error && <ApiError error={hold.error} />}
          <Button color="teal" size="md" fullWidth mt="sm" disabled={!ready} loading={hold.isPending} onClick={() => hold.mutate()}>
            Hold my seats and continue
          </Button>
          <Group gap={6} mt="xs" justify="center" wrap="nowrap">
            <IconLock size={14} /><Text size="xs" c="dimmed">Nothing is charged yet. Your seats are held for {map.holdMinutes} minutes while you pay.</Text>
          </Group>
        </Paper>
      </div>
    </>
  )
}

export function BookingPage() {
  const { id = '' } = useParams()
  const token = localStorage.getItem(tokenKey(id))
  const qc = useQueryClient()
  const booking = useQuery({ queryKey: ['public-booking', id], queryFn: () => api.publicBooking(id, token!), enabled: !!token })
  const release = useMutation({
    mutationFn: () => api.releaseBooking(id, token!),
    onSuccess: (b) => qc.setQueryData(['public-booking', id], b),
  })
  if (!token) {
    return (
      <PublicPage eyebrow="Your booking" title="Booking not found on this device" lead="Open your booking on the phone or computer you booked with.">
        <section className="landing-section"><Button component={Link} to="/find-a-bus" color="teal" radius="xl">Find a bus</Button></section>
      </PublicPage>
    )
  }
  const b = booking.data
  return (
    <PublicPage eyebrow="Your booking" title={b ? `${b.fromStop} to ${b.toStop}` : 'Your booking'}
      lead={b ? `${b.companyName} · ${dayTime(b.departsAt)}, arriving ${timeOf(b.arrivesAt)}` : 'Loading…'}>
      <section className="landing-section" aria-label="Booking">
        {booking.error && <ApiError error={booking.error} />}
        {release.error && <ApiError error={release.error} />}
        {b && <BookingSummary b={b} token={token} onRelease={() => release.mutate()} releasing={release.isPending}
          onChanged={(next) => next ? qc.setQueryData(['public-booking', id], next) : qc.invalidateQueries({ queryKey: ['public-booking', id] })} />}
      </section>
    </PublicPage>
  )
}

function BookingSummary({ b, token, onRelease, releasing, onChanged }: {
  b: OnlineBooking; token: string; onRelease: () => void; releasing: boolean; onChanged: (next?: OnlineBooking) => void
}) {
  const { left, share } = useCountdown(b.status === 'HELD' ? b.heldUntil : null, () => onChanged())
  // While the prompt is on the payer's phone, ask every few seconds; TransitHub asks the provider.
  useEffect(() => {
    if (b.status !== 'PAYING') return
    const timer = setInterval(() => { api.checkBooking(b.id, token).then(onChanged).catch(() => undefined) }, 4000)
    return () => clearInterval(timer)
  }, [b.status, b.id, token]) // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <>
      <BookingSteps current={b.status === 'PAID' ? 3 : 2} />
      <div className="book-layout">
        <Paper className="panel" p="lg">
          {b.status === 'HELD' && (
            <Stack gap="md">
              <div>
                <Group justify="space-between" mb={6}>
                  <Group gap="xs"><IconClockHour4 size={18} /><Text fw={700}>Your seats are held</Text></Group>
                  <Text fw={800} size="lg" className="tabular" c={share < 0.25 ? 'red' : undefined}>{left}</Text>
                </Group>
                <Progress value={share * 100} color={share < 0.25 ? 'red' : 'teal'} size="sm" radius="xl" aria-label="Time left to pay" />
              </div>
              <PayForm b={b} token={token} onPaying={onChanged} />
              <Button variant="subtle" color="gray" w="fit-content" loading={releasing} onClick={onRelease}>Let these seats go</Button>
            </Stack>
          )}
          {b.status === 'PAYING' && (
            <div className="state-panel">
              <div className="state-icon state-icon-wait"><Loader size={28} color="teal" /></div>
              <Title order={3}>Approve the payment on your phone</Title>
              <Text c="dimmed" maw={440}>Enter your PIN when the {kwacha(b.total)} prompt appears. This page updates by itself, so keep it open.</Text>
            </div>
          )}
          {b.status === 'PAID' && (
            <Stack gap="md">
              <div className="state-panel state-panel-row">
                <div className="state-icon state-icon-ok"><IconCircleCheck size={30} /></div>
                <div>
                  <Title order={3}>You're booked</Title>
                  <Text c="dimmed">We've sent a link to your tickets by SMS to {formatPhone(b.contactPhone)}. Show a ticket, or booking {b.reference}, when you board.</Text>
                </div>
              </div>
              <SimpleGrid cols={{ base: 1, lg: 2 }} spacing="md">
                {b.tickets.map((t) => (
                  <BoardingPass key={t.reference} ticket={t} company={b.companyName} fromStop={b.fromStop} toStop={b.toStop}
                    departsAt={b.departsAt} arrivesAt={b.arrivesAt} />
                ))}
              </SimpleGrid>
              <Text size="sm">Need to change a name or cancel? <Link to="/manage-booking">Manage your booking</Link> with reference {b.reference}.</Text>
            </Stack>
          )}
          {b.status === 'REFUND_DUE' && (
            <div className="state-panel">
              <div className="state-icon state-icon-warn"><IconReceiptRefund size={28} /></div>
              <Title order={3}>Your payment came in after the bus filled up</Title>
              <Text c="dimmed" maw={460}>You'll get {kwacha(b.total)} back in full, to the number you paid from. We've sent you an SMS.</Text>
              <Button component={Link} to="/find-a-bus" color="teal">Find another bus</Button>
            </div>
          )}
          {(b.status === 'FAILED' || b.status === 'EXPIRED' || b.status === 'RELEASED') && (
            <div className="state-panel">
              <div className="state-icon state-icon-muted"><IconClockX size={28} /></div>
              <Title order={3}>{b.status === 'FAILED' ? "The payment didn't go through in time" : b.status === 'EXPIRED' ? 'The time to pay ran out' : 'You let these seats go'}</Title>
              <Text c="dimmed">Nothing was charged, and the seats are back on sale.</Text>
              <Button component={Link} to="/find-a-bus" color="teal">Find another bus</Button>
            </div>
          )}
        </Paper>

        <Paper className="panel book-summary" p="lg">
          <Group justify="space-between" align="flex-start">
            <div><Text size="xs" c="dimmed" tt="uppercase" fw={700} lts={0.6}>Booking</Text><Text fw={800} size="lg" className="tabular">{b.reference}</Text></div>
            <StatusBadge status={b.status} />
          </Group>
          <Text fw={700} mt="sm">{b.companyName}</Text>
          <div className="trip-line">
            <div><Text fw={800} size="xl" className="tabular">{timeOf(b.departsAt)}</Text><Text size="sm">{b.fromStop}</Text></div>
            <div className="trip-line-track" aria-hidden />
            <div style={{ textAlign: 'right' }}><Text fw={800} size="xl" className="tabular">{timeOf(b.arrivesAt)}</Text><Text size="sm">{b.toStop}</Text></div>
          </div>
          <Text size="xs" c="dimmed">{dayTime(b.departsAt).split(',')[0]} · {b.routeName}</Text>
          <div className="book-summary-section">
            <Stack gap={6}>
              {b.seats.map((seat) => (
                <Group key={seat.seatNumber} justify="space-between" wrap="nowrap">
                  <Text size="sm"><b>Seat {seat.seatNumber}</b> · {seat.name}{seat.type === 'CHILD' ? ' (child)' : ''}</Text>
                  <Text size="sm" className="tabular">{kwacha(seat.price)}</Text>
                </Group>
              ))}
            </Stack>
          </div>
          <div className="book-summary-total">
            <Text c="dimmed" size="sm">Total</Text>
            <Text fw={800} size="xl" className="tabular">{kwacha(b.total)}</Text>
          </div>
          <Text size="xs" c="dimmed" mt="xs">SMS updates go to {formatPhone(b.contactPhone)}.</Text>
        </Paper>
      </div>
    </>
  )
}

/** One ticket as a boarding pass: what the conductor checks at a glance. */
export function BoardingPass({ ticket: t, company, fromStop, toStop, departsAt, arrivesAt, bus }: {
  ticket: { reference: string; seatNumber: number; name: string; type: string; status: string }
  company: string; fromStop: string; toStop: string; departsAt: string; arrivesAt: string; bus?: string | null
}) {
  const valid = t.status === 'ISSUED' || t.status === 'BOARDED'
  const label = ({ ISSUED: 'Valid', BOARDED: 'Boarded', CANCELLED: 'Cancelled', MOVED: 'Moved', NO_SHOW: 'Not used' } as Record<string, string>)[t.status] ?? t.status
  return (
    <div className={`boarding-pass${valid ? '' : ' boarding-pass-void'}`}>
      <div className="boarding-pass-top">
        <Group justify="space-between" wrap="nowrap">
          <Text fw={800}>{company}</Text>
          <Badge variant={valid ? 'filled' : 'light'} color={valid ? 'teal' : 'gray'}>{label}</Badge>
        </Group>
        <div className="trip-line">
          <div><Text size="xs" c="dimmed">From</Text><Text fw={800} size="lg">{fromStop}</Text><Text size="sm" className="tabular">{timeOf(departsAt)}</Text></div>
          <div className="trip-line-track" aria-hidden />
          <div style={{ textAlign: 'right' }}><Text size="xs" c="dimmed">To</Text><Text fw={800} size="lg">{toStop}</Text><Text size="sm" className="tabular">{timeOf(arrivesAt)}</Text></div>
        </div>
      </div>
      <div className="boarding-pass-tear" aria-hidden />
      <div className="boarding-pass-bottom">
        <div><Text size="xs" c="dimmed">Passenger</Text><Text fw={700}>{t.name}{t.type === 'CHILD' ? ' (child)' : ''}</Text></div>
        <div><Text size="xs" c="dimmed">Date</Text><Text fw={700}>{dayTime(departsAt).split(',')[0]}</Text></div>
        <div className="boarding-pass-seat"><Text size="xs" c="dimmed">Seat</Text><Text fw={800} className="tabular">{t.seatNumber}</Text></div>
        <div style={{ gridColumn: '1 / -1' }}><Text size="xs" c="dimmed">Ticket{bus ? ` · Bus ${bus}` : ''}</Text><Text fw={700} ff="monospace">{t.reference}</Text></div>
      </div>
    </div>
  )
}

type Network = 'MTN_MOMO' | 'AIRTEL_MONEY' | 'ZAMTEL_MONEY'
const NETWORKS: { value: Network; label: string }[] = [
  { value: 'MTN_MOMO', label: 'MTN MoMo' }, { value: 'AIRTEL_MONEY', label: 'Airtel Money' }, { value: 'ZAMTEL_MONEY', label: 'Zamtel Money' },
]
/** The network a Zambian number belongs to: MTN 096/076, Airtel 097/077, Zamtel 095/075. */
const networkOf = (phone: string): Network | null => {
  const local = phone.replace(/[\s()-]/g, '').replace(/^\+?260/, '0')
  return /^0(96|76)/.test(local) ? 'MTN_MOMO' : /^0(97|77)/.test(local) ? 'AIRTEL_MONEY' : /^0(95|75)/.test(local) ? 'ZAMTEL_MONEY' : null
}

/** Only the network and the payer's number are chosen here: the amount and where the money goes are TransitHub's. */
function PayForm({ b, token, onPaying }: { b: OnlineBooking; token: string; onPaying: (next: OnlineBooking) => void }) {
  const [payer, setPayer] = useState(b.contactPhone)
  const detected = networkOf(payer)
  const [network, setNetwork] = useState<Network>(detected ?? 'MTN_MOMO')
  useEffect(() => { if (detected) setNetwork(detected) }, [detected])
  const pay = useMutation({
    mutationFn: () => api.payBooking(b.id, token, network, payer.trim() === b.contactPhone ? null : payer.trim()),
    onSuccess: onPaying,
  })
  return (
    <Stack gap="sm">
      <Text fw={700}>Pay {kwacha(b.total)} with mobile money</Text>
      {b.paidBookingOnSameTrip && (
        <Alert color="orange" variant="light" title="You already have a paid booking on this bus">
          Booking {b.paidBookingOnSameTrip} with this phone number is already paid for this trip. If you're booking for
          someone else, carry on; otherwise you don't need to pay again.
        </Alert>
      )}
      <div className="network-tiles" role="radiogroup" aria-label="Mobile money network">
        {NETWORKS.map((n) => (
          <button key={n.value} type="button" role="radio" aria-checked={network === n.value}
            className={`network-tile network-${n.value}${network === n.value ? ' network-tile-on' : ''}`} onClick={() => setNetwork(n.value)}>
            <span className="network-dot" aria-hidden />{n.label}
          </button>
        ))}
      </div>
      <TextInput label="Number paying" value={payer} onChange={(e) => setPayer(e.currentTarget.value)}
        description="You'll get a prompt on this phone to approve the payment." error={detected && detected !== network ? 'This number is on another network' : undefined} />
      {pay.error && <ApiError error={pay.error} />}
      <Button color="teal" size="md" fullWidth loading={pay.isPending} disabled={!payer.trim() || (!!detected && detected !== network)} onClick={() => pay.mutate()}>
        Pay {kwacha(b.total)}
      </Button>
      <Group gap={6} justify="center" wrap="nowrap"><IconLock size={14} />
        <Text size="xs" c="dimmed">Secure mobile money payment. TransitHub will never ask for your PIN.</Text></Group>
    </Stack>
  )
}

function StatusBadge({ status }: { status: OnlineBooking['status'] }) {
  const s = ({
    HELD: ['Seats held', 'teal'], PAYING: ['Waiting for payment', 'orange'], PAID: ['Paid', 'green'],
    EXPIRED: ['Expired', 'gray'], FAILED: ['Payment failed', 'red'], RELEASED: ['Released', 'gray'], REFUND_DUE: ['Refund on its way', 'orange'],
  } as const)[status]
  return <Badge color={s[1]} variant="light" size="lg">{s[0]}</Badge>
}

/** "9:41" until the moment, and the share of the 10-minute hold left; calls onDone once when it passes. */
function useCountdown(until: string | null, onDone: () => void) {
  const [now, setNow] = useState(() => Date.now())
  useEffect(() => {
    if (!until) return
    const timer = setInterval(() => setNow(Date.now()), 1000)
    return () => clearInterval(timer)
  }, [until])
  const ms = until ? new Date(until).getTime() - now : 0
  useEffect(() => { if (until && ms <= 0) onDone() }, [until, ms <= 0]) // eslint-disable-line react-hooks/exhaustive-deps
  const s = Math.max(0, Math.ceil(ms / 1000))
  return { left: `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`, share: Math.min(1, s / 600) }
}

/**
 * The link in the passenger's SMS (AC-R3-TKT-01): the tickets, ready to show or print.
 * It can't pay, cancel or change anything, and shows no phone or ID numbers.
 */
export function TicketLinkPage() {
  const { link = '' } = useParams()
  const set = useQuery({ queryKey: ['ticket-link', link], queryFn: () => api.ticketsByLink(link) })
  const t = set.data
  return (
    <PublicPage eyebrow="Your tickets" title={t ? `${t.fromStop} to ${t.toStop}` : 'Your tickets'}
      lead={t ? `${t.companyName} · ${dayTime(t.departsAt)}, arriving ${timeOf(t.arrivesAt)}` : 'Loading…'}>
      <section className="landing-section" aria-label="Tickets">
        {set.error && <ApiError error={set.error} />}
        {t && (
          <Stack gap="md">
            <Group justify="space-between">
              <Text>Booking <b>{t.bookingReference}</b>{t.busRegistration ? ` · Bus ${t.busRegistration}` : ''}</Text>
              <Button variant="light" color="teal" leftSection={<IconPrinter size={16} />} onClick={() => window.print()}>Print</Button>
            </Group>
            <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="md">
              {t.tickets.map((x) => (
                <BoardingPass key={x.reference} ticket={x} company={t.companyName} fromStop={t.fromStop} toStop={t.toStop}
                  departsAt={t.departsAt} arrivesAt={t.arrivesAt} bus={t.busRegistration} />
              ))}
            </SimpleGrid>
          </Stack>
        )}
      </section>
    </PublicPage>
  )
}
