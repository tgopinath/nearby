// Manual city / area lookup via OpenStreetMap Nominatim, cached and throttled to stay within the public usage policy
// (max 1 request/second, identifying User-Agent). Use a self-hosted Nominatim for production volume.
import { admin, caller, handleOptions, json, rateLimit } from '../_shared/util.ts'

let last = 0
Deno.serve(async (req) => {
  const pre = handleOptions(req); if (pre) return pre
  const user = await caller(req)
  if (!user) return json({ error: 'unauthorized' }, 401)
  if (!(await rateLimit(user.id, 'geocode', 30, 3600))) return json({ error: 'rate_limited' }, 429)
  const { query } = await req.json().catch(() => ({}))
  const q = String(query ?? '').trim().toLowerCase().slice(0, 100)
  if (q.length < 2) return json({ results: [] })
  const db = admin()
  const { data: hit } = await db.from('geocode_cache').select('*').eq('query', q).maybeSingle()
  if (hit) return json({ results: [hit], cached: true })
  const wait = 1100 - (Date.now() - last); if (wait > 0) await new Promise((r) => setTimeout(r, wait)); last = Date.now()
  const base = Deno.env.get('NOMINATIM_BASE_URL') ?? 'https://nominatim.openstreetmap.org'
  const res = await fetch(`${base}/search?format=jsonv2&limit=5&addressdetails=1&q=${encodeURIComponent(q)}`, {
    headers: { 'User-Agent': Deno.env.get('NOMINATIM_USER_AGENT') ?? 'NearbyApp/1.0 (server geocoder)' },
  })
  if (!res.ok) return json({ error: `nominatim_http_${res.status}` }, 502)
  const results = (await res.json()).map((r: any) => ({ query: q, latitude: Number(r.lat), longitude: Number(r.lon), display_name: r.display_name }))
  if (results[0]) await db.from('geocode_cache').upsert(results[0])
  return json({ results, attribution: '© OpenStreetMap contributors' })
})
