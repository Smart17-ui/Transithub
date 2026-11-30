import { useState } from 'react'
import { Alert, Badge, Button, Group, Modal, NumberInput, Paper, SegmentedControl, Select, SimpleGrid, Stack, Text, TextInput } from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate } from 'react-router'
import { api } from '../api/client'
import type { Refund, SalesShift, Ticket } from '../api/types'
import { ApiError } from '../components/common'
import { kwacha, timeOf } from './CounterPage'

/**
 * Everything at the counter besides selling (Release 2 §5.6, §5.8): find a ticket, pay
 * approved refunds, sort out passengers of trips we cancelled, and close the shift.
 */
export function CounterTools({ token, shift }: { token: string; shift: SalesShift }) {
  return (
    <SimpleGrid cols={{ base: 1, md: 2 }} spacing="lg">
      <FindTicket token={token} />
      <RefundsToPay token={token} />
      <ToResolve token={token} />
      <CloseShift token={token} shift={shift} />
    </SimpleGrid>
  )
}

function FindTicket({ token }: { token: string }) {
  const navigate = useNavigate()
  const [reference, setReference] = useState('')
  const find = useMutation({ mutationFn: () => api.ticketByReference(token, reference.trim()), onSuccess: (t) => navigate(`/tickets/${t.id}`) })
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Text fw={700} mb="xs">Find a ticket</Text>
      <Text size="sm" c="dimmed" mb="sm">To reprint it, or to cancel it for a passenger.</Text>
      <Group align="flex-end">
        <TextInput placeholder="TKT-2026-000123" value={reference} onChange={(e) => setReference(e.currentTarget.value)} style={{ flex: 1 }} />
        <Button radius="xl" variant="default" disabled={!reference.trim()} loading={find.isPending} onClick={() => find.mutate()}>Find</Button>
      </Group>
      {find.error && <Text size="sm" c="red" mt="xs">No ticket with this number.</Text>}
    </Paper>
  )
}

function RefundsToPay({ token }: { token: string }) {
  const qc = useQueryClient()
  const refunds = useQuery({ queryKey: ['refunds', 'APPROVED'], queryFn: () => api.refunds(token, 'APPROVED') })
  const [paying, setPaying] = useState<Refund | null>(null)
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Text fw={700} mb="xs">Refunds to pay</Text>
      <Text size="sm" c="dimmed" mb="sm">Approved by a supervisor. Pay cash from your drawer, or send mobile money and record the transaction ID.</Text>
      <Stack gap={6}>
        {(refunds.data ?? []).map((r) => (
          <Group key={r.id} justify="space-between" className="list-row" py={4}>
            <div><Text size="sm" fw={600}>{kwacha(r.amount)} · {r.passengerName}</Text><Text size="xs" c="dimmed">{r.ticketReference}</Text></div>
            <Button size="xs" color="teal" radius="xl" onClick={() => setPaying(r)}>Pay</Button>
          </Group>
        ))}
        {refunds.data?.length === 0 && <Text size="sm" c="dimmed">Nothing to pay.</Text>}
      </Stack>
      {paying && <PayRefund token={token} refund={paying} onClose={() => { setPaying(null); qc.invalidateQueries({ queryKey: ['refunds'] }); qc.invalidateQueries({ queryKey: ['shift'] }) }} />}
    </Paper>
  )
}

function PayRefund({ token, refund, onClose }: { token: string; refund: Refund; onClose: () => void }) {
  // R3-14: a refund of an online payment goes back only to the number that paid.
  const locked = refund.payToNetwork
  const [method, setMethod] = useState<'CASH' | 'MTN_MOMO' | 'AIRTEL_MONEY' | 'ZAMTEL_MONEY'>(locked ?? 'CASH')
  const [reference, setReference] = useState('')
  const pay = useMutation({ mutationFn: () => api.payRefund(token, refund.id, refund.version, method, method === 'CASH' ? null : reference.trim()), onSuccess: onClose })
  return (
    <Modal opened onClose={onClose} centered radius="lg" title={<Text fw={700}>Pay {kwacha(refund.amount)} to {refund.passengerName}</Text>}>
      {locked
        ? <Alert color="teal" variant="light" title="Paid online">
            Send the money back only to the number that paid: <b>{{ MTN_MOMO: 'MTN MoMo', AIRTEL_MONEY: 'Airtel Money', ZAMTEL_MONEY: 'Zamtel Money' }[locked]} {refund.payToPhone}</b>. Online payments can't be refunded in cash or to another number.
          </Alert>
        : <SegmentedControl fullWidth value={method} onChange={(v) => setMethod(v as typeof method)}
            data={[{ value: 'CASH', label: 'Cash' }, { value: 'MTN_MOMO', label: 'MTN MoMo' }, { value: 'AIRTEL_MONEY', label: 'Airtel Money' }, { value: 'ZAMTEL_MONEY', label: 'Zamtel Money' }]} />}
      {method !== 'CASH' && <TextInput mt="sm" label="Transaction ID of the money you sent" value={reference} onChange={(e) => setReference(e.currentTarget.value)} />}
      {pay.error && <ApiError error={pay.error} />}
      <Button mt="md" fullWidth color="teal" radius="xl" disabled={method !== 'CASH' && !reference.trim()} loading={pay.isPending} onClick={() => pay.mutate()}>Paid</Button>
    </Modal>
  )
}

function ToResolve({ token }: { token: string }) {
  const qc = useQueryClient()
  const tickets = useQuery({ queryKey: ['to-resolve'], queryFn: () => api.toResolve(token) })
  const [moving, setMoving] = useState<Ticket | null>(null)
  const refund = useMutation({
    mutationFn: (t: Ticket) => api.cancelTicket(token, t.id, t.version, 'Trip cancelled by the company: full refund'),
    onSuccess: () => { qc.invalidateQueries({ queryKey: ['to-resolve'] }); qc.invalidateQueries({ queryKey: ['refunds'] }) },
  })
  if (tickets.data?.length === 0) return null
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group gap="xs" mb="xs"><Text fw={700}>Passengers of cancelled trips</Text><Badge color="orange" variant="light">{tickets.data?.length ?? 0}</Badge></Group>
      <Text size="sm" c="dimmed" mb="sm">Each can move to another trip free of charge, or get the full price back.</Text>
      {refund.error && <ApiError error={refund.error} />}
      <Stack gap={6}>
        {(tickets.data ?? []).map((t) => (
          <Group key={t.id} justify="space-between" className="list-row" py={4} wrap="wrap">
            <div><Text size="sm" fw={600}>{t.passengerName} · {t.passengerPhone}</Text>
              <Text size="xs" c="dimmed">{t.reference} · {t.fromStop} → {t.toStop} · was {timeOf(t.departsFromStopAt)}</Text></div>
            <Group gap="xs">
              <Button size="xs" variant="default" radius="xl" onClick={() => setMoving(t)}>Move</Button>
              <Button size="xs" color="orange" radius="xl" loading={refund.isPending} onClick={() => refund.mutate(t)}>Full refund</Button>
            </Group>
          </Group>
        ))}
      </Stack>
      {moving && <MoveTicket token={token} ticket={moving} onClose={() => { setMoving(null); qc.invalidateQueries({ queryKey: ['to-resolve'] }) }} />}
    </Paper>
  )
}

function MoveTicket({ token, ticket, onClose }: { token: string; ticket: Ticket; onClose: () => void }) {
  const navigate = useNavigate()
  const today = new Intl.DateTimeFormat('en-CA', { timeZone: 'Africa/Lusaka' }).format(new Date())
  const [day, setDay] = useState(today)
  const trips = useQuery({ queryKey: ['trips', day], queryFn: () => api.trips(token, day, day) })
  const [tripId, setTripId] = useState<string | null>(null)
  const [seat, setSeat] = useState<number | ''>('')
  const options = (trips.data ?? []).filter((t) => t.routeName === ticket.routeName && t.status === 'SCHEDULED' && t.id !== ticket.tripId && new Date(t.departureAt) > new Date())
  const move = useMutation({ mutationFn: () => api.moveTicket(token, ticket.id, ticket.version, tripId!, Number(seat)), onSuccess: (t) => { onClose(); navigate(`/tickets/${t.id}?print=1`) } })
  return (
    <Modal opened onClose={onClose} centered radius="lg" title={<Text fw={700}>Move {ticket.passengerName} free of charge</Text>}>
      <Stack gap="sm">
        <TextInput type="date" label="Day" value={day} onChange={(e) => e.currentTarget.value && setDay(e.currentTarget.value)} />
        <Select label="Trip" data={options.map((t) => ({ value: t.id, label: `${timeOf(t.departureAt)} ${t.routeName}` }))} value={tripId} onChange={setTripId} />
        <NumberInput label="Seat" min={1} value={seat} onChange={(v) => setSeat(v === '' ? '' : Number(v))} description="Check the seat map on the counter if unsure" />
        {move.error && <ApiError error={move.error} />}
        <Button color="teal" radius="xl" disabled={!tripId || !seat} loading={move.isPending} onClick={() => move.mutate()}>Move and print new ticket</Button>
      </Stack>
    </Modal>
  )
}

function CloseShift({ token, shift }: { token: string; shift: SalesShift }) {
  const qc = useQueryClient()
  const [open, setOpen] = useState(false)
  const [counted, setCounted] = useState<number | ''>('')
  const close = useMutation({ mutationFn: () => api.closeShift(token, Number(counted)), onSuccess: () => { setOpen(false); qc.invalidateQueries({ queryKey: ['shift'] }) } })
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Text fw={700} mb="xs">End of shift</Text>
      <Text size="sm" c="dimmed" mb="sm">Count the cash in your drawer. A supervisor then checks it against your sales and refunds.</Text>
      <Button color="orange" radius="xl" onClick={() => setOpen(true)}>Close my shift</Button>
      <Modal opened={open} onClose={() => setOpen(false)} centered radius="lg" title={<Text fw={700}>Close your shift at {shift.officeName}</Text>}>
        <Text size="sm">You sold {shift.ticketsSold} tickets since {timeOf(shift.openedAt)}.</Text>
        <NumberInput mt="md" label="Cash you counted" prefix="K" decimalScale={2} min={0} value={counted} onChange={(v) => setCounted(v === '' ? '' : Number(v))}
          description="Count it before looking at the total: the supervisor compares the two." />
        <Alert mt="md" color="gray" variant="light">After closing you can’t sell until a supervisor has checked your cash.</Alert>
        {close.error && <ApiError error={close.error} />}
        <Button mt="md" fullWidth color="orange" radius="xl" disabled={counted === ''} loading={close.isPending} onClick={() => close.mutate()}>Close shift</Button>
      </Modal>
    </Paper>
  )
}
