import type { ReactNode } from 'react'

/**
 * The workspace's building blocks (look v2): a flat bordered panel with a title row, a strip
 * of key figures, status pills and slim meters. Colours carry meaning: ok (teal), info (sky),
 * warn (amber: needs action) and bad (red: a real problem).
 */
export function Panel({ title, sub, action, foot, children, className = '', bodyless = false, id }: {
  title?: ReactNode; sub?: ReactNode; action?: ReactNode; foot?: ReactNode; children?: ReactNode; className?: string
  /** Children go straight in, edge to edge (tables, lists). */
  bodyless?: boolean; id?: string
}) {
  const headingId = id ? `${id}-title` : undefined
  return (
    <section className={`ws-panel ${className}`} aria-labelledby={headingId}>
      {(title || action) && (
        <div className="ws-panel-head">
          <div style={{ marginRight: 'auto', minWidth: 0 }}>
            {title && <h2 className="ws-panel-title" id={headingId}>{title}</h2>}
            {sub && <div className="ws-panel-sub">{sub}</div>}
          </div>
          {action}
        </div>
      )}
      {bodyless ? children : <div className="ws-panel-body">{children}</div>}
      {foot && <div className="ws-panel-foot">{foot}</div>}
    </section>
  )
}

export type Delta = { text: string; dir: 'up' | 'down' | 'flat' }

/** One key figure: label, value, change and a hint line. */
export function Kpi({ label, value, delta, hint, warn = false }: {
  label: string; value: ReactNode; delta?: Delta | null; hint?: ReactNode; warn?: boolean
}) {
  return (
    <div className={`kpi${warn ? ' kpi-warn' : ''}`}>
      <div className="kpi-label">{label}</div>
      <div className="kpi-value">
        <span>{value}</span>
        {delta && <span className={`kpi-delta ${delta.dir}`}>{delta.text}</span>}
      </div>
      {hint != null && <div className="kpi-hint">{hint}</div>}
    </div>
  )
}

export function KpiStrip({ children, label = 'Key figures' }: { children: ReactNode; label?: string }) {
  return <section className="kpi-strip" aria-label={label}>{children}</section>
}

/** Change from one number to another, as "▲ 6%" (or "▲ 3" when the base is too small for a percentage). */
export function change(now: number, before: number, unit: '%' | 'count' = '%'): Delta | null {
  if (now === before) return { text: 'same as this time yesterday', dir: 'flat' }
  const dir = now > before ? 'up' : 'down'
  const arrow = dir === 'up' ? '▲' : '▼'
  if (unit === 'count' || before === 0) return { text: `${arrow} ${Math.abs(now - before)}`, dir }
  return { text: `${arrow} ${Math.round((Math.abs(now - before) / before) * 100)}%`, dir }
}

export type Tone = 'ok' | 'info' | 'warn' | 'bad' | 'muted'

export function Pill({ tone, children }: { tone: Tone; children: ReactNode }) {
  return <span className={`pill pill-${tone}`}>{children}</span>
}

/** How full something is, as a slim bar; teal from 85%. */
export function Meter({ value, max, large = false, label }: { value: number; max: number; large?: boolean; label?: string }) {
  const pct = max ? Math.min(100, Math.round((value / max) * 100)) : 0
  return (
    <div className={`meter${large ? ' meter-lg' : ''}`} role="img" aria-label={label ?? `${value} of ${max}`}>
      <i className={pct >= 85 ? 'full' : ''} style={{ width: `${pct}%` }} />
    </div>
  )
}
