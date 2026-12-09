// Optional: RevenueCat webhook → entitlement sync. Configure the Authorization header value in RevenueCat
// to match REVENUECAT_WEBHOOK_AUTH. App user ids must be Supabase user ids.
import { admin, env, json } from '../_shared/util.ts'

Deno.serve(async (req) => {
  if (req.headers.get('Authorization') !== env('REVENUECAT_WEBHOOK_AUTH')) return json({ error: 'unauthorized' }, 401)
  const { event } = await req.json()
  if (!event?.app_user_id) return json({ skipped: true })
  const db = admin()
  const active = ['INITIAL_PURCHASE', 'RENEWAL', 'PRODUCT_CHANGE', 'UNCANCELLATION', 'NON_RENEWING_PURCHASE'].includes(event.type)
  const status = active ? 'active' : event.type === 'CANCELLATION' ? 'cancelled' : event.type === 'BILLING_ISSUE' ? 'grace' : 'expired'
  const expires = event.expiration_at_ms ? new Date(event.expiration_at_ms).toISOString() : null
  await db.from('subscriptions').upsert({ user_id: event.app_user_id, provider: 'revenuecat', product_id: event.product_id,
    purchase_token: `rc_${event.original_transaction_id ?? event.id}`, status, expires_at: expires,
    price_micros: event.price ? Math.round(event.price * 1e6) : null, currency: event.currency ?? null, updated_at: new Date().toISOString() },
    { onConflict: 'purchase_token' })
  const premium = status !== 'expired' && expires && new Date(expires) > new Date()
  await db.from('profiles').update({ is_premium: !!premium, premium_until: premium ? expires : null }).eq('id', event.app_user_id)
  return json({ ok: true })
})
