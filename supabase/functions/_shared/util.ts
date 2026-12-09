// Shared helpers for Nearby Edge Functions (Deno).
import { createClient, SupabaseClient } from 'npm:@supabase/supabase-js@2.49.4'

export const cors = {
  'Access-Control-Allow-Origin': '*',
  'Access-Control-Allow-Headers': 'authorization, x-client-info, apikey, content-type',
  'Access-Control-Allow-Methods': 'GET, POST, OPTIONS',
}

export function json(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), { status, headers: { ...cors, 'Content-Type': 'application/json' } })
}

export function env(name: string, required = true): string {
  const v = Deno.env.get(name) ?? ''
  if (required && !v) throw new Error(`missing_secret:${name}`)
  return v
}

/** Service-role client. Never returned to callers; only used server-side. */
export function admin(): SupabaseClient {
  return createClient(env('SUPABASE_URL'), env('SUPABASE_SERVICE_ROLE_KEY'), { auth: { persistSession: false } })
}

/** Resolves the calling user from their JWT. Returns null when the token is missing or invalid. */
export async function caller(req: Request): Promise<{ id: string } | null> {
  const token = (req.headers.get('Authorization') ?? '').replace(/^Bearer\s+/i, '')
  if (!token) return null
  const { data, error } = await admin().auth.getUser(token)
  if (error || !data.user) return null
  return { id: data.user.id }
}

/** Simple per-user rate limit backed by public.rate_limits (service role bypasses RLS). */
export async function rateLimit(userId: string, bucket: string, max: number, windowSeconds: number): Promise<boolean> {
  const windowStart = new Date(Math.floor(Date.now() / 1000 / windowSeconds) * windowSeconds * 1000).toISOString()
  const db = admin()
  const { data } = await db.from('rate_limits').select('hits').match({ user_id: userId, bucket, window_start: windowStart }).maybeSingle()
  const hits = (data?.hits ?? 0) + 1
  await db.from('rate_limits').upsert({ user_id: userId, bucket, window_start: windowStart, hits })
  return hits <= max
}

/** Geohash-ish grid cell (0.1° ≈ 11 km) used for provider coverage + caching. */
export function cellOf(lat: number, lng: number): string {
  return `${(Math.floor(lat * 10) / 10).toFixed(1)}:${(Math.floor(lng * 10) / 10).toFixed(1)}`
}

export function handleOptions(req: Request): Response | null {
  return req.method === 'OPTIONS' ? new Response('ok', { headers: cors }) : null
}
