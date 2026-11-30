import { Alert, Badge, Group, Paper, Stack, Table, Tabs, Text } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { IconBell, IconMail, IconMessage } from '@tabler/icons-react'
import { api } from '../api/client'
import { ApiError, useMe } from '../components/common'
import { PageHeader } from '../components/PageHeader'
import { ago, messageLabel, sentence } from '../lib/activity'

/**
 * The notifications centre: everything that happened in the company (or on the platform,
 * for TransitHub staff) in plain words, and every SMS and email sent, with delivery status.
 */
const statusBadge: Record<string, { label: string; color: string }> = {
  SENT: { label: 'Delivered to provider', color: 'green' },
  QUEUED: { label: 'Waiting to send', color: 'blue' },
  RETRYING: { label: 'Retrying', color: 'orange' },
}

export function NotificationsPage({ token }: { token: string }) {
  const { can } = useMe(token)
  const allowed = can('audit.view') || can('sales.view')
  const feed = useQuery({ queryKey: ['activity', 200], queryFn: () => api.activity(token, 200), enabled: allowed, refetchInterval: 30_000 })
  if (!allowed) return <Alert color="red" title="Managers only">The activity record is for managers, supervisors and TransitHub's auditors.</Alert>
  return (
    <Stack gap="lg">
      <PageHeader icon={IconBell} section="Workspace" title="Notifications"
        description="What has happened, who did it and when, and every message sent to passengers and staff." />
      {feed.error && <ApiError error={feed.error} />}
      <Tabs defaultValue="activity" radius="md" keepMounted={false}>
        <Tabs.List mb="md">
          <Tabs.Tab value="activity" leftSection={<IconBell size={16} />}>Activity</Tabs.Tab>
          <Tabs.Tab value="messages" leftSection={<IconMessage size={16} />}>
            Messages sent {feed.data && <Badge size="xs" variant="light" ml={4}>{feed.data.messages.length}</Badge>}
          </Tabs.Tab>
        </Tabs.List>
        <Tabs.Panel value="activity">
          <Paper className="panel" radius="lg" p="lg">
            <Stack gap={0}>
              {feed.data?.events.map((e) => {
                const s = sentence(e)
                return (
                  <Group key={e.id} className="feed-row" wrap="nowrap" align="flex-start">
                    <span className={`feed-dot feed-${s.tone}`} />
                    <Text size="sm" style={{ flex: 1 }}>{s.text}</Text>
                    <Text size="xs" c="dimmed" style={{ whiteSpace: 'nowrap' }} title={new Date(e.at).toLocaleString('en-GB', { timeZone: 'Africa/Lusaka' })}>{ago(e.at)}</Text>
                  </Group>
                )
              })}
              {feed.data?.events.length === 0 && <Text size="sm" c="dimmed">Nothing has happened yet.</Text>}
            </Stack>
          </Paper>
        </Tabs.Panel>
        <Tabs.Panel value="messages">
          <Paper className="panel" radius="lg" p="lg">
            <Text size="sm" c="dimmed" mb="sm">
              Emails are delivered now. SMS messages are prepared and logged; they go out to phones once an SMS provider cleared
              for Zambia is connected.
            </Text>
            <Table.ScrollContainer minWidth={720}>
              <Table verticalSpacing="xs">
                <Table.Thead><Table.Tr><Table.Th>When</Table.Th><Table.Th>To</Table.Th><Table.Th>Message</Table.Th><Table.Th>By</Table.Th><Table.Th>Status</Table.Th></Table.Tr></Table.Thead>
                <Table.Tbody>
                  {feed.data?.messages.map((m) => (
                    <Table.Tr key={m.id}>
                      <Table.Td><Text size="sm">{ago(m.createdAt)}</Text></Table.Td>
                      <Table.Td><Text size="sm" fw={600}>{m.recipient}</Text></Table.Td>
                      <Table.Td><Text size="sm">{messageLabel[m.template] ?? m.template}</Text></Table.Td>
                      <Table.Td>{m.channel === 'SMS' ? <Badge variant="outline" leftSection={<IconMessage size={12} />}>SMS</Badge>
                        : <Badge variant="outline" color="sky" leftSection={<IconMail size={12} />}>Email</Badge>}</Table.Td>
                      <Table.Td><Badge variant="light" color={statusBadge[m.status]?.color}>{statusBadge[m.status]?.label ?? m.status}</Badge>
                        {m.error && <Text size="xs" c="dimmed" truncate maw={220}>{m.error}</Text>}</Table.Td>
                    </Table.Tr>
                  ))}
                </Table.Tbody>
              </Table>
            </Table.ScrollContainer>
            {feed.data?.messages.length === 0 && <Text size="sm" c="dimmed">No messages yet.</Text>}
          </Paper>
        </Tabs.Panel>
      </Tabs>
    </Stack>
  )
}
