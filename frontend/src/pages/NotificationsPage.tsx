import { useState } from 'react'
import { Alert, Anchor, Badge, Button, Group, Paper, SegmentedControl, Stack, Table, Tabs, Text } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { IconBell, IconChecks, IconMail, IconMessage, IconSettings } from '@tabler/icons-react'
import { api } from '../api/client'
import { ApiError, useMe } from '../components/common'
import { NotificationRow, useNotificationActions } from '../components/NotificationList'
import { PageHeader } from '../components/PageHeader'
import { ago, messageLabel } from '../lib/activity'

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
  const { readAll } = useNotificationActions(token)
  const [show, setShow] = useState<'all' | 'unread'>('all')
  const events = (feed.data?.events ?? []).filter((e) => show === 'all' || !e.read)
  if (!allowed) return <Alert color="red" title="Managers only">The activity record is for managers, supervisors and TransitHub's auditors.</Alert>
  return (
    <Stack gap="lg">
      <PageHeader icon={IconBell} section="Workspace" title="Notifications"
        description="What has happened, who did it and when, and every message sent to passengers and staff." />
      {feed.error && <ApiError error={feed.error} />}
      <Tabs defaultValue="activity" radius="md" keepMounted={false}>
        <Tabs.List mb="md">
          <Tabs.Tab value="activity" leftSection={<IconBell size={16} />}>
            Activity {!!feed.data?.unread && <Badge size="xs" color="red" ml={4}>{feed.data.unread}</Badge>}
          </Tabs.Tab>
          <Tabs.Tab value="messages" leftSection={<IconMessage size={16} />}>
            Messages sent {feed.data && <Badge size="xs" variant="light" ml={4}>{feed.data.messages.length}</Badge>}
          </Tabs.Tab>
        </Tabs.List>
        <Tabs.Panel value="activity">
          <Paper className="panel" radius="lg" p="lg">
            <Group justify="space-between" mb="sm" wrap="wrap">
              <SegmentedControl size="xs" value={show} onChange={(v) => setShow(v as 'all' | 'unread')}
                data={[{ value: 'all', label: 'All' }, { value: 'unread', label: `Unread${feed.data?.unread ? ` (${feed.data.unread})` : ''}` }]} />
              <Group gap="xs">
                <Button size="xs" variant="light" color="teal" radius="xl" leftSection={<IconChecks size={14} />}
                  disabled={!feed.data?.unread} loading={readAll.isPending} onClick={() => readAll.mutate()}>Mark all as read</Button>
                <Anchor component={Link} to="/settings" size="xs"><IconSettings size={12} /> Choose what you see</Anchor>
              </Group>
            </Group>
            <Text size="xs" c="dimmed" mb="xs">What others did; your own actions are in the audit trail. Click a notification to open it. Deleting removes it from your list only.</Text>
            <Stack gap={0}>
              {events.map((e) => <NotificationRow key={e.id} token={token} event={e} />)}
              {feed.data && events.length === 0 && <Text size="sm" c="dimmed">{show === 'unread' ? "You're all caught up." : 'Nothing has happened yet.'}</Text>}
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
