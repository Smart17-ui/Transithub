import { useState } from 'react'
import {
  Alert, Badge, Button, Group, NumberInput, Paper, SegmentedControl, Select, SimpleGrid, Stack, Switch, Table, Text, Textarea, TextInput,
} from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { IconBuildingBank, IconPercentage, IconWorldWww } from '@tabler/icons-react'
import { api } from '../api/client'
import type { OnlineSalesSettings, PayoutAccount, PayoutMethod } from '../api/types'
import { ApiError, useMe } from '../components/common'
import { PageHeader } from '../components/PageHeader'
import { kwacha } from '../lib/ticketing'

/**
 * Release 3 §5.1: what a company needs before its trips are sold online. The Company
 * Administrator adds a payout account (verified by TransitHub, BP-03 K), switches online
 * sales on and chooses when they close; TransitHub's Compliance Officers verify accounts
 * and its administrators set commission rates.
 */
const METHOD_LABEL: Record<PayoutMethod, string> = { MTN_MOMO: 'MTN MoMo', AIRTEL_MONEY: 'Airtel Money', ZAMTEL_MONEY: 'Zamtel Money', BANK: 'Bank account' }
const STATUS: Record<PayoutAccount['status'], { label: string; color: string }> = {
  SUBMITTED: { label: 'Waiting for TransitHub to verify', color: 'orange' },
  VERIFIED: { label: 'Verified', color: 'green' },
  REJECTED: { label: 'Not accepted', color: 'red' },
  REPLACED: { label: 'Replaced', color: 'gray' },
}
const CUTOFFS = [30, 60, 90, 120, 180].map((m) => ({ value: String(m), label: m < 60 ? `${m} minutes before departure` : `${m / 60} hour${m === 60 ? '' : 's'} before departure` }))

export function OnlineSalesPage({ token }: { token: string }) {
  const { can } = useMe(token)
  const settings = useQuery({ queryKey: ['online-sales'], queryFn: () => api.onlineSales(token), enabled: can('online-sales.manage') })
  if (!can('online-sales.manage')) return <Alert color="red" title="Company administrators only">Only your Company Administrator sets up online sales.</Alert>
  return (
    <Stack gap="lg">
      <PageHeader icon={IconWorldWww} section="Administration" title="Online sales"
        description="Sell your trips on TransitHub to passengers anywhere in Zambia. Seats are shared with your counter, so nothing is sold twice." />
      {settings.error && <ApiError error={settings.error} />}
      {settings.data && (
        <>
          <Status s={settings.data} />
          <SimpleGrid cols={{ base: 1, lg: 2 }} spacing="lg">
            <Payout token={token} s={settings.data} />
            <Switching token={token} s={settings.data} />
          </SimpleGrid>
        </>
      )}
    </Stack>
  )
}

function Status({ s }: { s: OnlineSalesSettings }) {
  return s.listed
    ? <Alert color="teal" title="Your trips are on sale online">Passengers can find and book your trips until {s.cutoffMinutes} minutes before departure.</Alert>
    : <Alert color="orange" title="Not on sale online yet">{s.notListedBecause}</Alert>
}

function Payout({ token, s }: { token: string; s: OnlineSalesSettings }) {
  const qc = useQueryClient()
  const [editing, setEditing] = useState(false)
  const [method, setMethod] = useState<PayoutMethod>('MTN_MOMO')
  const [form, setForm] = useState({ accountNumber: '', bankName: '', holderKind: 'COMPANY' as 'COMPANY' | 'DIRECTOR', holderName: '' })
  const submit = useMutation({
    mutationFn: () => api.submitPayoutAccount(token, {
      method, accountNumber: form.accountNumber, bankName: method === 'BANK' ? form.bankName : null,
      holderKind: form.holderKind, holderName: form.holderName,
    }),
    onSuccess: () => { setEditing(false); qc.invalidateQueries({ queryKey: ['online-sales'] }) },
  })
  const a = s.payoutAccount
  const showForm = editing || !a
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group gap="xs" mb="xs"><IconBuildingBank size={18} /><Text fw={700}>Payout account</Text></Group>
      <Text size="sm" c="dimmed" mb="md">Online ticket money is paid here. It must be in your company's name or a director's name; TransitHub checks it before you can sell online.</Text>
      {s.lastRejected && (
        <Alert color="red" mb="md" title="Your last account was not accepted">{s.lastRejected.decisionNote}</Alert>
      )}
      {a && !editing && (
        <Stack gap={4} mb="md">
          <Group justify="space-between"><Text fw={600}>{METHOD_LABEL[a.method]}{a.bankName ? ` · ${a.bankName}` : ''}</Text>
            <Badge color={STATUS[a.status].color} variant="light">{STATUS[a.status].label}</Badge></Group>
          <Text size="sm">{a.accountNumber}</Text>
          <Text size="sm" c="dimmed">In the name of {a.holderName} ({a.holderKind === 'COMPANY' ? 'the company' : 'a director'})</Text>
          <Button variant="subtle" color="gray" size="xs" w="fit-content" mt="xs" onClick={() => setEditing(true)}>Use a different account</Button>
          {a.status === 'VERIFIED' && <Text size="xs" c="dimmed">Changing it pauses online sales until TransitHub verifies the new one.</Text>}
        </Stack>
      )}
      {showForm && (
        <Stack gap="sm">
          <SegmentedControl fullWidth value={method} onChange={(v) => setMethod(v as PayoutMethod)}
            data={(Object.keys(METHOD_LABEL) as PayoutMethod[]).map((m) => ({ value: m, label: METHOD_LABEL[m] }))} />
          {method === 'BANK' && <TextInput label="Bank" required placeholder="e.g. Zanaco" value={form.bankName} onChange={(e) => setForm({ ...form, bankName: e.currentTarget.value })} />}
          <TextInput label={method === 'BANK' ? 'Account number' : 'Mobile money number'} required
            placeholder={method === 'BANK' ? 'Digits only' : method === 'MTN_MOMO' ? '096… or 076…' : method === 'AIRTEL_MONEY' ? '097… or 077…' : '095… or 075…'}
            value={form.accountNumber} onChange={(e) => setForm({ ...form, accountNumber: e.currentTarget.value })} />
          <Select label="The account is in the name of" allowDeselect={false} value={form.holderKind}
            onChange={(v) => setForm({ ...form, holderKind: (v ?? 'COMPANY') as 'COMPANY' | 'DIRECTOR' })}
            data={[{ value: 'COMPANY', label: 'The company' }, { value: 'DIRECTOR', label: 'One of the directors' }]} />
          <TextInput label="Account holder's name" required description="Exactly as the bank or mobile-money provider shows it"
            value={form.holderName} onChange={(e) => setForm({ ...form, holderName: e.currentTarget.value })} />
          {submit.error && <ApiError error={submit.error} />}
          <Group>
            <Button color="teal" radius="xl" loading={submit.isPending}
              disabled={!form.accountNumber.trim() || !form.holderName.trim() || (method === 'BANK' && !form.bankName.trim())}
              onClick={() => submit.mutate()}>Send for verification</Button>
            {editing && <Button variant="subtle" color="gray" onClick={() => setEditing(false)}>Cancel</Button>}
          </Group>
        </Stack>
      )}
    </Paper>
  )
}

function Switching({ token, s }: { token: string; s: OnlineSalesSettings }) {
  const qc = useQueryClient()
  const [enabled, setEnabled] = useState(s.enabled)
  const [cutoff, setCutoff] = useState(String(s.cutoffMinutes))
  const save = useMutation({
    mutationFn: () => api.updateOnlineSales(token, { version: s.version, enabled, cutoffMinutes: Number(cutoff) }),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['online-sales'] }),
  })
  const verified = s.payoutAccount?.status === 'VERIFIED'
  const changed = enabled !== s.enabled || Number(cutoff) !== s.cutoffMinutes
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Text fw={700} mb="xs">Selling online</Text>
      <Text size="sm" c="dimmed" mb="md">Passengers pay with MTN MoMo, Airtel Money or Zamtel Money and get their ticket by SMS straight away. They pay your normal fares.</Text>
      <Stack gap="md">
        <Switch label="Sell our trips online" checked={enabled} disabled={!verified && !s.enabled}
          description={!verified && !s.enabled ? 'Available once your payout account is verified.' : undefined}
          onChange={(e) => setEnabled(e.currentTarget.checked)} />
        <Select label="Online sales close" allowDeselect={false} data={CUTOFFS} value={cutoff} onChange={(v) => setCutoff(v ?? '60')}
          description="After that, only your ticket offices sell, so the conductor's list is settled before boarding." />
        <Text size="sm">TransitHub's commission on online tickets: <b>{s.commissionRatePercent}%</b> of the fare, billed monthly. Counter sales carry no commission.</Text>
        {save.error && <ApiError error={save.error} />}
        <Button color="teal" radius="xl" w="fit-content" disabled={!changed} loading={save.isPending} onClick={() => save.mutate()}>Save</Button>
      </Stack>
    </Paper>
  )
}

/** TransitHub's Compliance Officers: verify that each payout account belongs to the company or a director. */
export function PayoutAccountsPage({ token }: { token: string }) {
  const { can } = useMe(token)
  const qc = useQueryClient()
  const waiting = useQuery({ queryKey: ['payout-accounts'], queryFn: () => api.payoutAccountsWaiting(token), enabled: can('payout.verify') })
  const [notes, setNotes] = useState<Record<string, string>>({})
  const [confirmed, setConfirmed] = useState<Record<string, string>>({})
  const decide = useMutation({
    mutationFn: ({ id, version, verify }: { id: string; version: number; verify: boolean }) =>
      api.decidePayoutAccount(token, id, version, verify, notes[id]?.trim() || null, verify ? confirmed[id]?.trim() || null : null),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['payout-accounts'] }),
  })
  if (!can('payout.verify')) return <Alert color="red">This page is for TransitHub's Compliance Officers.</Alert>
  return (
    <Stack gap="lg">
      <PageHeader icon={IconBuildingBank} section="Onboarding" title="Payout accounts"
        description="Before a company sells online, check that its payout account is in the company's name or a director's name, as on its approved application." />
      {waiting.error && <ApiError error={waiting.error} />}
      {decide.error && <ApiError error={decide.error} />}
      {waiting.data?.length === 0 && <Paper className="panel" radius="lg" p="xl"><Text c="dimmed">No payout accounts are waiting.</Text></Paper>}
      {waiting.data?.map((r) => (
        <Paper key={r.account.id} className="panel" radius="lg" p="lg">
          <SimpleGrid cols={{ base: 1, md: 2 }} spacing="lg">
            <div>
              <Text size="xs" c="dimmed" tt="uppercase" fw={700}>Account</Text>
              <Text fw={700}>{METHOD_LABEL[r.account.method]}{r.account.bankName ? ` · ${r.account.bankName}` : ''}</Text>
              <Text>{r.account.accountNumber}</Text>
              <Text size="sm">In the name of <b>{r.account.holderName}</b> ({r.account.holderKind === 'COMPANY' ? 'the company' : 'a director'})</Text>
            </div>
            <div>
              <Text size="xs" c="dimmed" tt="uppercase" fw={700}>Company record</Text>
              <Text fw={700}>{r.legalName} <Text span c="dimmed" size="sm">{r.companyCode}</Text></Text>
              {r.tradingName && <Text size="sm">Trading as {r.tradingName}</Text>}
              <Text size="sm" mt={4}>{r.people.length ? r.people.map((p) => `${p.fullName}${p.capacity ? ` (${p.capacity})` : ''}`).join(', ') : 'No directors on record'}</Text>
            </div>
          </SimpleGrid>
          <Alert mt="md" color="orange" variant="light" title="Phone the company before verifying">
            Call <b>{r.companyPhone ?? 'the company (no number on its application: ask our team to add one)'}</b>, the number from its approved
            application, and ask someone you can identify to confirm this account. Never use a number given in the request itself.
          </Alert>
          <TextInput mt="sm" label="Who confirmed it on the phone" placeholder="e.g. Mutale Phiri, director"
            value={confirmed[r.account.id] ?? ''} onChange={(e) => setConfirmed({ ...confirmed, [r.account.id]: e.currentTarget.value })} />
          <Textarea mt="md" label="Reason (needed to reject)" autosize minRows={1} value={notes[r.account.id] ?? ''}
            onChange={(e) => setNotes({ ...notes, [r.account.id]: e.currentTarget.value })} />
          <Group mt="sm">
            <Button color="teal" radius="xl" loading={decide.isPending} disabled={!confirmed[r.account.id]?.trim() || !r.companyPhone}
              onClick={() => decide.mutate({ id: r.account.id, version: r.account.version, verify: true })}>Verify</Button>
            <Button color="red" variant="light" radius="xl" disabled={!notes[r.account.id]?.trim()} loading={decide.isPending}
              onClick={() => decide.mutate({ id: r.account.id, version: r.account.version, verify: false })}>Reject</Button>
          </Group>
        </Paper>
      ))}
    </Stack>
  )
}

/** TransitHub's administrators: the commission each company pays on online tickets (default 5%). */
export function CommissionRatesPage({ token }: { token: string }) {
  const { can } = useMe(token)
  const qc = useQueryClient()
  const rates = useQuery({ queryKey: ['commission-rates'], queryFn: () => api.commissionRates(token), enabled: can('commission.manage') })
  const [edits, setEdits] = useState<Record<string, number | string>>({})
  const save = useMutation({
    mutationFn: ({ companyId, rate }: { companyId: string; rate: number }) => api.setCommissionRate(token, companyId, rate),
    onSuccess: (_, v) => { setEdits((e) => { const n = { ...e }; delete n[v.companyId]; return n }); qc.invalidateQueries({ queryKey: ['commission-rates'] }) },
  })
  if (!can('commission.manage')) return <Alert color="red">This page is for TransitHub's administrators.</Alert>
  return (
    <Stack gap="lg">
      <PageHeader icon={IconPercentage} section="Platform" title="Commission rates"
        description="TransitHub's commission on each company's online tickets. The passenger always pays the normal fare." />
      {rates.error && <ApiError error={rates.error} />}
      {save.error && <ApiError error={save.error} />}
      <Paper className="panel" radius="lg" p="lg">
        <Table.ScrollContainer minWidth={560}>
          <Table verticalSpacing={6}>
            <Table.Thead><Table.Tr><Table.Th>Company</Table.Th><Table.Th>Online</Table.Th><Table.Th>Commission (%)</Table.Th><Table.Th /></Table.Tr></Table.Thead>
            <Table.Tbody>
              {rates.data?.map((r) => {
                const value = edits[r.companyId] ?? r.ratePercent
                return (
                  <Table.Tr key={r.companyId}>
                    <Table.Td><Text fw={600}>{r.legalName}</Text><Text size="xs" c="dimmed">{r.companyCode}</Text></Table.Td>
                    <Table.Td>{r.listed ? <Badge color="teal" variant="light">Selling online</Badge> : <Badge color="gray" variant="light">Not yet</Badge>}</Table.Td>
                    <Table.Td><NumberInput w={110} min={0} max={30} step={0.5} decimalScale={2} value={value}
                      onChange={(v) => setEdits({ ...edits, [r.companyId]: v })} rightSection={r.defaultRate && edits[r.companyId] === undefined ? <Text size="xs" c="dimmed" pr={6}>default</Text> : null} rightSectionWidth={56} /></Table.Td>
                    <Table.Td><Button size="xs" radius="xl" color="teal" disabled={edits[r.companyId] === undefined || edits[r.companyId] === ''}
                      loading={save.isPending && save.variables?.companyId === r.companyId}
                      onClick={() => save.mutate({ companyId: r.companyId, rate: Number(value) })}>Save</Button></Table.Td>
                  </Table.Tr>
                )
              })}
            </Table.Tbody>
          </Table>
        </Table.ScrollContainer>
      </Paper>
      <Statements token={token} />
    </Stack>
  )
}

/** What each company owes TransitHub for a month (R3-7): the same figures the company sees. */
function Statements({ token }: { token: string }) {
  const [month, setMonth] = useState(() => new Intl.DateTimeFormat('en-CA', { timeZone: 'Africa/Lusaka' }).format(new Date()).slice(0, 7))
  const rows = useQuery({ queryKey: ['commission-statements', month], queryFn: () => api.commissionStatements(token, month) })
  const total = (rows.data ?? []).reduce((sum, r) => sum + r.totals.netDue, 0)
  return (
    <Paper className="panel" radius="lg" p="lg">
      <Group justify="space-between" mb="sm" wrap="wrap">
        <div><Text fw={700}>Monthly statements</Text>
          <Text size="sm" c="dimmed">Commission on online tickets, less reversals for refunds paid. Companies are invoiced for the net amount.</Text></div>
        <TextInput type="month" value={month} onChange={(e) => e.currentTarget.value && setMonth(e.currentTarget.value)} />
      </Group>
      {rows.error && <ApiError error={rows.error} />}
      <Table.ScrollContainer minWidth={640}>
        <Table verticalSpacing={6}>
          <Table.Thead><Table.Tr><Table.Th>Company</Table.Th><Table.Th>Online tickets</Table.Th><Table.Th>Takings</Table.Th>
            <Table.Th>Commission</Table.Th><Table.Th>Reversed</Table.Th><Table.Th>Due</Table.Th></Table.Tr></Table.Thead>
          <Table.Tbody>
            {rows.data?.map((r) => (
              <Table.Tr key={r.companyId}>
                <Table.Td><Text fw={600}>{r.companyName}</Text><Text size="xs" c="dimmed">{r.companyCode}</Text></Table.Td>
                <Table.Td>{r.totals.onlineTickets}</Table.Td><Table.Td>{kwacha(r.totals.onlineTakings)}</Table.Td>
                <Table.Td>{kwacha(r.totals.commission)}</Table.Td><Table.Td>{kwacha(r.totals.reversed)}</Table.Td>
                <Table.Td><Text fw={700}>{kwacha(r.totals.netDue)}</Text></Table.Td>
              </Table.Tr>
            ))}
            {rows.data?.length === 0 && <Table.Tr><Table.Td colSpan={6}><Text c="dimmed" size="sm">No online sales this month.</Text></Table.Td></Table.Tr>}
          </Table.Tbody>
        </Table>
      </Table.ScrollContainer>
      {!!rows.data?.length && <Text mt="sm" fw={700}>Total due to TransitHub: {kwacha(total)}</Text>}
    </Paper>
  )
}
