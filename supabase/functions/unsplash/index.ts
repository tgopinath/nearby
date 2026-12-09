// Licensed cover photos from Unsplash for creators who skip uploading one.
// Follows the API guidelines: hotlink urls.*, trigger download_location when a photo is chosen, keep photographer attribution.
import { caller, env, handleOptions, json, rateLimit } from '../_shared/util.ts'

Deno.serve(async (req) => {
  const pre = handleOptions(req); if (pre) return pre
  const user = await caller(req)
  if (!user) return json({ error: 'unauthorized' }, 401)
  if (!(await rateLimit(user.id, 'unsplash', 40, 3600))) return json({ error: 'rate_limited' }, 429)
  const key = env('UNSPLASH_ACCESS_KEY')
  const { query, select_download_location } = await req.json().catch(() => ({}))
  if (select_download_location) {
    if (!String(select_download_location).startsWith('https://api.unsplash.com/')) return json({ error: 'bad_url' }, 400)
    await fetch(select_download_location, { headers: { Authorization: `Client-ID ${key}` } })
    return json({ ok: true })
  }
  const res = await fetch(`https://api.unsplash.com/search/photos?per_page=12&orientation=landscape&content_filter=high&query=${encodeURIComponent(String(query ?? 'community').slice(0, 60))}`,
    { headers: { Authorization: `Client-ID ${key}`, 'Accept-Version': 'v1' } })
  if (!res.ok) return json({ error: `unsplash_http_${res.status}` }, 502)
  const body = await res.json()
  return json({ photos: (body.results ?? []).map((p: any) => ({
    id: p.id, url: p.urls.regular, thumb: p.urls.small, download_location: p.links.download_location,
    attribution: `Photo by ${p.user.name} on Unsplash`, author_url: `${p.user.links.html}?utm_source=nearby&utm_medium=referral`,
  })) })
})
