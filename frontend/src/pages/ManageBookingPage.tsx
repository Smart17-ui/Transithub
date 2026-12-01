import { useEffect, useState } from 'react'
import { Alert, Badge, Button, Checkbox, Group, Modal, Paper, PinInput, SimpleGrid, Stack, Text, TextInput, Title } from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { IconArrowBackUp, IconArrowRight, IconCash, IconCheck, IconClock, IconLock, IconMessage2, IconPhone, IconShieldCheck, IconShieldLock, IconUserEdit, IconTicket } from '@tabler/icons-react'
import { api, ApiProblem } from '../api/client'
import type { ManagedBooking, ManagedTicket } from '../api/types'
import { ApiError } from '../components/common'
import { PublicPage } from '../components/PublicPage'
import { formatPhone, kwacha } from '../lib/ticketing'
import { BoardingPass } from './BookingPages'

/**
 * Manage booking, without an account (Release 3 §5.4; R3-6, R3-12; BP-03 J): the booking
 * reference and phone number ask for a one-time SMS code; the code opens the booking for
 * 30 minutes to cancel a ticket or correct a name.
 */
const SESSION_KEY = 'transithub.manage-session'

const dayTime = (iso: string) =>
  new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', weekday: 'short', day: 'numeric', month: 'short', hour: '2-digit', minute: '2-digit' })
    .format(new Date(iso))

export function ManageBookingPage() {
  const [session, setSession] = useState(() => sessionStorage.getItem(SESSION_KEY))
  const start = (token: string) => { sessionStorage.setItem(SESSION_KEY, token); setSession(token) }
  const end = () => { sessionStorage.removeItem(SESSION_KEY); setSession(null) }
  return (
    <PublicPage eyebrow="Manage booking" title="Change or cancel your trip"
      lead="Enter your booking reference and the phone number you booked with. We'll send a code to that phone.">
      <section className="landing-section" aria-label="Manage booking">
        {session ? <Managed session={session} onEnded={end} /> : <Confirm onSession={start} />}
      </section>
    </PublicPage>
  )
}

/** Tries allowed per code; the server enforces the same number (ManageBookingService.MAX_ATTEMPTS). */
const TRIES_PER_CODE = 5
/** A short pause before another code can be asked for, so codes aren't wasted (at most 3 per half hour). */
const RESEND_SECONDS = 30

function Confirm({ onSession }: { onSession: (token: string) => void }) {
  const [reference, setReference] = useState('')
  const [phone, setPhone] = useState('')
  const [code, setCode] = useState('')
  const [sent, setSent] = useState(false)
  const [sends, setSends] = useState(0)
  const [wrong, setWrong] = useState(0)
  const [wait, setWait] = useState(0)
  useEffect(() => {
    if (wait <= 0) return
    const timer = setTimeout(() => setWait((w) => w - 1), 1000)
    return () => clearTimeout(timer)
  }, [wait])
  const ask = useMutation({
    mutationFn: () => api.manageCode(reference.trim(), phone.trim()),
    onSuccess: () => { setSent(true); setSends((n) => n + 1); setWrong(0); setCode(''); setWait(RESEND_SECONDS) },
  })
  const confirm = useMutation({
    mutationFn: (value: string) => api.manageSession(reference.trim(), phone.trim(), value),
    onSuccess: (s) => onSession(s.token),
    onError: () => { setWrong((n) => n + 1); setCode('') },
  })
  const triesLeft = TRIES_PER_CODE - wrong
  const restart = () => { setSent(false); setCode(''); setWrong(0); ask.reset(); confirm.reset() }
  const submit = (value: string) => { if (value.length === 6 && triesLeft > 0) confirm.mutate(value) }

  return (
    <div className="manage-layout">
    <Paper className="panel manage-form" radius="lg" p="xl">
      <ol className="manage-steps" aria-label="Steps">
        <li className={sent ? 'done' : 'current'}><span>{sent ? <IconCheck size={13} stroke={3} /> : 1}</span>Your booking</li>
        <li className={sent ? 'current' : ''}><span>2</span>Code from SMS</li>
      </ol>

      {!sent ? (
        <>
          <Title order={3} fz={22} mb={4}>Find your booking</Title>
          <Text size="sm" c="dimmed" mb="md">Use the reference from the text message we sent when you paid.</Text>
          <Stack gap="sm">
            <TextInput label="Booking reference" placeholder="BK…" value={reference} size="md" leftSection={<IconTicket size={18} />}
              onChange={(e) => setReference(e.currentTarget.value.toUpperCase().replace(/\s/g, ''))} />
            <TextInput label="Phone number you booked with" placeholder="0977 123 456" value={phone} size="md" inputMode="tel"
              leftSection={<IconPhone size={18} />} onChange={(e) => setPhone(e.currentTarget.value)}
              onKeyDown={(e) => { if (e.key === 'Enter' && reference.trim() && phone.trim()) ask.mutate() }} />
            <Button color="teal" radius="xl" size="md" mt={4} loading={ask.isPending} disabled={!reference.trim() || !phone.trim()}
              rightSection={<IconArrowRight size={18} />} onClick={() => ask.mutate()}>
              Send me a code
            </Button>
            {ask.error && <ApiError error={ask.error} />}
          </Stack>
        </>
      ) : (
        <>
          <Title order={3} fz={22} mb={4}>Enter your code</Title>
          <div className="manage-sent-to">
            <IconMessage2 size={18} />
            <div>
              <Text size="sm">If <b>{reference.trim()}</b> was booked with <b>{formatPhone(phone.trim())}</b>, we've sent a 6-digit code to that phone.</Text>
              <Text size="xs" c="dimmed">It can take up to a minute to arrive and works for 10 minutes.</Text>
            </div>
            <Button size="compact-xs" variant="subtle" color="gray" onClick={restart}>Change</Button>
          </div>

          <Text size="sm" fw={600} mt="lg" mb={8}>Code from the SMS</Text>
          <PinInput length={6} type="number" oneTimeCode size="lg" value={code} onChange={setCode} onComplete={submit}
            error={confirm.isError} disabled={confirm.isPending || triesLeft <= 0} aria-label="Code from the SMS" className="manage-pin" />
          {sends > 1 && <Text size="xs" c="dimmed" mt={8}>Use the newest code. Earlier codes stop working when a new one is sent.</Text>}

          {confirm.isError && (
            triesLeft > 0
              ? <Alert mt="md" color="red" variant="light" title="That code didn't work">
                  Check the newest SMS and try again. {triesLeft === 1 ? 'You have 1 try left' : `You have ${triesLeft} tries left`} with this code.
                </Alert>
              : <Alert mt="md" color="orange" variant="light" title="Too many tries">
                  For your safety this code no longer works. Ask for a new code below.
                </Alert>
          )}

          <Button mt="lg" fullWidth color="teal" radius="xl" size="md" leftSection={<IconLock size={16} />} loading={confirm.isPending}
            disabled={code.length !== 6 || triesLeft <= 0} onClick={() => submit(code)}>Open my booking</Button>
          <Group justify="center" gap={6} mt="sm">
            <Text size="sm" c="dimmed">No code?</Text>
            {wait > 0
              ? <Text size="sm" c="dimmed">Send a new one in {wait}s</Text>
              : <Button size="compact-sm" variant="subtle" color="teal" loading={ask.isPending} onClick={() => ask.mutate()}>Send a new code</Button>}
          </Group>
          {ask.error && <ApiError error={ask.error} />}
        </>
      )}

      <Group gap={6} wrap="nowrap" mt="lg" className="manage-safety">
        <IconShieldLock size={16} />
        <Text size="xs">Never share this code. TransitHub and bus company staff will never ask you for it.</Text>
      </Group>
    </Paper>
    <aside className="manage-help">
      <Text fw={700} mb="md">What you can do here</Text>
      <ul className="manage-help-list">
        <li><span className="manage-help-icon"><IconUserEdit size={18} /></span>
          <div><b>Correct a passenger's name</b><Text size="sm" c="dimmed">Fix a spelling so it matches their ID at boarding.</Text></div></li>
        <li><span className="manage-help-icon"><IconArrowBackUp size={18} /></span>
          <div><b>Cancel a ticket</b><Text size="sm" c="dimmed">Any refund follows the bus company's policy and goes back to the number you paid from.</Text></div></li>
        <li><span className="manage-help-icon"><IconTicket size={18} /></span>
          <div><b>See your trip and seats</b><Text size="sm" c="dimmed">Check the departure time, seats and each ticket's status.</Text></div></li>
      </ul>
      <div className="manage-help-note">
        <IconMessage2 size={18} />
        <Text size="sm"><b>Can't find your reference?</b> It starts with BK and is in the text message we sent after you paid.</Text>
      </div>
    </aside>
    </div>
  )
}

function Managed({ session, onEnded }: { session: string; onEnded: () => void }) {
  const qc = useQueryClient()
  const [done, setDone] = useState<string | null>(null)
  const booking = useQuery({ queryKey: ['managed-booking', session], queryFn: () => api.managedBooking(session), retry: false })
  const ended = booking.error instanceof ApiProblem && booking.error.status === 401
  if (ended) {
    return <Stack gap="sm" maw={520}><Alert color="orange" title="Please confirm it's you again">For your safety, this page closes after 30 minutes.</Alert>
      <Button color="teal" radius="xl" w="fit-content" onClick={onEnded}>Get a new code</Button></Stack>
  }
  const b = booking.data
  const update = (next: ManagedBooking, done: string) => { qc.setQueryData(['managed-booking', session], next); setDone(done) }
  return (
    <Stack gap="lg">
      {booking.error && <ApiError error={booking.error} />}
      {b && (
        <>
          <Paper className="panel managed-head" radius="lg" p="lg">
            <div>
              <Group gap={8} mb={4}>
                <Text size="xs" c="dimmed" tt="uppercase" fw={700} lts={0.5}>Booking {b.reference}</Text>
                <Badge size="sm" variant="light" color="teal" leftSection={<IconShieldCheck size={12} />}>Confirmed by SMS code</Badge>
              </Group>
              <Title order={2} fz={24}>{b.fromStop} to {b.toStop}</Title>
              <Text size="sm" c="dimmed">{b.companyName} · {dayTime(b.departsAt)}</Text>
            </div>
            <Button variant="default" radius="xl" onClick={onEnded}>I'm done</Button>
          </Paper>

          <div className="managed-rules">
            <div><IconClock size={18} /><Text size="sm"><b>Name changes</b> until {dayTime(b.changesUntil)}. You keep the same seat.</Text></div>
            <div><IconCash size={18} /><Text size="sm"><b>Refunds</b> follow {b.companyName}'s policy and go back only to the number you paid from.</Text></div>
          </div>

          {done && <Alert color="teal" variant="light" icon={<IconCheck size={18} />} withCloseButton onClose={() => setDone(null)}>{done}</Alert>}

          <SimpleGrid cols={{ base: 1, md: 2 }} spacing="lg">
            {b.tickets.map((t) => <TicketCard key={t.reference} t={t} b={b} session={session} onChanged={update} />)}
          </SimpleGrid>
          <Text size="xs" c="dimmed">For your safety, this page closes 30 minutes after you entered your code.</Text>
        </>
      )}
    </Stack>
  )
}

function TicketCard({ t, b, session, onChanged }: { t: ManagedTicket; b: ManagedBooking; session: string; onChanged: (b: ManagedBooking, done: string) => void }) {
  const requiresId = b.requiresPassengerId
  const [renaming, setRenaming] = useState(false)
  const [sure, setSure] = useState(false)
  const [cancelling, setCancelling] = useState(false)
  const [name, setName] = useState(t.name)
  const [idNumber, setIdNumber] = useState('')
  const rename = useMutation({ mutationFn: () => api.manageName(session, t.reference, name.trim(), idNumber.trim() || null),
    onSuccess: (next) => { onChanged(next, `The name on ${t.reference} is now ${name.trim()}. The old name stays in the ticket's history.`); setRenaming(false) } })
  const cancel = useMutation({ mutationFn: () => api.manageCancel(session, t.reference),
    onSuccess: (next) => { onChanged(next, `${t.reference} is cancelled and seat ${t.seatNumber} is back on sale.`); setCancelling(false) } })
  const refund = t.refundStatus && ({ REQUESTED: ['Refund waiting for the bus company to approve', 'orange'], APPROVED: ['Refund approved, being paid', 'teal'],
    PAID: ['Refund paid back to your number', 'teal'], REFUSED: ['Refund refused by the bus company', 'red'] } as Record<string, [string, string]>)[t.refundStatus]
  return (
    <div className="managed-ticket">
      <BoardingPass ticket={t} company={b.companyName} fromStop={b.fromStop} toStop={b.toStop}
        departsAt={b.departsAt} arrivesAt={b.arrivesAt} bus={b.busRegistration} />
      <div className="managed-ticket-actions">
        <Text size="sm" c="dimmed">{kwacha(t.price)}{t.type === 'CHILD' ? ' · child fare' : ''}</Text>
        {refund && <Badge variant="light" color={refund[1]}>{refund[0]}</Badge>}
        <Group gap="xs" ml="auto">
          {t.canChangeName && <Button size="xs" variant="light" color="teal" radius="xl" leftSection={<IconUserEdit size={14} />} onClick={() => { setName(t.name); setRenaming(true) }}>Change name</Button>}
          {t.canCancel && <Button size="xs" variant="subtle" color="red" radius="xl" leftSection={<IconArrowBackUp size={14} />} onClick={() => { setSure(false); setCancelling(true) }}>Cancel ticket</Button>}
        </Group>
      </div>

      <Modal opened={renaming} onClose={() => setRenaming(false)} centered radius="lg" title={<Text fw={700}>Change the name on {t.reference}</Text>}>
        <Stack gap="sm">
          <TextInput label="Full name" value={name} onChange={(e) => setName(e.currentTarget.value)} />
          {requiresId && t.type === 'ADULT' && <TextInput label="NRC or passport number" value={idNumber} onChange={(e) => setIdNumber(e.currentTarget.value)} />}
          <Text size="xs" c="dimmed">The seat and price stay the same. A child's ticket stays a child's ticket.</Text>
          {rename.error && <ApiError error={rename.error} />}
          <Button color="teal" radius="xl" loading={rename.isPending} disabled={!name.trim() || name.trim() === t.name} onClick={() => rename.mutate()}>Save</Button>
        </Stack>
      </Modal>

      <Modal opened={cancelling} onClose={() => setCancelling(false)} centered radius="lg" title={<Text fw={700}>Cancel {t.reference}?</Text>}>
        <Stack gap="sm">
          <div className="managed-refund">
            <Text size="sm" c="dimmed">You get back</Text>
            <Text fw={800} fz={28} className="tabular">{kwacha(t.refundIfCancelled != null && t.refundIfCancelled > 0 ? t.refundIfCancelled : 0)}</Text>
            <Text size="xs" c="dimmed">of {kwacha(t.price)} paid{t.refundIfCancelled != null && t.refundIfCancelled > 0
              ? ', to the number you paid from, once the bus company approves.'
              : '. Under the bus company\'s policy, no refund is due this close to departure.'}</Text>
          </div>
          <Text size="sm">{t.name}'s seat {t.seatNumber} goes back on sale. This can't be undone.</Text>
          <Checkbox checked={sure} onChange={(e) => setSure(e.currentTarget.checked)} label={`Yes, cancel ${t.name}'s ticket`} />
          {cancel.error && <ApiError error={cancel.error} />}
          <Group>
            <Button color="red" radius="xl" disabled={!sure} loading={cancel.isPending} onClick={() => cancel.mutate()}>Cancel ticket</Button>
            <Button variant="subtle" color="gray" onClick={() => setCancelling(false)}>Keep it</Button>
          </Group>
        </Stack>
      </Modal>
    </div>
  )
}
