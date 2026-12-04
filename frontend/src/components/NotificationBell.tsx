import { ActionIcon, Anchor, Divider, Group, Indicator, Popover, Stack, Text } from '@mantine/core'
import { useQuery } from '@tanstack/react-query'
import { Link } from 'react-router'
import { IconBell, IconChevronRight } from '@tabler/icons-react'
import { LIVE } from '../lib/live'
import { api } from '../api/client'
import { useState } from 'react'
import { useMe } from './common'
import { NotificationRow, useNotificationActions } from './NotificationList'

/**
 * The bell in the workspace header: what is waiting for you (refunds to approve, cash-ups to
 * check, …) and the latest activity. The red dot counts only things that need you.
 */
export function NotificationBell({ token }: { token: string }) {
  const { me, can } = useMe(token)
  const staff = !!me && me.roles.length > 0
  const company = can('network.view')
  // The activity feed is the audit trail: TransitHub's auditors and a company's managers only.
  const activity = can('audit.view') || can('sales.view')
  const feed = useQuery({ queryKey: ['activity', 8], queryFn: () => api.activity(token, 8), enabled: activity, refetchInterval: 30_000 })
  const overview = useQuery({ queryKey: ['overview'], queryFn: () => api.overview(token), enabled: company, ...LIVE })
  const { readAll } = useNotificationActions(token)
  const [opened, setOpened] = useState(false)
  if (!staff) return null
  const o = overview.data
  const unread = feed.data?.unread ?? 0
  const tasks = o ? [
    { show: can('refund.approve') && o.refundsToApprove > 0, to: '/supervisor', text: `${o.refundsToApprove} refund${o.refundsToApprove > 1 ? 's' : ''} to approve` },
    { show: can('shift.confirm') && o.cashUpsToCheck > 0, to: '/supervisor', text: `${o.cashUpsToCheck} cash-up${o.cashUpsToCheck > 1 ? 's' : ''} to check` },
    { show: can('ticket.sell') && o.refundsToPay > 0, to: '/counter', text: `${o.refundsToPay} approved refund${o.refundsToPay > 1 ? 's' : ''} to pay` },
    { show: can('ticket.cancel') && o.passengersToResolve > 0, to: '/counter', text: `${o.passengersToResolve} passenger${o.passengersToResolve > 1 ? 's' : ''} of cancelled trips` },
    { show: can('shift.confirm') && o.shiftsOverdue > 0, to: '/supervisor', text: `${o.shiftsOverdue} shift${o.shiftsOverdue > 1 ? 's' : ''} open more than 12 hours` },
    { show: can('trip.manage') && o.departuresNotRecorded > 0, to: '/trips', text: `${o.departuresNotRecorded} departure${o.departuresNotRecorded > 1 ? 's' : ''} not recorded by the conductor` },
  ].filter((t) => t.show) : []
  return (
    <Popover width={380} position="bottom-end" shadow="md" radius="md" opened={opened} onChange={setOpened}>
      <Popover.Target>
        <Indicator disabled={tasks.length + unread === 0} label={tasks.length + unread} size={16} color="red" offset={4}>
          <ActionIcon variant="subtle" color="gray" size="lg" radius="xl" aria-label="Notifications" onClick={() => setOpened((o) => !o)}>
            <IconBell size={20} stroke={1.7} /></ActionIcon>
        </Indicator>
      </Popover.Target>
      <Popover.Dropdown p={0}>
        <Group justify="space-between" px="md" py="sm"><Text fw={700}>Notifications</Text>
          <Group gap="sm">
            {activity && unread > 0 && <Anchor component="button" size="xs" onClick={() => readAll.mutate()}>Mark all read</Anchor>}
            {activity && <Anchor component={Link} to="/notifications" size="xs" onClick={() => setOpened(false)}>See all</Anchor>}
          </Group></Group>
        <Divider />
        {tasks.length > 0 && (
          <Stack gap={4} p="sm">
            <Text size="xs" fw={700} c="dimmed" tt="uppercase">Waiting for you</Text>
            {tasks.map((t) => (
              <Anchor key={t.text} component={Link} to={t.to} className="task-row" underline="never" onClick={() => setOpened(false)}>
                <Text size="sm" fw={600} style={{ flex: 1 }}>{t.text}</Text><IconChevronRight size={14} />
              </Anchor>
            ))}
          </Stack>
        )}
        {!activity && tasks.length === 0 && <Text size="sm" c="dimmed" p="md">Nothing waiting for you.</Text>}
        {activity && <Stack gap={0} p="sm" className="bell-list">
          <Text size="xs" fw={700} c="dimmed" tt="uppercase" mb={4}>Latest activity</Text>
          {feed.data?.events.slice(0, 8).map((e) => <NotificationRow key={e.id} token={token} event={e} compact onOpened={() => setOpened(false)} />)}
          {feed.data?.events.length === 0 && <Text size="sm" c="dimmed">Nothing yet.</Text>}
        </Stack>}
      </Popover.Dropdown>
    </Popover>
  )
}
