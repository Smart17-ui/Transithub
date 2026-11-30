import { useEffect, useMemo, useState } from 'react'
import {
  Alert, Badge, Button, Group, Loader, Paper, SegmentedControl, SimpleGrid, Stack, Text, TextInput, Title,
} from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Link, useNavigate, useParams, useSearchParams } from 'react-router'
import { IconArmchair, IconClockHour4 } from '@tabler/icons-react'
import { api } from '../api/client'
import type { HoldPassenger, OnlineBooking, PublicSeatMap } from '../api/types'
import { ApiError } from '../components/common'
import { PublicPage } from '../components/PublicPage'
import { kwacha, seatRows, timeOf } from '../lib/ticketing'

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

  return (
    <SimpleGrid cols={{ base: 1, md: 2 }} spacing="lg">
      <Paper className="panel" radius="lg" p="lg">
        <Group justify="space-between" mb="xs">
          <Text fw={700}>1. Choose up to {map.maxSeats} seats</Text>
          <Text size="sm" c="dimmed">{map.seatCount - map.taken.length} free</Text>
        </Group>
        <Group gap="md" mb="sm"><Badge variant="light" color="teal">Free</Badge><Badge variant="filled" color="gray">Taken</Badge>
          <Text size="xs" c="dimmed">Front of the bus at the top</Text></Group>
        <div className="seat-map">
          {rows.map((row, r) => (
            <div key={r} className="seat-row">
              {row.map((n, i) => n === null ? <span key={i} className="seat-aisle" /> : (
                <button key={i} type="button" disabled={taken.has(n)} aria-pressed={chosen.includes(n)} aria-label={`Seat ${n}`}
                  className={`seat${taken.has(n) ? ' seat-taken' : ''}${chosen.includes(n) ? ' seat-selected' : ''}`}
                  onClick={() => toggle(n)}>{n}</button>
              ))}
            </div>
          ))}
        </div>
      </Paper>

      <Paper className="panel" radius="lg" p="lg">
        <Text fw={700} mb="sm">2. Who is travelling</Text>
        {chosen.length === 0 && <Text c="dimmed" size="sm">Choose a seat for each passenger on the map.</Text>}
        <Stack gap="md">
          {chosen.map((s) => (
            <div key={s}>
              <Group gap="xs" mb={4}><IconArmchair size={16} /><Text fw={600}>Seat {s}</Text></Group>
              <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="xs">
                <TextInput placeholder="Full name" aria-label={`Name for seat ${s}`} value={draft(s).name}
                  onChange={(e) => setDraft(s, { name: e.currentTarget.value })} />
                {map.childFare != null
                  ? <SegmentedControl size="xs" value={draft(s).type} onChange={(v) => setDraft(s, { type: v as Draft['type'] })}
                      data={[{ value: 'ADULT', label: `Adult ${kwacha(map.adultFare)}` }, { value: 'CHILD', label: `Child ${kwacha(map.childFare)}` }]} />
                  : <Text size="sm" c="dimmed">Adult {kwacha(map.adultFare)}</Text>}
                {map.requiresPassengerId && draft(s).type === 'ADULT' && (
                  <TextInput placeholder="NRC or passport number" aria-label={`ID for seat ${s}`} value={draft(s).idNumber}
                    onChange={(e) => setDraft(s, { idNumber: e.currentTarget.value })} />
                )}
              </SimpleGrid>
            </div>
          ))}
          <TextInput label="Your mobile number" required placeholder="0977 123 456" value={phone} onChange={(e) => setPhone(e.currentTarget.value)}
            description="Your ticket and booking updates come by SMS to this number." />
          <Group justify="space-between">
            <Text fw={800} size="xl">{kwacha(total)}</Text>
            <Button color="teal" radius="xl" size="md" disabled={!ready} loading={hold.isPending} onClick={() => hold.mutate()}>
              Hold seats for {map.holdMinutes} minutes
            </Button>
          </Group>
          {hold.error && <ApiError error={hold.error} />}
        </Stack>
      </Paper>
    </SimpleGrid>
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
  const left = useCountdown(b.status === 'HELD' ? b.heldUntil : null, () => onChanged())
  // While the prompt is on the payer's phone, ask every few seconds; TransitHub asks the provider.
  useEffect(() => {
    if (b.status !== 'PAYING') return
    const timer = setInterval(() => { api.checkBooking(b.id, token).then(onChanged).catch(() => undefined) }, 4000)
    return () => clearInterval(timer)
  }, [b.status, b.id, token]) // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <SimpleGrid cols={{ base: 1, md: 2 }} spacing="lg">
      <Paper className="panel" radius="lg" p="lg">
        <Group justify="space-between" mb="sm">
          <div><Text size="xs" c="dimmed" tt="uppercase" fw={700}>Booking</Text><Title order={3}>{b.reference}</Title></div>
          <StatusBadge status={b.status} />
        </Group>
        <Stack gap={6}>
          {b.seats.map((s) => (
            <Group key={s.seatNumber} justify="space-between">
              <Text>Seat {s.seatNumber} · {s.name}{s.type === 'CHILD' ? ' (child)' : ''}</Text><Text>{kwacha(s.price)}</Text>
            </Group>
          ))}
          <Group justify="space-between" mt="xs"><Text fw={800}>Total</Text><Text fw={800} size="lg">{kwacha(b.total)}</Text></Group>
          <Text size="sm" c="dimmed">SMS updates go to {b.contactPhone}.</Text>
        </Stack>
      </Paper>
      <Paper className="panel" radius="lg" p="lg">
        {b.status === 'HELD' && (
          <Stack gap="sm">
            <Group gap="xs"><IconClockHour4 size={18} /><Text fw={700}>Your seats are held for {left}</Text></Group>
            <PayForm b={b} token={token} onPaying={onChanged} />
            <Button variant="subtle" color="gray" w="fit-content" loading={releasing} onClick={onRelease}>Let these seats go</Button>
          </Stack>
        )}
        {b.status === 'PAYING' && (
          <Stack gap="sm" align="flex-start">
            <Group gap="xs"><Loader size="sm" color="teal" /><Text fw={700}>Approve the payment on your phone</Text></Group>
            <Text size="sm" c="dimmed">Enter your PIN when the {kwacha(b.total)} prompt appears. This page updates by itself; keep it open.</Text>
          </Stack>
        )}
        {b.status === 'PAID' && (
          <Stack gap="sm">
            <Text fw={700} c="teal">Paid. Your tickets are confirmed.</Text>
            {b.tickets.map((t) => (
              <Group key={t.reference} justify="space-between">
                <Text size="sm">Seat {t.seatNumber} · {t.name}</Text><Text size="sm" fw={700}>{t.reference}</Text>
              </Group>
            ))}
            <Text size="sm">We've sent a link to your tickets by SMS to {b.contactPhone}. Show the tickets, or this booking reference, when you board.</Text>
            <Text size="sm">Need to change a name or cancel? <Link to="/manage-booking">Manage your booking</Link> with reference {b.reference}.</Text>
          </Stack>
        )}
        {b.status === 'REFUND_DUE' && (
          <Stack gap="sm">
            <Text fw={700}>Your payment came in after the bus filled up</Text>
            <Text size="sm" c="dimmed">You will get {kwacha(b.total)} back in full, to the number you paid from. We have sent you an SMS.</Text>
            <Button component={Link} to="/find-a-bus" color="teal" radius="xl" w="fit-content">Find another bus</Button>
          </Stack>
        )}
        {b.status === 'FAILED' && (
          <Stack gap="sm">
            <Text fw={700}>The payment didn't go through in time</Text>
            <Text size="sm" c="dimmed">Nothing was charged, and the seats are back on sale.</Text>
            <Button component={Link} to="/find-a-bus" color="teal" radius="xl" w="fit-content">Try again</Button>
          </Stack>
        )}
        {(b.status === 'EXPIRED' || b.status === 'RELEASED') && (
          <Stack gap="sm">
            <Text fw={700}>{b.status === 'EXPIRED' ? 'The time to pay ran out' : 'You let these seats go'}</Text>
            <Text size="sm" c="dimmed">The seats are back on sale. Nothing was charged.</Text>
            <Button component={Link} to="/find-a-bus" color="teal" radius="xl" w="fit-content">Find another bus</Button>
          </Stack>
        )}
      </Paper>
    </SimpleGrid>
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
      <SegmentedControl fullWidth value={network} onChange={(v) => setNetwork(v as Network)} data={NETWORKS} />
      <TextInput label="Number paying" value={payer} onChange={(e) => setPayer(e.currentTarget.value)}
        description="You'll get a prompt on this phone to approve the payment." error={detected && detected !== network ? 'This number is on another network' : undefined} />
      {pay.error && <ApiError error={pay.error} />}
      <Button color="teal" radius="xl" size="md" loading={pay.isPending} disabled={!payer.trim() || (!!detected && detected !== network)} onClick={() => pay.mutate()}>
        Pay {kwacha(b.total)}
      </Button>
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

/** "9:41" until the moment; calls onDone once when it passes. */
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
  return `${Math.floor(s / 60)}:${String(s % 60).padStart(2, '0')}`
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
              <Button variant="light" color="teal" radius="xl" onClick={() => window.print()}>Print</Button>
            </Group>
            <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="md">
              {t.tickets.map((x) => (
                <Paper key={x.reference} className="panel" radius="lg" p="lg">
                  <Group justify="space-between" mb="xs">
                    <Text size="xs" c="dimmed" tt="uppercase" fw={700}>Ticket</Text>
                    <Badge variant="light" color={x.status === 'ISSUED' || x.status === 'BOARDED' ? 'teal' : 'gray'}>
                      {({ ISSUED: 'Valid', BOARDED: 'Boarded', CANCELLED: 'Cancelled', MOVED: 'Moved', NO_SHOW: 'Not used' } as Record<string, string>)[x.status] ?? x.status}
                    </Badge>
                  </Group>
                  <Title order={3}>{x.reference}</Title>
                  <Text mt="xs">{x.name}{x.type === 'CHILD' ? ' (child)' : ''}</Text>
                  <Text fw={800} size="xl">Seat {x.seatNumber}</Text>
                  <Text size="sm" c="dimmed">{t.fromStop} → {t.toStop} · {dayTime(t.departsAt)}</Text>
                </Paper>
              ))}
            </SimpleGrid>
          </Stack>
        )}
      </section>
    </PublicPage>
  )
}
