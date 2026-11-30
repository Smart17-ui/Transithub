import { useState } from 'react'
import { Alert, Badge, Button, Group, Modal, Paper, SimpleGrid, Stack, Text, TextInput, Title } from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { IconLock } from '@tabler/icons-react'
import { api, ApiProblem } from '../api/client'
import type { ManagedBooking, ManagedTicket } from '../api/types'
import { ApiError } from '../components/common'
import { PublicPage } from '../components/PublicPage'
import { kwacha } from '../lib/ticketing'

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

function Confirm({ onSession }: { onSession: (token: string) => void }) {
  const [reference, setReference] = useState('')
  const [phone, setPhone] = useState('')
  const [code, setCode] = useState('')
  const [sent, setSent] = useState(false)
  const ask = useMutation({ mutationFn: () => api.manageCode(reference.trim(), phone.trim()), onSuccess: () => setSent(true) })
  const confirm = useMutation({ mutationFn: () => api.manageSession(reference.trim(), phone.trim(), code.trim()), onSuccess: (s) => onSession(s.token) })
  return (
    <Paper className="panel" radius="lg" p="xl" maw={520}>
      <Stack gap="sm">
        <TextInput label="Booking reference" placeholder="BK…" value={reference} disabled={sent}
          onChange={(e) => setReference(e.currentTarget.value.toUpperCase())} />
        <TextInput label="Phone number you booked with" placeholder="0977 123 456" value={phone} disabled={sent}
          onChange={(e) => setPhone(e.currentTarget.value)} />
        {!sent && (
          <Button color="teal" radius="xl" loading={ask.isPending} disabled={!reference.trim() || !phone.trim()} onClick={() => ask.mutate()}>
            Send me a code
          </Button>
        )}
        {ask.error && <ApiError error={ask.error} />}
        {sent && (
          <>
            <Alert color="teal" variant="light">If these details match a paid booking, a 6-digit code is on its way to that phone. It works for 10 minutes.</Alert>
            <TextInput label="Code from the SMS" inputMode="numeric" maxLength={6} value={code} onChange={(e) => setCode(e.currentTarget.value.replace(/\D/g, ''))} />
            <Group>
              <Button color="teal" radius="xl" leftSection={<IconLock size={16} />} loading={confirm.isPending} disabled={code.length !== 6}
                onClick={() => confirm.mutate()}>Open my booking</Button>
              <Button variant="subtle" color="gray" onClick={() => { setSent(false); setCode('') }}>Start again</Button>
            </Group>
            {confirm.error && <ApiError error={confirm.error} />}
          </>
        )}
        <Text size="xs" c="dimmed">TransitHub staff will never ask you for this code.</Text>
      </Stack>
    </Paper>
  )
}

function Managed({ session, onEnded }: { session: string; onEnded: () => void }) {
  const qc = useQueryClient()
  const booking = useQuery({ queryKey: ['managed-booking', session], queryFn: () => api.managedBooking(session), retry: false })
  const ended = booking.error instanceof ApiProblem && booking.error.status === 401
  if (ended) {
    return <Stack gap="sm" maw={520}><Alert color="orange" title="Please confirm it's you again">For your safety, this page closes after 30 minutes.</Alert>
      <Button color="teal" radius="xl" w="fit-content" onClick={onEnded}>Get a new code</Button></Stack>
  }
  const b = booking.data
  const update = (next: ManagedBooking) => qc.setQueryData(['managed-booking', session], next)
  return (
    <Stack gap="md">
      {booking.error && <ApiError error={booking.error} />}
      {b && (
        <>
          <Paper className="panel" radius="lg" p="lg">
            <Group justify="space-between">
              <div><Text size="xs" c="dimmed" tt="uppercase" fw={700}>Booking {b.reference}</Text>
                <Title order={3}>{b.fromStop} to {b.toStop}</Title>
                <Text size="sm">{b.companyName} · {dayTime(b.departsAt)}</Text></div>
              <Button variant="subtle" color="gray" onClick={onEnded}>Close</Button>
            </Group>
            <Text size="xs" c="dimmed" mt="xs">Names can be changed until {dayTime(b.changesUntil)}. Refunds follow {b.companyName}'s policy and are sent back to the number you paid from.</Text>
          </Paper>
          <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="md">
            {b.tickets.map((t) => <TicketCard key={t.reference} t={t} session={session} requiresId={b.requiresPassengerId} onChanged={update} />)}
          </SimpleGrid>
        </>
      )}
    </Stack>
  )
}

function TicketCard({ t, session, requiresId, onChanged }: { t: ManagedTicket; session: string; requiresId: boolean; onChanged: (b: ManagedBooking) => void }) {
  const [renaming, setRenaming] = useState(false)
  const [cancelling, setCancelling] = useState(false)
  const [name, setName] = useState(t.name)
  const [idNumber, setIdNumber] = useState('')
  const rename = useMutation({ mutationFn: () => api.manageName(session, t.reference, name.trim(), idNumber.trim() || null),
    onSuccess: (b) => { onChanged(b); setRenaming(false) } })
  const cancel = useMutation({ mutationFn: () => api.manageCancel(session, t.reference), onSuccess: (b) => { onChanged(b); setCancelling(false) } })
  const status = ({ ISSUED: ['Valid', 'teal'], BOARDED: ['Boarded', 'teal'], CANCELLED: ['Cancelled', 'gray'], MOVED: ['Moved', 'gray'], NO_SHOW: ['Not used', 'gray'] } as Record<string, [string, string]>)[t.status] ?? [t.status, 'gray']
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group justify="space-between" mb="xs"><Text fw={700}>{t.reference}</Text><Badge variant="light" color={status[1]}>{status[0]}</Badge></Group>
      <Text>{t.name}{t.type === 'CHILD' ? ' (child)' : ''} · Seat {t.seatNumber}</Text>
      <Text size="sm" c="dimmed">{kwacha(t.price)}</Text>
      {t.refundStatus && <Text size="sm" mt={4}>Refund: {({ REQUESTED: 'waiting for the bus company to approve', APPROVED: 'approved, being paid', PAID: 'paid back', REFUSED: 'refused' } as Record<string, string>)[t.refundStatus] ?? t.refundStatus}</Text>}
      <Group mt="sm">
        {t.canChangeName && <Button size="xs" variant="light" color="teal" radius="xl" onClick={() => setRenaming(true)}>Change name</Button>}
        {t.canCancel && <Button size="xs" variant="light" color="red" radius="xl" onClick={() => setCancelling(true)}>Cancel ticket</Button>}
      </Group>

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
          <Text>Seat {t.seatNumber} will go back on sale. {t.refundIfCancelled != null && t.refundIfCancelled > 0
            ? <>You'll get <b>{kwacha(t.refundIfCancelled)}</b> back, to the number you paid from, once the bus company approves.</>
            : <>Under the bus company's policy, <b>no refund</b> is due this close to departure.</>}</Text>
          {cancel.error && <ApiError error={cancel.error} />}
          <Group>
            <Button color="red" radius="xl" loading={cancel.isPending} onClick={() => cancel.mutate()}>Cancel ticket</Button>
            <Button variant="subtle" color="gray" onClick={() => setCancelling(false)}>Keep it</Button>
          </Group>
        </Stack>
      </Modal>
    </Paper>
  )
}
