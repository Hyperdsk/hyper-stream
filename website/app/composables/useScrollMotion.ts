import type { Ref } from 'vue'

/**
 * The page's scroll motion, in the paperback world's own gestures: headings print in like a
 * stamped cover line, the player poster unrolls onto the wall, cards are dealt, steps drop into
 * place. Effects move things but never fade them, so text is always at full contrast;
 * with reduced motion nothing moves.
 */
export function useScrollMotion(root: Ref<HTMLElement | undefined>) {
  let revert: (() => void) | undefined

  onMounted(async () => {
    // Set up once the browser is idle, so it never competes with the first paint
    await new Promise<void>(r => ('requestIdleCallback' in window ? requestIdleCallback(() => r(), { timeout: 1500 }) : setTimeout(r, 300)))
    const { default: gsap } = await import('gsap')
    const { ScrollTrigger } = await import('gsap/ScrollTrigger')
    gsap.registerPlugin(ScrollTrigger)

    const ctx = gsap.context(() => {
      gsap.matchMedia().add('(prefers-reduced-motion: no-preference)', () => {
        // Plays every time a section scrolls into view (from above or below); it rewinds only once it
        // is fully off screen, so nothing fades while you can still see it
        const at = (el: Element | string, start = 'top 85%') => ({ trigger: el, start, end: 'bottom top', toggleActions: 'restart none restart reset' })

        // Hero: the title swings onto the cover, then the cover lines stamp in one by one
        gsap.from('.hero-title span', { xPercent: -14, rotate: -10, duration: 1, ease: 'expo.out', stagger: 0.12 })
        gsap.from('.coverlines li', { x: -40, duration: 0.7, ease: 'power4.out', stagger: 0.12, delay: 0.35 })
        // As you scroll away, the copy drifts slower than the rack: a little depth
        gsap.to('.hero-pitch, .hero-title', { yPercent: -18, ease: 'none', scrollTrigger: { trigger: '.hero', start: 'top top', end: 'bottom top', scrub: true } })

        // Section headings print in from the bottom edge, like ink pressed onto the page
        gsap.utils.toArray<HTMLElement>('.section h2').forEach((h) => {
          gsap.from(h, { y: 48, skewY: 3, duration: 0.9, ease: 'expo.out', scrollTrigger: at(h) })
        })

        // The warning band slides across like a sticker slapped on the rack
        gsap.from('.warning .wrap > *', { x: -60, duration: 0.8, ease: 'expo.out', stagger: 0.1, scrollTrigger: at('.warning', 'top 92%') })

        // Screenshots come into focus one by one, like a projector pulling focus: each card rises,
        // then its picture sharpens from a dim blur into full colour
        const gallery = gsap.timeline({ scrollTrigger: at('.gallery') })
        gallery.from('.gallery li', { y: 36, duration: 0.8, ease: 'expo.out', stagger: 0.09 })
          .fromTo('.lobby-card img', { filter: 'blur(10px) grayscale(1) brightness(.55)', scale: 1.06 }, { filter: 'blur(0px) grayscale(0) brightness(1)', scale: 1, duration: 1.1, ease: 'power3.out', stagger: 0.09, clearProps: 'filter,transform' }, 0.15)
          .from('.lobby-caption', { y: 12, duration: 0.6, ease: 'power3.out', stagger: 0.09 }, 0.35)
        gsap.from('.showing-list li', { x: 40, duration: 0.7, ease: 'expo.out', stagger: 0.1, scrollTrigger: at('.showing-list', 'top 92%') })

        // The three editions slide onto the pile one by one, alternating sides
        gsap.utils.toArray<HTMLElement>('.edition').forEach((el, i) => {
          gsap.from(el, { x: i % 2 ? 120 : -120, rotate: i % 2 ? 2 : -2, duration: 0.9, ease: 'expo.out', delay: i * 0.12, scrollTrigger: at('.pile') })
        })

        // Setup steps drop into place, their big numbers leading
        gsap.utils.toArray<HTMLElement>('.steps').forEach((list) => {
          gsap.from(list.children, { y: 36, duration: 0.7, ease: 'expo.out', stagger: 0.09, scrollTrigger: at(list) })
        })
        gsap.from('.guide-side', { rotate: 4, y: 60, duration: 1, ease: 'expo.out', scrollTrigger: at('.guide') })

        // Fine print and questions run in row by row
        gsap.from('tbody tr', { y: 16, duration: 0.5, ease: 'power3.out', stagger: 0.06, scrollTrigger: at('.table-wrap') })
        gsap.from('.faq details', { y: 20, duration: 0.6, ease: 'power3.out', stagger: 0.07, scrollTrigger: at('.faq') })

        // Author cards: each rises into place, its portrait stamps down, the commit count runs up and the bar fills
        const team = gsap.timeline({ scrollTrigger: at('.team') })
        team.from('.member', { y: 50, duration: 0.8, ease: 'expo.out', stagger: 0.15 })
          .from('.member img', { scale: 0.5, rotate: -18, duration: 0.7, ease: 'back.out(2.2)', stagger: 0.15 }, '<0.15')
          .from('.member-bar i', { scaleX: 0.04, transformOrigin: 'left center', duration: 1.2, ease: 'expo.out', stagger: 0.15 }, '<0.1')
        gsap.utils.toArray<HTMLElement>('.member-count').forEach((el, i) => {
          const total = Number(el.textContent) || 0
          const n = { v: 0 }
          team.fromTo(n, { v: 0 }, { v: total, duration: 1.2, ease: 'power2.out', immediateRender: false, onUpdate: () => { el.textContent = String(Math.round(n.v)) } }, 0.35 + i * 0.15)
        })
      })
    }, root.value)

    // Images load late and change the page height; re-measure once they do
    window.addEventListener('load', () => ScrollTrigger.refresh(), { once: true })
    revert = () => ctx.revert()
  })

  onBeforeUnmount(() => revert?.())
}
