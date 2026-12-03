import { useEffect } from 'react'

/**
 * Gentle scroll reveal for the public pages: matching elements fade and slide up the first
 * time they come into view; cards side by side follow each other (a short stagger).
 * Elements added later (after data loads or a page change) are picked up too. Nothing is
 * hidden for people who ask their device for reduced motion, or when the browser lacks
 * IntersectionObserver.
 */
const SELECTOR = [
  '.lp-heading', '.lp-journey-step', '.lp-feature', '.lp-split-media', '.lp-split-body', '.lp-step', '.lp-ready',
  '.lp-ready-list > li', '.lp-trust-item', '.lp-cta', '.service-group .service-card', '.audience-switch',
  '.reg-panel', '.reg-step', '.reg-doc', '.contact-layout > *', '.about-side', '.faq-group',
].join(', ')

export function useRevealOnScroll() {
  useEffect(() => {
    const reduced = window.matchMedia('(prefers-reduced-motion: reduce)').matches
    if (reduced || typeof IntersectionObserver === 'undefined') return

    const root = document.documentElement
    root.classList.add('reveal-ready')
    const seen = new WeakSet<Element>()

    const observer = new IntersectionObserver((entries) => {
      for (const entry of entries) {
        if (entry.isIntersecting) {
          entry.target.classList.add('is-revealed')
          observer.unobserve(entry.target)
        }
      }
    }, { rootMargin: '0px 0px -8% 0px', threshold: 0.08 })

    const scan = () => {
      document.querySelectorAll<HTMLElement>(SELECTOR).forEach((el) => {
        if (seen.has(el)) return
        seen.add(el)
        el.classList.add('reveal')
        // Siblings in the same row follow one another.
        const index = el.parentElement ? Array.prototype.indexOf.call(el.parentElement.children, el) : 0
        el.style.setProperty('--reveal-delay', `${(index % 4) * 120}ms`)
        observer.observe(el)
      })
    }
    scan()
    const mutations = new MutationObserver(() => scan())
    mutations.observe(document.body, { childList: true, subtree: true })

    return () => {
      mutations.disconnect()
      observer.disconnect()
      root.classList.remove('reveal-ready')
    }
  }, [])
}
