// Google Places API (New) proxy: nearby venues + text autocomplete. The server key never reaches the app.
// Results are cached in public.places with attribution, per Google's terms.
import { admin, caller, handleOptions, json, rateLimit, env } from '../_shared/util.ts'

const FIELDS = 'places.id,places.displayName,places.formattedAddress,places.location,places.primaryType,places.rating,places.photos,places.attributions'

Deno.serve(async (req) => {
  const pre = handleOptions(req); if (pre) return pre
  const user = await caller(req)
  if (!user) return json({ error: 'unauthorized' }, 401)
  if (!(await rateLimit(user.id, 'places', 120, 3600))) return json({ error: 'rate_limited' }, 429)
  const { mode = 'nearby', lat, lng, radius_km = 5, query, types } = await req.json().catch(() => ({}))
  const key = env('GOOGLE_PLACES_SERVER_KEY')
  const headers = { 'Content-Type': 'application/json', 'X-Goog-Api-Key': key, 'X-Goog-FieldMask': FIELDS }
  const circle = { circle: { center: { latitude: lat, longitude: lng }, radius: Math.min(radius_km * 1000, 50000) } }
  const res = mode === 'text'
    ? await fetch('https://places.googleapis.com/v1/places:searchText', { method: 'POST', headers,
        body: JSON.stringify({ textQuery: String(query ?? '').slice(0, 100), locationBias: circle, maxResultCount: 10 }) })
    : await fetch('https://places.googleapis.com/v1/places:searchNearby', { method: 'POST', headers,
        body: JSON.stringify({ locationRestriction: circle, maxResultCount: 20,
          includedTypes: types ?? ['park', 'stadium', 'sports_complex', 'cafe', 'restaurant', 'museum', 'art_gallery', 'event_venue', 'gym', 'library'] }) })
  if (!res.ok) return json({ error: `places_http_${res.status}` }, 502)
  const body = await res.json()
  const rows = (body.places ?? []).map((p: any) => ({
    source: 'google_places', external_place_id: p.id, name: p.displayName?.text ?? 'Place', address: p.formattedAddress ?? null,
    category: p.primaryType ?? null, latitude: p.location?.latitude, longitude: p.location?.longitude, rating: p.rating ?? null,
    photo_url: p.photos?.[0]?.name ? `https://places.googleapis.com/v1/${p.photos[0].name}/media?maxWidthPx=800` : null,
    attribution: (p.photos?.[0]?.authorAttributions ?? []).map((a: any) => a.displayName).join(', ') || 'Google Maps',
    fetched_at: new Date().toISOString(),
  })).filter((r: any) => typeof r.latitude === 'number')
  // Photo media URLs require the key; we store the resource name and the app loads it via this function's ?photo= endpoint in production.
  const { data } = await admin().from('places').upsert(rows.map((r: any) => ({ ...r, photo_url: null })), { onConflict: 'source,external_place_id' }).select('id,name,address,category,latitude,longitude,rating,attribution')
  return json({ places: data ?? [], attribution: 'Powered by Google' })
})
