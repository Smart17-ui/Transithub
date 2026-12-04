import { useState } from 'react'
import { Alert, Badge, Button, Group, Modal, NumberInput, Paper, Stack, Table, Text, Textarea } from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { PageHeader } from '../components/PageHeader'
import { Kpi, KpiStrip } from '../components/Panels'
import { IconShieldCheck } from '@tabler/icons-react'
import { LIVE } from '../lib/live'
import { api } from '../api/client'
import type { ShiftReview } from '../api/types'
import { ApiError, useMe } from '../components/common'
import { kwacha, timeOf } from './CounterPage'

/**
 * The Ticket Supervisor's desk (Release 2 §5.6, §5.8): approve or refuse refunds, and
 * check each agent's cash at the end of the shift. Never your own.
 */
export function SupervisorPage({ token }: { token: string }) {
  const { can, me } = useMe(token)
  // The Company Administrator confirms cash-ups a supervisor counted for an absent agent (R2-14).
  const admin = can('company-user.manage')
  if (!can('refund.approve') && !can('shift.confirm') && !admin) return <Alert color="red">This page is for ticket supervisors.</Alert>
  return (
    <Stack gap="lg">
      <PageHeader icon={IconShieldCheck} section="Ticket office" title="Refunds and cash-ups"
        description="Approve refunds your agents ask for, and check each agent’s cash when they close their shift. Never your own." />
      <Waiting token={token} />
      {can('shift.confirm') && <OverdueShifts token={token} />}
      {can('refund.approve') && <Refunds token={token} myName={me?.displayName ?? null} />}
      {(can('shift.confirm') || admin) && <CashUps token={token} onlyOnBehalf={!can('shift.confirm')} />}
    </Stack>
  )
}

/** What is waiting on this desk, from the company overview. */
function Waiting({ token }: { token: string }) {
  const overview = useQuery({ queryKey: ['overview'], queryFn: () => api.overview(token), ...LIVE })
  const o = overview.data
  return (
    <KpiStrip label="Waiting">
      <Kpi label="Refunds to approve" value={o?.refundsToApprove ?? '–'} warn={!!o && o.refundsToApprove > 0} hint="Asked for by agents" />
      <Kpi label="Refunds to pay" value={o?.refundsToPay ?? '–'} hint="Approved, paid at the counter" />
      <Kpi label="Cash-ups to check" value={o?.cashUpsToCheck ?? '–'} warn={!!o && o.cashUpsToCheck > 0} hint={`${o?.shiftsOpen ?? 0} shift${o?.shiftsOpen === 1 ? '' : 's'} open now`} />
      <Kpi label="Online payments to check" value={o?.paymentsUnresolved ?? '–'} warn={!!o && o.paymentsUnresolved > 0}
        hint="No final answer from the provider: check your mobile-money statement" />
    </KpiStrip>
  )
}

function Refunds({ token, myName }: { token: string; myName: string | null }) {
  const qc = useQueryClient()
  const refunds = useQuery({ queryKey: ['refunds', 'REQUESTED'], queryFn: () => api.refunds(token, 'REQUESTED'), ...LIVE })
  const [notes, setNotes] = useState<Record<string, string>>({})
  const decide = useMutation({
    mutationFn: ({ id, version, approve }: { id: string; version: number; approve: boolean }) => api.decideRefund(token, id, version, approve, notes[id] ?? null),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['refunds'] }),
  })
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Text fw={700} mb="sm">Refunds waiting for approval</Text>
      {decide.error && <ApiError error={decide.error} />}
      <Stack gap="sm">
        {(refunds.data ?? []).map((r) => (
          <Paper key={r.id} withBorder radius="md" p="sm">
            <Group justify="space-between" wrap="wrap">
              <div>
                <Text fw={700}>{kwacha(r.amount)} to {r.passengerName}</Text>
                <Text size="xs" c="dimmed">Ticket {r.ticketReference} (paid {kwacha(r.ticketPrice)}) · asked by {r.requestedBy} at {timeOf(r.requestedAt)}</Text>
                {r.basis === 'TRIP_CANCELLED' && <Badge mt={4} size="xs" variant="light" color="orange">We cancelled the trip: full refund</Badge>}
                {r.basis === 'LATE_PAYMENT' && <Badge mt={4} size="xs" variant="light" color="orange">Paid online after the bus filled up: full refund</Badge>}
                {r.payToPhone && <Text size="xs" c="dimmed">Paid online: refund only to {r.payToPhone}</Text>}
              </div>
              {r.requestedBy === myName ? <Text size="xs" c="dimmed">Your own request: another supervisor approves it.</Text> : (
                <Group gap="xs">
                  <Textarea size="xs" placeholder="Note (needed to refuse)" autosize minRows={1} w={220} value={notes[r.id] ?? ''}
                    onChange={(e) => setNotes({ ...notes, [r.id]: e.currentTarget.value })} />
                  <Button size="xs" variant="default" radius="xl" onClick={() => decide.mutate({ id: r.id, version: r.version, approve: false })}>Refuse</Button>
                  <Button size="xs" color="teal" radius="xl" onClick={() => decide.mutate({ id: r.id, version: r.version, approve: true })}>Approve</Button>
                </Group>
              )}
            </Group>
          </Paper>
        ))}
        {refunds.data?.length === 0 && <Text size="sm" c="dimmed">No refunds waiting.</Text>}
      </Stack>
    </Paper>
  )
}

/** R2-14: shifts still open after 12 hours; a supervisor can close one for an absent agent. */
function OverdueShifts({ token }: { token: string }) {
  const qc = useQueryClient()
  const overdue = useQuery({ queryKey: ['shifts', 'OVERDUE'], queryFn: () => api.shifts(token, 'OVERDUE'), ...LIVE })
  const [closing, setClosing] = useState<ShiftReview | null>(null)
  const [cash, setCash] = useState<number | ''>('')
  const [reason, setReason] = useState('')
  const close = useMutation({
    mutationFn: () => api.closeShiftOnBehalf(token, closing!.id, closing!.version, Number(cash), reason.trim()),
    onSuccess: () => { setClosing(null); setCash(''); setReason(''); qc.invalidateQueries({ queryKey: ['shifts'] }); qc.invalidateQueries({ queryKey: ['overview'] }) },
  })
  if (!overdue.data?.length) return null
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group gap="xs" mb="xs"><Text fw={700}>Shifts still open</Text><Badge color="orange" variant="light">{overdue.data.length}</Badge></Group>
      <Text size="sm" c="dimmed" mb="sm">Open more than 12 hours. The agent must close and count their drawer before selling again. If they're away, count the drawer and close it for them.</Text>
      <Stack gap="xs">
        {overdue.data.map((s) => (
          <Group key={s.id} justify="space-between" wrap="wrap">
            <Text size="sm"><b>{s.agent}</b> · {s.officeName} · opened {new Date(s.openedAt).toLocaleString('en-GB', { timeZone: 'Africa/Lusaka', weekday: 'short', hour: '2-digit', minute: '2-digit' })} · expected cash {kwacha(s.expectedCash)}</Text>
            <Button size="xs" variant="light" color="orange" radius="xl" onClick={() => setClosing(s)}>Close for {s.agent.split(' ')[0]}</Button>
          </Group>
        ))}
      </Stack>
      <Modal opened={!!closing} onClose={() => setClosing(null)} centered radius="lg" title={<Text fw={700}>Close {closing?.agent}'s shift</Text>}>
        <Stack gap="sm">
          <Text size="sm">Count the cash in the drawer, ideally with a colleague. Someone else (another supervisor or the Company Administrator) then confirms it.</Text>
          <NumberInput label="Cash counted (K)" min={0} decimalScale={2} value={cash} onChange={(v) => setCash(v === '' ? '' : Number(v))} />
          <Textarea label="Why are you closing it for them?" placeholder="e.g. Joseph is off sick; counted with the office manager" value={reason}
            onChange={(e) => setReason(e.currentTarget.value)} autosize minRows={2} />
          {close.error && <ApiError error={close.error} />}
          <Button color="orange" radius="xl" disabled={cash === '' || !reason.trim()} loading={close.isPending} onClick={() => close.mutate()}>Close shift</Button>
        </Stack>
      </Modal>
    </Paper>
  )
}

function CashUps({ token, onlyOnBehalf }: { token: string; onlyOnBehalf: boolean }) {
  const qc = useQueryClient()
  const shifts = useQuery({
    queryKey: ['shifts', 'CLOSING'], queryFn: () => api.shifts(token, 'CLOSING'),
    select: (list) => onlyOnBehalf ? list.filter((s) => s.closedOnBehalfBy) : list,
  })
  const recent = useQuery({ queryKey: ['shifts', 'CLOSED'], queryFn: () => api.shifts(token, 'CLOSED') })
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Text fw={700} mb="sm">Cash-ups to check</Text>
      <Stack gap="sm">
        {(shifts.data ?? []).map((s) => <CashUp key={s.id} token={token} shift={s} onDone={() => qc.invalidateQueries({ queryKey: ['shifts'] })} />)}
        {shifts.data?.length === 0 && <Text size="sm" c="dimmed">No closed shifts waiting.</Text>}
      </Stack>
      {(recent.data ?? []).length > 0 && (
        <>
          <Text fw={700} mt="lg" mb="xs" size="sm">Recently confirmed</Text>
          <Table verticalSpacing={4}>
            <Table.Tbody>
              {recent.data!.slice(0, 10).map((s) => (
                <Table.Tr key={s.id}>
                  <Table.Td>{s.agent}</Table.Td><Table.Td>{s.officeName}</Table.Td><Table.Td>{kwacha(s.expectedCash)}</Table.Td>
                  <Table.Td>{s.difference && s.difference !== 0 ? <Badge color="orange" variant="light">{kwacha(s.difference)}</Badge> : <Badge color="green" variant="light">Exact</Badge>}</Table.Td>
                  <Table.Td><Text size="xs" c="dimmed">checked by {s.confirmedBy}</Text></Table.Td>
                </Table.Tr>
              ))}
            </Table.Tbody>
          </Table>
        </>
      )}
    </Paper>
  )
}

function CashUp({ token, shift, onDone }: { token: string; shift: ShiftReview; onDone: () => void }) {
  const [reason, setReason] = useState('')
  const differs = (shift.difference ?? 0) !== 0
  const confirm = useMutation({ mutationFn: () => api.confirmShift(token, shift.id, shift.version, reason.trim() || null), onSuccess: onDone })
  return (
    <Paper withBorder radius="md" p="md">
      <Group justify="space-between" wrap="wrap" align="flex-start">
        <div>
          <Text fw={700}>{shift.agent} · {shift.officeName}</Text>
          {shift.closedOnBehalfBy && <Text size="xs" c="orange">Closed for the agent by {shift.closedOnBehalfBy}: {shift.closedOnBehalfReason}</Text>}
          <Text size="xs" c="dimmed">From {timeOf(shift.openedAt)} to {shift.declaredAt ? timeOf(shift.declaredAt) : '—'} · {shift.ticketsSold} tickets{shift.manualReceipts ? ` (${shift.manualReceipts} from manual receipts)` : ''}</Text>
        </div>
        <Stack gap={2} align="flex-end">
          <Text size="sm">Cash sales {kwacha(shift.cashSales)} − cash refunds {kwacha(shift.cashRefunds)} = expected <b>{kwacha(shift.expectedCash)}</b></Text>
          <Text size="sm">Counted by {shift.closedOnBehalfBy ?? 'the agent'} <b>{kwacha(shift.declaredCash ?? 0)}</b></Text>
          <Badge color={differs ? 'red' : 'green'} variant="light">{differs ? `${(shift.difference ?? 0) > 0 ? 'Over' : 'Short'} by ${kwacha(Math.abs(shift.difference ?? 0))}` : 'Cash matches'}</Badge>
        </Stack>
      </Group>
      {shift.mobilePayments.length > 0 && (
        <>
          <Text size="sm" fw={600} mt="sm">Mobile-money payments to find in your company account</Text>
          <Table verticalSpacing={2} mt={4}>
            <Table.Tbody>
              {shift.mobilePayments.map((m) => (
                <Table.Tr key={m.ticketReference}><Table.Td><Text size="xs" ff="monospace">{m.reference}</Text></Table.Td>
                  <Table.Td><Text size="xs">{m.method === 'MTN_MOMO' ? 'MTN MoMo' : m.method === 'AIRTEL_MONEY' ? 'Airtel Money' : 'Zamtel Money'}</Text></Table.Td>
                  <Table.Td><Text size="xs">{kwacha(m.amount)}</Text></Table.Td><Table.Td><Text size="xs" c="dimmed">{m.ticketReference}</Text></Table.Td></Table.Tr>
              ))}
            </Table.Tbody>
          </Table>
        </>
      )}
      {differs && <Textarea mt="sm" label="Why is the cash different?" required value={reason} onChange={(e) => setReason(e.currentTarget.value)} autosize minRows={1} />}
      {confirm.error && <ApiError error={confirm.error} />}
      <Group justify="flex-end" mt="sm">
        <Button color="teal" radius="xl" disabled={differs && !reason.trim()} loading={confirm.isPending} onClick={() => confirm.mutate()}>Confirm cash-up</Button>
      </Group>
    </Paper>
  )
}
