import { ActionIcon, Group, Text, Tooltip, UnstyledButton } from '@mantine/core'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { useNavigate } from 'react-router'
import { IconCheck, IconChevronRight, IconTrash } from '@tabler/icons-react'
import { api } from '../api/client'
import type { ActivityFeed } from '../api/types'
import { ago, linkFor, sentence } from '../lib/activity'
import { useMe } from './common'

type FeedEvent = ActivityFeed['events'][number]

/**
 * Reading, opening and deleting notifications (WS-1). Every change refreshes the list and
 * the bell. Deleting removes a notification from this person's list only.
 */
export function useNotificationActions(token: string) {
  const qc = useQueryClient()
  const refresh = () => qc.invalidateQueries({ queryKey: ['activity'] })
  const read = useMutation({ mutationFn: (id: string) => api.markActivityRead(token, id), onSuccess: refresh })
  const readAll = useMutation({ mutationFn: () => api.markAllActivityRead(token), onSuccess: refresh })
  const dismiss = useMutation({ mutationFn: (id: string) => api.dismissActivity(token, id), onSuccess: refresh })
  return { read, readAll, dismiss }
}

/** One notification: unread ones stand out; clicking opens the page it is about and marks it read. */
export function NotificationRow({ token, event, compact = false, onOpened }: {
  token: string; event: FeedEvent; compact?: boolean; onOpened?: () => void
}) {
  const navigate = useNavigate()
  const { can } = useMe(token)
  const { read, dismiss } = useNotificationActions(token)
  const s = sentence(event)
  const link = linkFor(event, can('audit.view'))
  const open = () => {
    if (!event.read) read.mutate(event.id)
    if (link) {
      navigate(link)
      onOpened?.()
    }
  }
  return (
    <Group className={`notification-row${event.read ? '' : ' notification-unread'}`} wrap="nowrap" align="flex-start" gap="sm">
      <span className={`feed-dot feed-${s.tone}`} aria-hidden />
      <UnstyledButton onClick={open} style={{ flex: 1, minWidth: 0 }} aria-label={link ? `${s.text}. Open` : s.text}>
        <Text size={compact ? 'xs' : 'sm'} fw={event.read ? 400 : 700} lineClamp={compact ? 2 : undefined}>{s.text}</Text>
        <Text size="xs" c="dimmed" title={new Date(event.at).toLocaleString('en-GB', { timeZone: 'Africa/Lusaka' })}>
          {ago(event.at)}{link ? ' · Open' : ''}{link && <IconChevronRight size={10} style={{ verticalAlign: 'middle' }} />}
        </Text>
      </UnstyledButton>
      <Group gap={2} wrap="nowrap">
        {!event.read && (
          <Tooltip label="Mark as read" withArrow>
            <ActionIcon variant="subtle" color="gray" size="sm" aria-label="Mark as read" onClick={() => read.mutate(event.id)}>
              <IconCheck size={14} />
            </ActionIcon>
          </Tooltip>
        )}
        <Tooltip label="Delete from my list" withArrow>
          <ActionIcon variant="subtle" color="gray" size="sm" aria-label="Delete from my list" onClick={() => dismiss.mutate(event.id)}>
            <IconTrash size={14} />
          </ActionIcon>
        </Tooltip>
      </Group>
    </Group>
  )
}
