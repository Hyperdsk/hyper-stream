const pages = [
  { path: '/', priority: '1.0' },
  { path: '/privacy', priority: '0.3' },
  { path: '/terms', priority: '0.3' },
]
const lastmod = '2026-12-21'

export default defineEventHandler((event) => {
  const { siteUrl } = useRuntimeConfig(event).public
  setHeader(event, 'Content-Type', 'application/xml; charset=utf-8')
  const urls = pages
    .map(p => `  <url><loc>${siteUrl}${p.path}</loc><lastmod>${lastmod}</lastmod><priority>${p.priority}</priority></url>`)
    .join('\n')
  return `<?xml version="1.0" encoding="UTF-8"?>\n<urlset xmlns="http://www.sitemaps.org/schemas/sitemap/0.9">\n${urls}\n</urlset>\n`
})
