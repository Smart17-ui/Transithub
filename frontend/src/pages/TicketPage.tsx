import { useEffect, useState } from 'react'
import { Alert, Button, Group, Modal, Paper, Text, Textarea } from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useNavigate, useParams, useSearchParams } from 'react-router'
import { api } from '../api/client'
import { ApiError, useMe } from '../components/common'
import type { Ticket } from '../api/types'
import { kwacha, timeOf } from './CounterPage'

/** A ticket, laid out to print on any office printer (R2-3). Opens the print dialog after a sale. */
const dayOf = (iso: string) => new Intl.DateTimeFormat('en-GB', { timeZone: 'Africa/Lusaka', weekday: 'short', day: 'numeric', month: 'short', year: 'numeric' }).format(new Date(iso))
const paymentLabel: Record<string, string> = { CASH: 'Cash', MTN_MOMO: 'MTN MoMo', AIRTEL_MONEY: 'Airtel Money', ZAMTEL_MONEY: 'Zamtel Money', MOVED: 'Moved from another ticket' }

export function TicketPage({ token }: { token: string }) {
  const { id } = useParams()
  const navigate = useNavigate()
  const [params] = useSearchParams()
  const ticket = useQuery({ queryKey: ['ticket', id], queryFn: () => api.ticket(token, id!) })
  const t = ticket.data
  useEffect(() => {
    if (t && params.get('print') === '1') setTimeout(() => window.print(), 300)
  }, [t, params])
  if (ticket.error) return <ApiError error={ticket.error} />
  if (!t) return <Text c="dimmed">Loading ticket…</Text>
  return (
    <div>
      <Group className="no-print" mb="md">
        <Button variant="default" radius="xl" onClick={() => (window.history.length > 1 ? navigate(-1) : navigate('/'))}>Back</Button>
        <Button color="teal" radius="xl" onClick={() => window.print()}>Print ticket</Button>
        {t.status === 'ISSUED' && <CancelTicket token={token} ticket={t} />}
      </Group>
      {t.status === 'CANCELLED' && <Alert color="red" mb="md" className="no-print">This ticket is cancelled.</Alert>}
      <Paper className="printable-ticket" radius="md" p="lg" withBorder maw={420}>
        <Text fw={800} size="lg">{t.companyName}</Text>
        <Text size="xs" c="dimmed">{t.companyCode} · on TransitHub</Text>
        <div className="ticket-rule" />
        <Text size="xs" tt="uppercase" c="dimmed">Ticket</Text>
        <Text fw={800} size="xl" ff="monospace">{t.reference}</Text>
        <div className="ticket-rule" />
        <Text fw={700} size="lg">{t.fromStop} → {t.toStop}</Text>
        <Text>{dayOf(t.departsFromStopAt)} · departs {timeOf(t.departsFromStopAt)}</Text>
        <Text size="sm" c="dimmed">{t.routeName}{t.busRegistration ? ` · bus ${t.busRegistration}` : ''}</Text>
        <Group justify="space-between" mt="sm">
          <div><Text size="xs" c="dimmed">Seat</Text><Text fw={800} size="xl">{t.seatNumber}</Text></div>
          <div><Text size="xs" c="dimmed">Passenger</Text><Text fw={600}>{t.passengerName}</Text>
            <Text size="xs" c="dimmed">{t.passengerType === 'CHILD' ? 'Child' : 'Adult'}{t.passengerPhone ? ` · ${t.passengerPhone}` : ''}</Text></div>
        </Group>
        <div className="ticket-rule" />
        <Group justify="space-between">
          <Text fw={700}>{kwacha(t.price)}</Text>
          <Text size="sm">{paymentLabel[t.paymentMethod] ?? t.paymentMethod}{t.paymentReference ? ` · ${t.paymentReference}` : ''}</Text>
        </Group>
        <Text size="xs" c="dimmed" mt="xs">Sold {new Date(t.soldAt).toLocaleString('en-GB', { timeZone: 'Africa/Lusaka' })}{t.officeName ? ` at ${t.officeName}` : ''} by {t.soldBy}</Text>
        {t.manualReceiptNumber && <Text size="xs" c="dimmed">Manual receipt {t.manualReceiptNumber}</Text>}
        <Text size="xs" mt="sm">Please be at the bus 30 minutes before departure. Show this ticket or your SMS when you board.</Text>
      </Paper>
    </div>
  )
}

function CancelTicket({ token, ticket }: { token: string; ticket: Ticket }) {
  const { can } = useMe(token)
  const qc = useQueryClient()
  const [open, setOpen] = useState(false)
  const [reason, setReason] = useState('')
  const quote = useQuery({ queryKey: ['refund-quote', ticket.id], queryFn: () => api.refundQuote(token, ticket.id), enabled: open })
  const cancel = useMutation({
    mutationFn: () => api.cancelTicket(token, ticket.id, ticket.version, reason.trim()),
    onSuccess: () => { setOpen(false); qc.invalidateQueries({ queryKey: ['ticket', ticket.id] }); qc.invalidateQueries({ queryKey: ['refunds'] }) },
  })
  if (!can('ticket.cancel')) return null
  return (
    <>
      <Button variant="subtle" color="red" radius="xl" onClick={() => setOpen(true)}>Cancel ticket</Button>
      <Modal opened={open} onClose={() => setOpen(false)} centered radius="lg" title={<Text fw={700}>Cancel {ticket.reference}?</Text>}>
        <Text size="sm">Seat {ticket.seatNumber} goes back on sale straight away.</Text>
        <Text size="sm" mt="xs">{quote.data ? (quote.data.amount > 0
          ? <>Under your company’s refund policy the passenger gets <b>{kwacha(quote.data.amount)}</b> back, once a supervisor approves.</>
          : 'Under your company’s refund policy nothing is refunded now.') : 'Working out the refund…'}</Text>
        <Textarea mt="md" label="Reason" required value={reason} onChange={(e) => setReason(e.currentTarget.value)} autosize minRows={2} />
        {cancel.error && <ApiError error={cancel.error} />}
        <Group justify="flex-end" mt="md">
          <Button variant="default" radius="xl" onClick={() => setOpen(false)}>Keep ticket</Button>
          <Button color="red" radius="xl" disabled={!reason.trim()} loading={cancel.isPending} onClick={() => cancel.mutate()}>Cancel ticket</Button>
        </Group>
      </Modal>
    </>
  )
}
