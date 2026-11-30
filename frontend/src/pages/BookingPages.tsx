import { useEffect, useMemo, useState } from 'react'
import {
  Alert, Badge, Button, Group, Paper, SegmentedControl, SimpleGrid, Stack, Text, TextInput, Title,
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
        {b && <BookingSummary b={b} onRelease={() => release.mutate()} releasing={release.isPending}
          onExpired={() => qc.invalidateQueries({ queryKey: ['public-booking', id] })} />}
      </section>
    </PublicPage>
  )
}

function BookingSummary({ b, onRelease, releasing, onExpired }: { b: OnlineBooking; onRelease: () => void; releasing: boolean; onExpired: () => void }) {
  const left = useCountdown(b.status === 'HELD' ? b.heldUntil : null, onExpired)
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
            <Alert color="teal" variant="light" title="Payment opens soon">
              Paying with MTN MoMo or Airtel Money is being switched on. Until then, your seats are released when the time runs out.
            </Alert>
            <Button variant="subtle" color="gray" w="fit-content" loading={releasing} onClick={onRelease}>Let these seats go</Button>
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

function StatusBadge({ status }: { status: OnlineBooking['status'] }) {
  const s = ({
    HELD: ['Seats held', 'teal'], PAYING: ['Waiting for payment', 'orange'], PAID: ['Paid', 'green'],
    EXPIRED: ['Expired', 'gray'], FAILED: ['Payment failed', 'red'], RELEASED: ['Released', 'gray'],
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
