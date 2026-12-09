// Permanently deletes the caller's account (auth user → cascades to profile and all owned rows),
// after removing their storage objects. Communities they own are transferred to the longest-standing admin, else removed.
import { admin, caller, handleOptions, json } from '../_shared/util.ts'

Deno.serve(async (req) => {
  const pre = handleOptions(req); if (pre) return pre
  const user = await caller(req)
  if (!user) return json({ error: 'unauthorized' }, 401)
  const { confirm } = await req.json().catch(() => ({}))
  if (confirm !== 'DELETE') return json({ error: 'confirmation_required' }, 400)
  const db = admin()
  const { data: owned } = await db.from('communities').select('id').eq('owner_id', user.id)
  for (const c of owned ?? []) {
    const { data: heir } = await db.from('community_members').select('user_id').eq('community_id', c.id).eq('membership_status', 'active')
      .neq('user_id', user.id).in('role', ['admin', 'moderator']).order('joined_at').limit(1).maybeSingle()
    if (heir) {
      await db.from('communities').update({ owner_id: heir.user_id }).eq('id', c.id)
      await db.from('community_members').update({ role: 'owner' }).match({ community_id: c.id, user_id: heir.user_id })
    } else {
      await db.from('communities').update({ status: 'removed' }).eq('id', c.id)
    }
  }
  for (const bucket of ['avatars', 'covers', 'chat-media']) {
    const { data: files } = await db.storage.from(bucket).list(user.id, { limit: 1000 })
    if (files?.length) await db.storage.from(bucket).remove(files.map((f) => `${user.id}/${f.name}`))
  }
  const { error } = await db.auth.admin.deleteUser(user.id)
  if (error) return json({ error: error.message }, 500)
  return json({ deleted: true })
})
