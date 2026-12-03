import { useEffect, type ReactNode } from 'react'
import { Text, Title } from '@mantine/core'
import { useLocation } from 'react-router'
import { useRevealOnScroll } from '../lib/reveal'
import { SiteFooter } from './SiteFooter'

/**
 * Layout for the public pages (Services, About, Contact, Find a bus, bookings): a light,
 * open page header in the same style as the home page (soft glow and dots, the eyebrow as a
 * pill, a large headline), an optional panel on the right, the content, and the site footer.
 */
export function PublicPage({ eyebrow, title, lead, intro, aside, children }: {
  eyebrow: string; title: string; lead: string
  /** Optional content under the lead, in the header's left column (for example a short guide). */
  intro?: ReactNode
  aside?: ReactNode; children: ReactNode
}) {
  return (
    <div className="landing public-page">
      <header className={`page-hero ph ${aside ? 'has-aside' : ''}`}>
        <div className="ph-bg" aria-hidden />
        <div className="page-hero-copy">
          <span className="lp-pill"><span className="lp-pill-dot" aria-hidden />{eyebrow}</span>
          <Title order={1} className="ph-title">{title}</Title>
          <Text className="ph-lead">{lead}</Text>
          {intro && <div className="ph-intro">{intro}</div>}
        </div>
        {aside && <div className="page-hero-aside">{aside}</div>}
      </header>
      {children}
      <SiteFooter />
    </div>
  )
}

/**
 * Moving to another page starts at the top, or at the section named in the
 * address (for example /services#travellers), as visitors expect.
 */
export function ScrollToLocation() {
  const { pathname, hash, state } = useLocation()
  useRevealOnScroll()
  // A link may ask to stay where the visitor is (for example the travellers / bus companies
  // switch on the Services page), so only the content changes and the page doesn't jump.
  const keepScroll = (state as { keepScroll?: boolean } | null)?.keepScroll === true
  useEffect(() => {
    if (keepScroll) return
    if (hash) {
      const target = document.getElementById(decodeURIComponent(hash.slice(1)))
      if (target) {
        target.scrollIntoView({ behavior: 'smooth', block: 'start' })
        return
      }
    }
    window.scrollTo({ top: 0 })
  }, [pathname, hash, keepScroll])
  return null
}
