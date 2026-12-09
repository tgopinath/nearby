// Verifies a Google Play subscription purchase token server-side and grants Premium.
// The app never grants itself Premium: entitlement = profiles.is_premium/premium_until, written only here.
import { admin, caller, env, handleOptions, json } from '../_shared/util.ts'

async function googleToken(): Promise<string> {
  const sa = JSON.parse(env('PLAY_SERVICE_ACCOUNT_JSON'))
  const now = Math.floor(Date.now() / 1000)
  const enc = (o: unknown) => btoa(JSON.stringify(o)).replace(/=+$/, '').replace(/\+/g, '-').replace(/\//g, '_')
  const unsigned = `${enc({ alg: 'RS256', typ: 'JWT' })}.${enc({ iss: sa.client_email, scope: 'https://www.googleapis.com/auth/androidpublisher', aud: 'https://oauth2.googleapis.com/token', iat: now, exp: now + 3600 })}`
  const pem = sa.private_key.replace(/-----[^-]+-----|\n/g, '')
  const key = await crypto.subtle.importKey('pkcs8', Uint8Array.from(atob(pem), (c) => c.charCodeAt(0)), { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['sign'])
  const sig = new Uint8Array(await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, new TextEncoder().encode(unsigned)))
  const jwt = `${unsigned}.${btoa(String.fromCharCode(...sig)).replace(/=+$/, '').replace(/\+/g, '-').replace(/\//g, '_')}`
  const res = await fetch('https://oauth2.googleapis.com/token', { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: `grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer&assertion=${jwt}` })
  return (await res.json()).access_token
}

Deno.serve(async (req) => {
  const pre = handleOptions(req); if (pre) return pre
  const user = await caller(req)
  if (!user) return json({ error: 'unauthorized' }, 401)
  const { product_id, purchase_token } = await req.json().catch(() => ({}))
  if (!product_id || !purchase_token) return json({ error: 'bad_request' }, 400)
  const pkg = env('PLAY_PACKAGE_NAME')
  const res = await fetch(`https://androidpublisher.googleapis.com/androidpublisher/v3/applications/${pkg}/purchases/subscriptionsv2/tokens/${encodeURIComponent(purchase_token)}`,
    { headers: { Authorization: `Bearer ${await googleToken()}` } })
  if (!res.ok) return json({ error: `play_http_${res.status}` }, 502)
  const sub = await res.json()
  const line = sub.lineItems?.[0]
  const expires = line?.expiryTime ?? null
  const state: string = sub.subscriptionState ?? ''
  const status = state.endsWith('ACTIVE') ? 'active' : state.endsWith('IN_GRACE_PERIOD') ? 'grace' : state.endsWith('PAUSED') ? 'paused'
    : state.endsWith('CANCELED') ? 'cancelled' : 'expired'
  // A token belongs to one account: refuse to move an existing token to a different user (shared-token fraud).
  const db = admin()
  const { data: existing } = await db.from('subscriptions').select('user_id').eq('purchase_token', purchase_token).maybeSingle()
  if (existing && existing.user_id !== user.id) return json({ error: 'token_owned_by_other_account' }, 409)
  await db.from('subscriptions').upsert({ user_id: user.id, provider: 'google_play', product_id, purchase_token, status,
    expires_at: expires, currency: line?.autoRenewingPlan?.recurringPrice?.currencyCode ?? null,
    price_micros: line?.autoRenewingPlan?.recurringPrice ? Number(line.autoRenewingPlan.recurringPrice.units ?? 0) * 1e6 + Math.round((line.autoRenewingPlan.recurringPrice.nanos ?? 0) / 1000) : null,
    updated_at: new Date().toISOString() }, { onConflict: 'purchase_token' })
  const premium = ['active', 'grace', 'cancelled'].includes(status) && expires && new Date(expires) > new Date()
  await db.from('profiles').update({ is_premium: !!premium, premium_until: premium ? expires : null }).eq('id', user.id)
  // Referral reward: first paid month of a referred user qualifies the referrer (once).
  if (premium) await db.from('referrals').update({ status: 'qualified', qualified_at: new Date().toISOString() }).eq('referred_id', user.id).eq('status', 'pending')
  return json({ premium: !!premium, status, expires_at: expires, needs_acknowledge: sub.acknowledgementState !== 'ACKNOWLEDGEMENT_STATE_ACKNOWLEDGED' })
})
