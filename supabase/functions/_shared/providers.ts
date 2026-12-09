// External event provider abstraction. Add a provider = implement EventProvider + register it below.

export interface ProviderQuery { lat: number; lng: number; radiusKm: number; from: Date; to: Date; keyword?: string }

export interface NormalizedEvent {
  source: string
  external_event_id: string
  title: string
  description: string | null
  category: string               // must be a public.categories slug
  cover_image: string | null
  venue_name: string
  address: string | null
  city: string | null
  latitude: number
  longitude: number
  start_time: string             // ISO
  end_time: string | null
  price: number
  currency: string
  external_url: string
  is_family_friendly: boolean
}

export interface EventProvider {
  id: string
  fetch(q: ProviderQuery): Promise<NormalizedEvent[]>
}

// Ticketmaster segment/genre → Nearby category slug
const TM_CATEGORY: Record<string, string> = {
  Music: 'music', Sports: 'sports', 'Arts & Theatre': 'art', Film: 'movies', Miscellaneous: 'social',
  Comedy: 'cultural', Theatre: 'cultural', Dance: 'dance', Festival: 'festivals', Family: 'social',
  Cricket: 'cricket', Soccer: 'football', Football: 'football', Badminton: 'badminton', Running: 'running', Cycling: 'cycling',
}

export class TicketmasterProvider implements EventProvider {
  id = 'ticketmaster'
  constructor(private apiKey: string) {}

  async fetch(q: ProviderQuery): Promise<NormalizedEvent[]> {
    const params = new URLSearchParams({
      apikey: this.apiKey,
      latlong: `${q.lat},${q.lng}`,
      radius: String(Math.min(Math.max(Math.round(q.radiusKm), 1), 100)),
      unit: 'km',
      size: '100',
      sort: 'date,asc',
      startDateTime: q.from.toISOString().replace(/\.\d{3}Z$/, 'Z'),
      endDateTime: q.to.toISOString().replace(/\.\d{3}Z$/, 'Z'),
    })
    if (q.keyword) params.set('keyword', q.keyword)
    const res = await fetch(`https://app.ticketmaster.com/discovery/v2/events.json?${params}`)
    if (res.status === 429) throw new Error('quota_exceeded')
    if (!res.ok) throw new Error(`ticketmaster_http_${res.status}`)
    const body = await res.json()
    const events = body?._embedded?.events ?? []
    const out: NormalizedEvent[] = []
    for (const e of events) {
      const venue = e?._embedded?.venues?.[0]
      const lat = Number(venue?.location?.latitude), lng = Number(venue?.location?.longitude)
      const start = e?.dates?.start?.dateTime
      const status = e?.dates?.status?.code
      // Verify dates and availability: skip events without a precise time/location or that are cancelled/postponed.
      if (!start || !isFinite(lat) || !isFinite(lng) || !e.url) continue
      if (status && !['onsale', 'offsale', 'rescheduled'].includes(status)) continue
      if (new Date(start).getTime() < Date.now()) continue
      const cls = e?.classifications?.[0]
      const category = TM_CATEGORY[cls?.genre?.name] ?? TM_CATEGORY[cls?.segment?.name] ?? 'social'
      const img = (e.images ?? []).filter((i: any) => i.ratio === '16_9').sort((a: any, b: any) => b.width - a.width)[0] ?? e.images?.[0]
      const price = e?.priceRanges?.[0]
      out.push({
        source: this.id,
        external_event_id: String(e.id),
        title: String(e.name).slice(0, 120),
        description: e.info ?? e.pleaseNote ?? null,
        category,
        cover_image: img?.url ?? null,
        venue_name: venue?.name ?? 'Venue',
        address: [venue?.address?.line1, venue?.city?.name].filter(Boolean).join(', ') || null,
        city: venue?.city?.name ?? null,
        latitude: lat, longitude: lng,
        start_time: start,
        end_time: e?.dates?.end?.dateTime ?? null,
        price: Number(price?.min ?? 0),
        currency: price?.currency ?? 'INR',
        external_url: e.url,
        is_family_friendly: cls?.family === true,
      })
    }
    return out
  }
}

export function enabledProviders(enabled: Set<string>): EventProvider[] {
  const list: EventProvider[] = []
  const tm = Deno.env.get('TICKETMASTER_API_KEY')
  if (tm && enabled.has('ticketmaster')) list.push(new TicketmasterProvider(tm))
  return list
}

/** Cross-provider duplicate key: same title, venue and start day are treated as one event. */
export function dedupeKey(e: NormalizedEvent): string {
  const norm = (s: string) => s.toLowerCase().replace(/[^a-z0-9]+/g, '')
  return `${norm(e.title)}|${norm(e.venue_name)}|${e.start_time.slice(0, 10)}`
}
