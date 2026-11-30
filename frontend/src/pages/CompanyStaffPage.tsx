import { useState } from 'react'
import {
  Alert, Anchor, Badge, Button, Checkbox, Group, Loader, Modal, Paper, Select, SimpleGrid, Stack, Table, Text, TextInput,
  Textarea, Title,
} from '@mantine/core'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api } from '../api/client'
import type { CompanyStaffMember } from '../api/types'
import { ApiError, formatDate, roleNames, useMe } from '../components/common'

/**
 * A bus company's own staff (Release 2 §5.1): the Company Administrator adds people,
 * gives and removes roles, and removes people from the company. Nobody changes their
 * own access, and the company always keeps at least one administrator.
 */

export const companyRoles: { code: string; text: string }[] = [
  { code: 'TICKET_AGENT', text: 'Sells tickets at the counter, prints them, and cancels tickets for passengers.' },
  { code: 'TICKET_SUPERVISOR', text: 'Approves refunds and checks each agent’s cash at the end of the shift.' },
  { code: 'CONDUCTOR', text: 'Checks passengers onto the bus and prints the passenger list.' },
  { code: 'OPERATIONS_MANAGER', text: 'Sets up stops, routes, buses, ticket offices, fares and the timetable.' },
  { code: 'COMPANY_ADMINISTRATOR', text: 'Manages the company’s staff, and everything an Operations Manager does.' },
]

type Dialog =
  | { kind: 'add' }
  | { kind: 'grant'; member: CompanyStaffMember }
  | { kind: 'revoke'; member: CompanyStaffMember; role: string }
  | { kind: 'remove'; member: CompanyStaffMember }

export function CompanyStaffPage({ token }: { token: string }) {
  const { me, can } = useMe(token)
  const staff = useQuery({ queryKey: ['company-staff'], queryFn: () => api.companyStaff(token), enabled: can('company-user.manage') })
  const [dialog, setDialog] = useState<Dialog | null>(null)
  const [notice, setNotice] = useState<string | null>(null)
  const queryClient = useQueryClient()
  const resend = useMutation({
    mutationFn: (m: CompanyStaffMember) => api.resendCompanyStaffSetup(token, m.id),
    onSuccess: (_, m) => setNotice(`A new set-up email was sent to ${m.email ?? m.displayName}.`),
  })
  const close = (message?: string) => {
    setDialog(null)
    if (message) setNotice(message)
    queryClient.invalidateQueries({ queryKey: ['company-staff'] })
  }

  if (me && !can('company-user.manage')) {
    return <Alert color="red" title="Administrators only">Only your Company Administrator manages staff.</Alert>
  }

  const list = staff.data ?? []
  const current = list.filter((m) => m.roles.length > 0)
  const former = list.filter((m) => m.roles.length === 0)

  return (
    <Stack gap="lg">
      <Group justify="space-between" align="flex-end">
        <div>
          <div className="eyebrow">Company / staff</div>
          <Title order={1} className="page-title">Your staff</Title>
          <Text c="dimmed" mt={6} maw={680}>
            Everyone who works for your company on TransitHub and what they may do. New staff receive an email to choose a
            password and set up an authenticator app. Changes take effect immediately.
          </Text>
        </div>
        <Button color="teal" radius="xl" onClick={() => setDialog({ kind: 'add' })}>Add staff member <span className="button-arrow">+</span></Button>
      </Group>

      {notice && <Alert color="teal" withCloseButton onClose={() => setNotice(null)}>{notice}</Alert>}
      {resend.error && <ApiError error={resend.error} />}

      <Paper className="panel queue-panel" radius="lg">
        <Group justify="space-between" className="queue-padding">
          <Text size="sm" c="dimmed">{staff.isPending ? 'Loading staff…' : `${current.length} working · ${former.length} former`}</Text>
        </Group>
        {staff.error ? <div className="queue-padding"><ApiError error={staff.error} /></div> : staff.isPending
          ? <Group justify="center" py="xl"><Loader color="teal" /></Group> : (
          <Table.ScrollContainer minWidth={760}>
            <Table verticalSpacing="sm" highlightOnHover>
              <Table.Thead>
                <Table.Tr><Table.Th>Person</Table.Th><Table.Th>Roles</Table.Th><Table.Th /></Table.Tr>
              </Table.Thead>
              <Table.Tbody>
                {[...current, ...former].map((m) => {
                  const self = m.id === me?.userId
                  const isFormer = m.roles.length === 0
                  return (
                    <Table.Tr key={m.id} className={isFormer ? 'staff-disabled' : undefined}>
                      <Table.Td>
                        <Text fw={600} size="sm">{m.displayName}{self && <Badge ml={6} size="xs" variant="light">You</Badge>}</Text>
                        <Text size="xs" c="dimmed">{m.email ?? '—'}{m.since ? ` · since ${formatDate(m.since)}` : ''}</Text>
                      </Table.Td>
                      <Table.Td>
                        <Group gap={6}>
                          {isFormer && <Text size="xs" c="dimmed">No longer works here</Text>}
                          {m.roles.map((r) => (
                            <Badge key={r} variant="light" color="teal" radius="xl"
                              rightSection={!self ? (
                                <Anchor component="button" size="xs" c="dimmed" aria-label={`Remove ${roleNames[r] ?? r}`}
                                  onClick={() => setDialog({ kind: 'revoke', member: m, role: r })}>✕</Anchor>
                              ) : null}>
                              {roleNames[r] ?? r}
                            </Badge>
                          ))}
                        </Group>
                      </Table.Td>
                      <Table.Td ta="right">
                        {!self && (
                          <Group gap="xs" justify="flex-end" wrap="nowrap">
                            <Button size="xs" variant="light" color="teal" onClick={() => setDialog({ kind: 'grant', member: m })}>
                              {isFormer ? 'Give a role' : 'Add role'}
                            </Button>
                            {!isFormer && <Anchor component="button" size="xs" onClick={() => resend.mutate(m)}>Resend set-up email</Anchor>}
                            {!isFormer && <Anchor component="button" size="xs" c="var(--th-danger-text)"
                              onClick={() => setDialog({ kind: 'remove', member: m })}>Remove from company</Anchor>}
                          </Group>
                        )}
                      </Table.Td>
                    </Table.Tr>
                  )
                })}
              </Table.Tbody>
            </Table>
          </Table.ScrollContainer>
        )}
      </Paper>

      {dialog?.kind === 'add' && <AddDialog token={token} onClose={close} />}
      {dialog?.kind === 'grant' && <GrantDialog token={token} member={dialog.member} onClose={close} />}
      {(dialog?.kind === 'revoke' || dialog?.kind === 'remove') && <ReasonDialog token={token} dialog={dialog} onClose={close} />}
    </Stack>
  )
}

function AddDialog({ token, onClose }: { token: string; onClose: (message?: string) => void }) {
  const [form, setForm] = useState({ email: '', firstName: '', lastName: '' })
  const [roles, setRoles] = useState<string[]>([])
  const emailOk = /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(form.email.trim())
  const add = useMutation({
    mutationFn: () => api.addCompanyStaff(token, { ...form, email: form.email.trim(), roles }),
    onSuccess: (result) => onClose(result.reusedExistingAccount
      ? `${form.firstName} already had a TransitHub account; it now has the new roles.`
      : `${form.firstName} was added. A set-up email is on its way to ${form.email.trim()}.`),
  })
  return (
    <Modal opened onClose={() => onClose()} title={<Text fw={700}>Add a staff member</Text>} radius="lg" size="lg" centered>
      <Stack gap="sm">
        <SimpleGrid cols={{ base: 1, sm: 2 }} spacing="sm">
          <TextInput label="First name" required value={form.firstName} onChange={(e) => setForm({ ...form, firstName: e.currentTarget.value })} data-autofocus />
          <TextInput label="Last name" required value={form.lastName} onChange={(e) => setForm({ ...form, lastName: e.currentTarget.value })} />
        </SimpleGrid>
        <TextInput label="Email" type="email" required value={form.email} placeholder="name@yourcompany.co.zm"
          error={form.email && !emailOk ? 'Enter a valid email address' : null}
          onChange={(e) => setForm({ ...form, email: e.currentTarget.value })}
          description="If this person already has a TransitHub account with this email, it is reused." />
        <Text fw={600} size="sm" mt="xs">Roles</Text>
        {companyRoles.map((r) => (
          <Checkbox key={r.code} checked={roles.includes(r.code)} label={roleNames[r.code] ?? r.code} description={r.text}
            onChange={(e) => setRoles(e.currentTarget.checked ? [...roles, r.code] : roles.filter((x) => x !== r.code))} />
        ))}
        {add.error && <ApiError error={add.error} />}
        <Group justify="flex-end" mt="sm">
          <Button variant="default" radius="xl" onClick={() => onClose()}>Cancel</Button>
          <Button color="teal" radius="xl" loading={add.isPending} onClick={() => add.mutate()}
            disabled={!form.firstName.trim() || !form.lastName.trim() || !emailOk || roles.length === 0}>Add and send set-up email</Button>
        </Group>
      </Stack>
    </Modal>
  )
}

function GrantDialog({ token, member, onClose }: { token: string; member: CompanyStaffMember; onClose: (message?: string) => void }) {
  const held = new Set(member.roles)
  const options = companyRoles.filter((r) => !held.has(r.code))
  const [role, setRole] = useState<string | null>(options[0]?.code ?? null)
  const grant = useMutation({
    mutationFn: () => api.grantCompanyStaffRole(token, member.id, role!),
    onSuccess: () => onClose(`${member.displayName} is now also ${roleNames[role!] ?? role}.`),
  })
  return (
    <Modal opened onClose={() => onClose()} title={<Text fw={700}>Add a role for {member.displayName}</Text>} radius="lg" centered>
      {options.length === 0 ? <Text size="sm" c="dimmed">{member.displayName} already holds every role.</Text> : (
        <Stack gap="sm">
          <Select data={options.map((r) => ({ value: r.code, label: roleNames[r.code] ?? r.code }))} value={role}
            onChange={setRole} allowDeselect={false} label="Role" />
          <Text size="sm" c="dimmed">{options.find((r) => r.code === role)?.text}</Text>
          <Text size="xs" c="dimmed">A person may hold several roles, but nobody approves their own refund or checks their own cash.</Text>
          {grant.error && <ApiError error={grant.error} />}
          <Group justify="flex-end"><Button color="teal" radius="xl" loading={grant.isPending} onClick={() => grant.mutate()}>Add role</Button></Group>
        </Stack>
      )}
    </Modal>
  )
}

function ReasonDialog({ token, dialog, onClose }: {
  token: string
  dialog: { kind: 'revoke'; member: CompanyStaffMember; role: string } | { kind: 'remove'; member: CompanyStaffMember }
  onClose: (message?: string) => void
}) {
  const [reason, setReason] = useState('')
  const { member } = dialog
  const run = useMutation({
    mutationFn: () => dialog.kind === 'revoke'
      ? api.revokeCompanyStaffRole(token, member.id, dialog.role, reason.trim())
      : api.removeCompanyStaff(token, member.id, reason.trim()),
    onSuccess: () => onClose(dialog.kind === 'revoke'
      ? `${roleNames[dialog.role] ?? dialog.role} was removed from ${member.displayName}.`
      : `${member.displayName} no longer has access to your company.`),
  })
  const copy = dialog.kind === 'revoke'
    ? { title: `Remove ${roleNames[dialog.role] ?? dialog.role} from ${member.displayName}?`, text: 'It stops working on their next action.', button: 'Remove role' }
    : { title: `Remove ${member.displayName} from your company?`, text: 'All their roles in your company end now. Their past sales and actions stay on record.', button: 'Remove from company' }
  return (
    <Modal opened onClose={() => onClose()} title={<Text fw={700}>{copy.title}</Text>} radius="lg" centered>
      <Text size="sm" c="dimmed">{copy.text}</Text>
      <Textarea mt="md" label="Reason" required placeholder="Kept in your company’s history" value={reason}
        onChange={(e) => setReason(e.currentTarget.value)} autosize minRows={2} maxLength={2000} />
      {run.error && <ApiError error={run.error} />}
      <Group justify="flex-end" mt="md">
        <Button variant="default" radius="xl" onClick={() => onClose()}>Cancel</Button>
        <Button color="red" radius="xl" disabled={!reason.trim()} loading={run.isPending} onClick={() => run.mutate()}>{copy.button}</Button>
      </Group>
    </Modal>
  )
}
