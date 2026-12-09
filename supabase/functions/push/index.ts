// Sends FCM pushes for new rows in public.notifications.
// Wire it as a Database Webhook (INSERT on public.notifications → this function) with header x-webhook-secret.
// Respects per-type toggles, the promotional opt-out and a daily cap, so users are never flooded.
import { admin, env, json } from '../_shared/util.ts'

const TYPE_KEY: Record<string, string> = {
  nearby_event: 'nearby_events', event_invite: 'invitations', activity_invite: 'invitations', join_request: 'join_requests',
  join_approved: 'join_requests', join_rejected: 'join_requests', community_member: 'community', community_announcement: 'community',
  event_reminder: 'reminders', event_cancelled: 'reminders', message: 'messages', follow: 'follows',
}

async function accessToken(): Promise<{ token: string; projectId: string }> {
  const sa = JSON.parse(env('FCM_SERVICE_ACCOUNT_JSON'))
  const now = Math.floor(Date.now() / 1000)
  const enc = (o: unknown) => btoa(JSON.stringify(o)).replace(/=+$/, '').replace(/\+/g, '-').replace(/\//g, '_')
  const unsigned = `${enc({ alg: 'RS256', typ: 'JWT' })}.${enc({ iss: sa.client_email, scope: 'https://www.googleapis.com/auth/firebase.messaging', aud: 'https://oauth2.googleapis.com/token', iat: now, exp: now + 3600 })}`
  const pem = sa.private_key.replace(/-----[^-]+-----|\n/g, '')
  const key = await crypto.subtle.importKey('pkcs8', Uint8Array.from(atob(pem), (c) => c.charCodeAt(0)), { name: 'RSASSA-PKCS1-v1_5', hash: 'SHA-256' }, false, ['sign'])
  const sig = new Uint8Array(await crypto.subtle.sign('RSASSA-PKCS1-v1_5', key, new TextEncoder().encode(unsigned)))
  const jwt = `${unsigned}.${btoa(String.fromCharCode(...sig)).replace(/=+$/, '').replace(/\+/g, '-').replace(/\//g, '_')}`
  const res = await fetch('https://oauth2.googleapis.com/token', { method: 'POST', headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: `grant_type=urn:ietf:params:oauth:grant-type:jwt-bearer&assertion=${jwt}` })
  return { token: (await res.json()).access_token, projectId: sa.project_id }
}

Deno.serve(async (req) => {
  if (req.headers.get('x-webhook-secret') !== env('PUSH_WEBHOOK_SECRET')) return json({ error: 'unauthorized' }, 401)
  const { record } = await req.json()
  if (!record?.user_id) return json({ skipped: 'no_record' })
  const db = admin()
  const { data: prefs } = await db.from('user_preferences').select('notification_settings').eq('user_id', record.user_id).maybeSingle()
  const s = prefs?.notification_settings ?? {}
  const key = TYPE_KEY[record.type]
  if (key && s[key] === false) return json({ skipped: 'disabled_by_user' })
  if (record.is_promotional && s.promotional !== true) return json({ skipped: 'promo_opt_out' })
  const cap = Number(s.daily_push_cap ?? 6)
  if (record.type !== 'message') {
    const { count } = await db.from('notifications').select('id', { count: 'exact', head: true })
      .eq('user_id', record.user_id).not('pushed_at', 'is', null).neq('type', 'message').gte('created_at', new Date(Date.now() - 86400_000).toISOString())
    if ((count ?? 0) >= cap) return json({ skipped: 'daily_cap' })
  }
  const { data: tokens } = await db.from('device_tokens').select('fcm_token').eq('user_id', record.user_id)
  if (!tokens?.length) return json({ skipped: 'no_tokens' })
  const { token, projectId } = await accessToken()
  let sent = 0
  for (const t of tokens) {
    const res = await fetch(`https://fcm.googleapis.com/v1/projects/${projectId}/messages:send`, {
      method: 'POST', headers: { Authorization: `Bearer ${token}`, 'Content-Type': 'application/json' },
      body: JSON.stringify({ message: { token: t.fcm_token,
        notification: { title: record.title, body: record.body ?? '' },
        data: { type: record.type, item_id: record.related_item_id ?? '', item_type: record.related_item_type ?? '', notification_id: record.id },
        android: { priority: record.type === 'message' ? 'HIGH' : 'NORMAL', notification: { channel_id: record.type === 'message' ? 'messages' : 'activity' } } } }),
    })
    if (res.ok) sent++
    else if (res.status === 404 || res.status === 400) await db.from('device_tokens').delete().eq('fcm_token', t.fcm_token) // stale token
  }
  if (sent) await db.from('notifications').update({ pushed_at: new Date().toISOString() }).eq('id', record.id)
  return json({ sent })
})
