import type { ReactNode } from 'react'
import { Alert, Anchor, Group, Text, ThemeIcon, Title } from '@mantine/core'
import { Link } from 'react-router'
import type { Icon } from '@tabler/icons-react'

/** The same header on every workspace page: icon, section, title, one line of purpose, actions. */
export function PageHeader({ icon: IconComponent, section, title, description, actions }: {
  icon: Icon; section: string; title: string; description?: ReactNode; actions?: ReactNode
}) {
  return (
    <Group justify="space-between" align="flex-end" wrap="wrap" gap="md" className="page-header no-print">
      <Group gap="md" align="center" wrap="nowrap">
        <ThemeIcon size={40} radius="md" variant="light" color="teal" className="page-header-icon">
          <IconComponent size={22} stroke={1.6} />
        </ThemeIcon>
        <div>
          <Text className="page-header-section">{section}</Text>
          <Title order={1} fz={26} lh={1.2} className="page-header-title">{title}</Title>
          {description && <Text c="dimmed" size="sm" mt={4} maw={720}>{description}</Text>}
        </div>
      </Group>
      {actions && <Group gap="sm">{actions}</Group>}
    </Group>
  )
}

/** A number that matters today, with its label and an optional hint. */
export function StatTile({ label, value, hint, icon: IconComponent, tone = 'teal' }: {
  label: string; value: ReactNode; hint?: ReactNode; icon: Icon; tone?: 'teal' | 'amber' | 'sky' | 'navy' | 'red'
}) {
  return (
    <div className={`stat-tile stat-${tone}`}>
      <Group justify="space-between" align="flex-start" wrap="nowrap">
        <Text size="xs" fw={600} c="dimmed" tt="uppercase" lts={0.6}>{label}</Text>
        <span className="stat-icon"><IconComponent size={18} stroke={1.8} /></span>
      </Group>
      <Text className="stat-value">{value}</Text>
      {hint && <Text size="xs" c="dimmed" mt={2}>{hint}</Text>}
    </div>
  )
}

/** How full a bus is, as a slim bar. */
export function LoadBar({ sold, seats }: { sold: number; seats: number }) {
  const pct = seats ? Math.min(100, Math.round((sold / seats) * 100)) : 0
  return (
    <div className="load" title={`${sold} of ${seats} seats sold`}>
      <div className={`load-fill${pct >= 90 ? ' load-full' : pct >= 60 ? ' load-busy' : ''}`} style={{ width: `${pct}%` }} />
    </div>
  )
}

/** Shown instead of an empty dropdown: says what is missing and where to add it. */
export function MissingSetup({ what, to, where }: { what: string; to: string; where: string }) {
  return (
    <Alert color="amber" variant="light" radius="md" mb="sm">
      {what} <Anchor component={Link} to={to} fw={600}>Add them in {where}</Anchor>.
    </Alert>
  )
}
