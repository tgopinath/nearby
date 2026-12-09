// Pulls licensed external events for a grid cell into public.events.
// Called by pg_cron/scheduler for popular cells, and on demand by the app (rate-limited) when a user opens a new area.
import { admin, caller, cellOf, handleOptions, json, rateLimit } from '../_shared/util.ts'
import { dedupeKey, enabledProviders } from '../_shared/providers.ts'

Deno.serve(async (req) => {
  const pre = handleOptions(req); if (pre) return pre
  const isCron = req.headers.get('x-cron-secret') === Deno.env.get('CRON_SECRET') && !!Deno.env.get('CRON_SECRET')
  const user = isCron ? null : await caller(req)
  if (!isCron && !user) return json({ error: 'unauthorized' }, 401)
  if (user && !(await rateLimit(user.id, 'events_sync', 10, 3600))) return json({ error: 'rate_limited' }, 429)

  const { lat, lng, radius_km = 25 } = await req.json().catch(() => ({}))
  if (typeof lat !== 'number' || typeof lng !== 'number') return json({ error: 'lat_lng_required' }, 400)
  const db = admin()
  const cell = cellOf(lat, lng)

  // Cache: skip cells synced in the last 6 hours.
  const since = new Date(Date.now() - 6 * 3600_000).toISOString()
  const { data: recent } = await db.from('provider_runs').select('id').eq('cell', cell).gte('created_at', since).is('error', null).limit(1)
  if (recent?.length && !isCron) return json({ cached: true, cell })

  const { data: rows } = await db.from('external_providers').select('id,is_enabled')
  const enabled = new Set((rows ?? []).filter((r) => r.is_enabled).map((r) => r.id))
  const results: Record<string, unknown> = {}

  for (const provider of enabledProviders(enabled)) {
    const { data: cov } = await db.from('provider_coverage').select('*').match({ provider_id: provider.id, cell }).maybeSingle()
    if (cov?.unsupported_until && new Date(cov.unsupported_until) > new Date()) { results[provider.id] = 'unsupported_cell'; continue }
    const t0 = Date.now()
    let fetched = 0, inserted = 0, skipped = 0, error: string | null = null
    try {
      const events = await provider.fetch({ lat, lng, radiusKm: radius_km, from: new Date(), to: new Date(Date.now() + 60 * 86400_000) })
      fetched = events.length
      for (const e of events) {
        const key = dedupeKey(e)
        const { data: dup } = await db.from('events').select('id,source').eq('dedupe_key', key).maybeSingle()
        if (dup && dup.source !== e.source) { skipped++; continue }      // already have it from another source
        const { error: upErr } = await db.from('events').upsert({ ...e, dedupe_key: key, status: 'published', visibility: 'public' },
          { onConflict: 'source,external_event_id' })
        if (upErr) skipped++; else inserted++
      }
      const empty = fetched === 0
      await db.from('provider_coverage').upsert({
        provider_id: provider.id, cell,
        empty_runs: empty ? (cov?.empty_runs ?? 0) + 1 : 0,
        unsupported_until: empty && (cov?.empty_runs ?? 0) + 1 >= 3 ? new Date(Date.now() + 7 * 86400_000).toISOString() : null,
      })
      await db.from('external_providers').update({ last_success_at: new Date().toISOString(), last_error: null }).eq('id', provider.id)
    } catch (e) {
      error = String((e as Error).message ?? e)
      await db.from('external_providers').update({ last_error: error }).eq('id', provider.id)
    }
    await db.from('provider_runs').insert({ provider_id: provider.id, cell, fetched, inserted, skipped, error, duration_ms: Date.now() - t0 })
    results[provider.id] = { fetched, inserted, skipped, error }
  }
  return json({ cell, results })
})
