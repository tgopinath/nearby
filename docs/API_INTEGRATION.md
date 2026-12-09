# API integration plan

All third-party calls that need a secret go through Supabase Edge Functions. The Android app only
knows the Supabase URL + anon key and an Android-restricted Google Maps key.

| Provider | Used for | Where it runs | Key storage | Caching / limits |
|---|---|---|---|---|
| Supabase Auth | Phone OTP, Google sign-in (`id_token` grant), refresh | App → `/auth/v1` | anon key (public by design) | Session in encrypted DataStore |
| Supabase PostgREST/RPC | All app data | App → `/rest/v1` | anon key + user JWT, RLS | Room cache, keyset pagination |
| Supabase Realtime | Messages, notifications | App → `/realtime/v1/websocket` | user JWT | Reconnect with backoff |
| Supabase Storage | Avatars, covers, chat images | App → `/storage/v1` | user JWT, bucket policies | Client compresses to ≤1600px JPEG 80 |
| Google Maps SDK (Android) | Map, markers, clustering | App | `MAPS_API_KEY`, restricted to package + SHA-1 | SDK tile cache |
| Google Places API (New) | Nearby venues, venue autocomplete, place details | Edge fn `places` | `GOOGLE_PLACES_SERVER_KEY` secret | `places` table cache 7 days, field masks, attribution stored |
| Ticketmaster Discovery v2 | Public events | Edge fn `events-sync` (cron + on-demand per geohash) | `TICKETMASTER_API_KEY` secret | Upsert on `(source, external_event_id)`; 5 req/s, 5000/day budget tracked in `provider_runs` |
| OpenStreetMap / Nominatim | Fallback reverse geocoding for manual city | Edge fn `geocode` | none; custom User-Agent | 1 req/s max, `geocode_cache` table; switch to self-hosted Nominatim at scale |
| Unsplash | Licensed placeholder covers for creators who skip a photo | Edge fn `unsplash` | `UNSPLASH_ACCESS_KEY` | Hotlinks `urls.regular`, triggers `download_location`, stores photographer attribution |
| Firebase Cloud Messaging | Push | Edge fn `push` (DB webhook on `notifications` insert) | service-account JSON secret | Per-user daily cap + quiet hours from preferences |
| Firebase Analytics / Crashlytics | Product analytics, crashes | App | `google-services.json` | No message content or coordinates logged |
| Google Play Billing | Premium subscription | App + Edge fn `verify-purchase` | Play service account secret | Server is the source of truth for entitlement |
| RevenueCat (optional) | Subscription management | Edge fn `revenuecat-webhook` | webhook auth secret | Idempotent on event id |

## External event provider abstraction

`supabase/functions/_shared/providers.ts` defines

```ts
interface EventProvider {
  id: string                       // 'ticketmaster'
  supports(lat: number, lng: number): Promise<boolean>   // coverage check
  fetch(q: ProviderQuery): Promise<NormalizedEvent[]>
}
```

`events-sync` runs every provider for a geohash cell, normalizes, drops events whose `start_time` is past
or missing, de-duplicates on `(source, external_event_id)` and on a fuzzy key
(`lower(title)` + venue + start date) against existing rows, and writes `provider_runs` health rows that
the admin dashboard shows. Coverage is verified per cell: if a provider returns zero results for a cell three
runs in a row, the cell is marked unsupported for 7 days and the app simply shows community content there.
External events are always `source <> 'nearby'`, carry `external_url`, show a "Via Ticketmaster" badge and the
primary action is **Get tickets** (opens the official page in Custom Tabs). Nearby never records a purchase.

Adding a provider = one file implementing `EventProvider` + registering it in `providers.ts` + a row in
`external_providers`.
