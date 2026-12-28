/** Title, description, canonical link, Open Graph and X/Twitter tags for one page. */
export function usePageSeo(page: { title: string, description: string, path: string, type?: 'website' | 'article', robots?: string }) {
  const { siteUrl } = useRuntimeConfig().public
  const url = siteUrl + page.path
  const image = `${siteUrl}/og-image.png`
  const imageAlt = 'Hyper Stream logo with the text: your media center, on every screen'

  useHead({ link: [{ rel: 'canonical', href: url }] })
  useSeoMeta({
    title: page.title,
    description: page.description,
    robots: page.robots ?? 'index, follow, max-image-preview:large',
    ogType: page.type ?? 'website',
    ogSiteName: 'Hyper Stream',
    ogTitle: page.title,
    ogDescription: page.description,
    ogUrl: url,
    ogImage: image,
    ogImageWidth: 1200,
    ogImageHeight: 630,
    ogImageAlt: imageAlt,
    ogLocale: 'en_US',
    twitterCard: 'summary_large_image',
    twitterTitle: page.title,
    twitterDescription: page.description,
    twitterImage: image,
    twitterImageAlt: imageAlt,
  })
}

/** Schema.org markup for a page, as one JSON-LD script. */
export function useJsonLd(graph: object[] | (() => object[])) {
  // A getter keeps it live, e.g. the version after the browser finds a newer release
  const get = typeof graph === 'function' ? graph : () => graph
  useHead({
    script: [{ key: 'json-ld', type: 'application/ld+json', innerHTML: () => JSON.stringify({ '@context': 'https://schema.org', '@graph': get() }) }],
  })
}
