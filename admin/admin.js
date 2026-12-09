// Nearby admin dashboard. Every number and action goes through admin_* RPCs, which check
// public.admin_users server-side (super_admin / moderator / support_admin).
const cfg = window.NEARBY_ADMIN_CONFIG
const $ = (s) => document.querySelector(s)
const esc = (v) => String(v ?? '').replace(/[&<>"']/g, (c) => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]))
const toast = (m) => { const t = $('#toast'); t.textContent = m; t.classList.remove('hidden'); clearTimeout(t._h); t._h = setTimeout(() => t.classList.add('hidden'), 2600) }
const fmt = (n) => (n ?? '—').toLocaleString?.('en-IN') ?? n
const when = (s) => s ? new Date(s).toLocaleString('en-IN', { dateStyle: 'medium', timeStyle: 'short' }) : '—'

if (!cfg || !cfg.supabaseUrl || cfg.supabaseUrl.includes('YOUR-PROJECT')) {
  $('#notConfigured').classList.remove('hidden')
} else start()

function start() {
  const sb = supabase.createClient(cfg.supabaseUrl, cfg.supabaseAnonKey)
  let role = null

  async function rpc(fn, args) {
    const { data, error } = await sb.rpc(fn, args)
    if (error) { toast(error.message === 'admin_forbidden' ? "Your role can't do that." : error.message); throw error }
    return data
  }

  $('#send').onclick = async () => {
    const email = $('#email').value.trim()
    if (!email) return
    const { error } = await sb.auth.signInWithOtp({ email, options: { emailRedirectTo: location.href, shouldCreateUser: false } })
    $('#loginMsg').textContent = error ? error.message : 'Check your inbox for the sign-in link.'
  }
  $('#logout').onclick = async () => { await sb.auth.signOut(); location.reload() }

  sb.auth.onAuthStateChange(async (_e, session) => {
    if (!session) { $('#shell').classList.add('hidden'); $('#login').classList.remove('hidden'); return }
    role = await rpc('my_admin_role').catch(() => null)
    if (!role) { $('#login').classList.remove('hidden'); $('#loginMsg').textContent = 'This account is not an admin.'; await sb.auth.signOut(); return }
    $('#login').classList.add('hidden'); $('#shell').classList.remove('hidden')
    $('#role').textContent = role.replace('_', ' ')
    renderTabs()
  })

  const TABS = [
    ['overview', 'Overview', ['super_admin', 'moderator', 'support_admin']],
    ['reports', 'Moderation', ['super_admin', 'moderator', 'support_admin']],
    ['users', 'Users', ['super_admin', 'moderator', 'support_admin']],
    ['content', 'Featured', ['super_admin', 'moderator']],
    ['categories', 'Categories', ['super_admin']],
    ['providers', 'Providers', ['super_admin', 'moderator', 'support_admin']],
    ['revenue', 'Revenue', ['super_admin']],
  ]
  let current = 'overview'
  function renderTabs() {
    $('#tabs').innerHTML = TABS.filter((t) => t[2].includes(role)).map(([k, l]) => `<button data-k="${k}" class="${k === current ? 'on' : ''}">${l}</button>`).join('')
    $('#tabs').querySelectorAll('button').forEach((b) => (b.onclick = () => { current = b.dataset.k; renderTabs() }))
    VIEWS[current]()
  }
  const view = (html) => ($('#view').innerHTML = html)

  const VIEWS = {
    async overview() {
      view('<div class="empty">Loading…</div>')
      const m = await rpc('admin_metrics')
      const max = Math.max(1, ...m.dau_series.map((d) => d.users))
      const stat = (v, l) => `<div class="card stat"><div class="v">${fmt(v)}</div><div class="l">${l}</div></div>`
      view(`<h2>Overview</h2><div class="grid">
        ${stat(m.total_users, 'Registered users')}${stat(m.dau, 'Daily active')}${stat(m.mau, 'Monthly active')}
        ${stat(m.total_events, 'Events (Nearby)')}${stat(m.external_events, 'Events (licensed APIs)')}${stat(m.total_activities, 'Activities')}
        ${stat(m.total_communities, 'Communities')}${stat(m.event_registrations, 'Event registrations')}${stat(m.open_reports, 'Open reports')}
        ${stat(m.banned_users, 'Banned users')}${stat(m.active_subscriptions, 'Active subscriptions')}${stat('₹' + fmt(Math.round(m.mrr_estimate)), 'MRR (est.)')}
      </div>
      <div class="card"><b>Daily active users · 30 days</b><div class="spark">${m.dau_series.map((d) => `<i title="${d.day}: ${d.users}" style="height:${(d.users / max) * 100}%"></i>`).join('') || '<span class="muted">No activity yet</span>'}</div></div>
      <div class="grid">${stat((m.retention.d1 ?? '—') + '%', 'Day 1 retention')}${stat((m.retention.d7 ?? '—') + '%', 'Day 7 retention')}${stat((m.retention.d30 ?? '—') + '%', 'Day 30 retention')}
        ${stat(`${m.referrals.qualified}/${m.referrals.total}`, 'Referrals qualified')}</div>
      <p class="muted small">Engagement funnels (event views → joins, premium conversion) live in Firebase Analytics; see docs/ANALYTICS.md.</p>`)
    },

    async reports() {
      const status = VIEWS._status || 'open'
      const list = await rpc('admin_reports', { p_status: status })
      const canAct = role !== 'support_admin'
      view(`<div class="row"><h2 style="flex:1">Moderation</h2>
        <select id="st">${['open', 'reviewing', 'actioned', 'dismissed'].map((s) => `<option ${s === status ? 'selected' : ''}>${s}</option>`).join('')}</select></div>
        ${list.length === 0 ? '<div class="card empty">No reports in this state. 🎉</div>' : `<table><thead><tr><th>Reported</th><th>Reason</th><th>Content</th><th>By</th><th></th></tr></thead><tbody>
        ${list.map((r) => `<tr><td data-l="Type"><span class="tag">${esc(r.content_type)}</span> ${esc(r.reported_name || '')} ${r.report_count > 1 ? `<span class="tag bad">${r.report_count} reports</span>` : ''}</td>
          <td data-l="Reason"><span class="tag warn">${esc(r.reason)}</span><div class="muted small">${esc(r.details || '')}</div></td>
          <td data-l="Content">${esc(r.content_preview || '—')}<div class="muted small">${when(r.created_at)}</div></td>
          <td data-l="Reporter">${esc(r.reporter_name)}</td>
          <td>${canAct && status === 'open' ? `<div class="row"><button class="danger" data-a="remove_content" data-id="${r.id}">Remove</button>
            ${r.reported_user_id ? `<button class="danger" data-ban="${r.reported_user_id}" data-id="${r.id}">Ban user</button>` : ''}
            <button data-a="dismiss" data-id="${r.id}">Dismiss</button></div>` : ''}</td></tr>`).join('')}</tbody></table>`}`)
      $('#st').onchange = (e) => { VIEWS._status = e.target.value; VIEWS.reports() }
      document.querySelectorAll('[data-a]').forEach((b) => (b.onclick = async () => {
        await rpc('admin_resolve_report', { p_report: b.dataset.id, p_action: b.dataset.a, p_note: null }); toast('Done'); VIEWS.reports()
      }))
      document.querySelectorAll('[data-ban]').forEach((b) => (b.onclick = async () => {
        const reason = prompt('Reason for the ban (shown in the audit log):'); if (!reason) return
        const days = prompt('Ban length in days (leave empty for permanent):')
        await rpc('admin_ban_user', { p_user: b.dataset.ban, p_reason: reason, p_days: days ? Number(days) : null })
        await rpc('admin_resolve_report', { p_report: b.dataset.id, p_action: 'ban_user', p_note: reason }); toast('User banned'); VIEWS.reports()
      }))
    },

    async users() {
      const q = VIEWS._uq || ''
      const [list, banned] = await Promise.all([rpc('admin_search_content', { p_type: 'user', p_query: q, p_limit: 40 }), rpc('admin_banned', { p_limit: 100 })])
      const bannedIds = new Set(banned.map((b) => b.user_id))
      view(`<h2>Users</h2><input id="uq" placeholder="Search name or username" value="${esc(q)}" />
        <table><thead><tr><th>User</th><th>City</th><th>Joined</th><th></th></tr></thead><tbody>
        ${list.map((u) => `<tr><td data-l="User"><b>${esc(u.title)}</b> <span class="muted">@${esc(u.username)}</span> ${u.is_verified ? '<span class="tag ok">verified</span>' : ''} ${bannedIds.has(u.id) ? '<span class="tag bad">banned</span>' : ''}</td>
          <td data-l="City">${esc(u.city || '—')}</td><td data-l="Joined">${when(u.created_at)}</td>
          <td><div class="row">${role !== 'moderator' ? `<button data-v="${u.id}" data-on="${!u.is_verified}">${u.is_verified ? 'Unverify' : 'Verify'}</button>` : ''}
          ${role !== 'support_admin' ? (bannedIds.has(u.id) ? `<button data-unban="${u.id}">Unban</button>` : `<button class="danger" data-ban="${u.id}">Ban</button>`) : ''}</div></td></tr>`).join('')}
        </tbody></table>
        <h2>Banned (${banned.length})</h2>${banned.length ? `<table><tbody>${banned.map((b) => `<tr><td><b>${esc(b.full_name)}</b> @${esc(b.username)}</td><td data-l="Reason">${esc(b.reason)}</td><td data-l="Until">${b.banned_until ? when(b.banned_until) : 'Permanent'}</td></tr>`).join('')}</tbody></table>` : '<div class="card empty">No one is banned.</div>'}`)
      let t; $('#uq').oninput = (e) => { clearTimeout(t); t = setTimeout(() => { VIEWS._uq = e.target.value; VIEWS.users() }, 350) }
      document.querySelectorAll('[data-v]').forEach((b) => (b.onclick = async () => { await rpc('admin_verify_user', { p_user: b.dataset.v, p_verified: b.dataset.on === 'true' }); VIEWS.users() }))
      document.querySelectorAll('[data-unban]').forEach((b) => (b.onclick = async () => { await rpc('admin_unban_user', { p_user: b.dataset.unban }); VIEWS.users() }))
      document.querySelectorAll('[data-ban]').forEach((b) => (b.onclick = async () => {
        const reason = prompt('Reason for the ban:'); if (!reason) return
        await rpc('admin_ban_user', { p_user: b.dataset.ban, p_reason: reason, p_days: null }); toast('Banned'); VIEWS.users()
      }))
    },

    async content() {
      const type = VIEWS._ct || 'event', q = VIEWS._cq || ''
      const list = await rpc('admin_search_content', { p_type: type, p_query: q, p_limit: 40 })
      view(`<h2>Featured & sponsored</h2><div class="row"><select id="ct"><option value="event" ${type === 'event' ? 'selected' : ''}>Events</option><option value="community" ${type === 'community' ? 'selected' : ''}>Communities</option></select>
        <input id="cq" placeholder="Search" value="${esc(q)}" style="flex:1" /></div>
        <p class="muted small">Sponsored items are always labelled "Sponsored" in the app.</p>
        <table><tbody>${list.map((x) => `<tr><td><b>${esc(x.title)}</b><div class="muted small">${esc(x.city || '')} ${x.start_time ? '· ' + when(x.start_time) : ''} · ${esc(x.status)} ${x.source && x.source !== 'nearby' ? '· ' + esc(x.source) : ''}</div></td>
          <td><div class="row"><button data-f="${x.id}" data-on="${!x.is_featured}" class="${x.is_featured ? 'primary' : ''}">${x.is_featured ? '★ Featured' : 'Feature'}</button>
          ${type === 'event' ? `<button data-s="${x.id}" data-on="${!x.is_sponsored}" data-feat="${x.is_featured}">${x.is_sponsored ? 'Sponsored ✓' : 'Mark sponsored'}</button>` : ''}</div></td></tr>`).join('') || '<tr><td class="empty">Nothing found</td></tr>'}</tbody></table>`)
      $('#ct').onchange = (e) => { VIEWS._ct = e.target.value; VIEWS.content() }
      let t; $('#cq').oninput = (e) => { clearTimeout(t); t = setTimeout(() => { VIEWS._cq = e.target.value; VIEWS.content() }, 350) }
      document.querySelectorAll('[data-f]').forEach((b) => (b.onclick = async () => { await rpc('admin_set_featured', { p_type: type, p_id: b.dataset.f, p_featured: b.dataset.on === 'true', p_sponsored: null }); VIEWS.content() }))
      document.querySelectorAll('[data-s]').forEach((b) => (b.onclick = async () => { await rpc('admin_set_featured', { p_type: 'event', p_id: b.dataset.s, p_featured: b.dataset.feat === 'true', p_sponsored: b.dataset.on === 'true' }); VIEWS.content() }))
    },

    async categories() {
      const { data: cats } = await sb.from('categories').select('*').order('sort_order')
      view(`<h2>Categories</h2><table><thead><tr><th>Slug</th><th>Label</th><th>Parent</th><th>Order</th><th>Active</th><th></th></tr></thead><tbody>
        ${[...(cats || []), { slug: '', label: '', parent_slug: '', icon: 'sparkles', sort_order: 999, is_active: true, _new: true }].map((c, i) => `<tr data-i="${i}">
          <td data-l="Slug"><input value="${esc(c.slug)}" ${c._new ? '' : 'disabled'} class="slug" placeholder="new-slug" /></td>
          <td data-l="Label"><input value="${esc(c.label)}" class="label" /></td><td data-l="Parent"><input value="${esc(c.parent_slug || '')}" class="parent" /></td>
          <td data-l="Order"><input type="number" value="${c.sort_order}" class="order" /></td>
          <td data-l="Active"><input type="checkbox" ${c.is_active ? 'checked' : ''} class="active" style="width:auto" /></td>
          <td><button class="save ${c._new ? 'primary' : ''}">${c._new ? 'Add' : 'Save'}</button></td></tr>`).join('')}</tbody></table>`)
      document.querySelectorAll('tr[data-i] .save').forEach((b) => (b.onclick = async () => {
        const r = b.closest('tr'), v = (s) => r.querySelector(s)
        await rpc('admin_upsert_category', { p_slug: v('.slug').value.trim(), p_label: v('.label').value.trim(), p_parent: v('.parent').value.trim(), p_icon: 'sparkles',
          p_sort: Number(v('.order').value), p_active: v('.active').checked }); toast('Saved'); VIEWS.categories()
      }))
    },

    async providers() {
      const list = await rpc('admin_provider_health')
      view(`<h2>External API providers</h2>${list.map((p) => `<div class="card"><div class="row"><b style="flex:1">${esc(p.display_name)}</b>
          <span class="tag ${p.errors_24h ? 'bad' : p.last_success_at ? 'ok' : 'warn'}">${p.errors_24h ? p.errors_24h + ' errors / 24h' : p.last_success_at ? 'Healthy' : 'No runs yet'}</span>
          ${role === 'super_admin' ? `<button data-p="${p.id}" data-on="${!p.is_enabled}">${p.is_enabled ? 'Disable' : 'Enable'}</button>` : ''}</div>
          <div class="grid" style="margin-top:10px">
            <div><div class="muted small">Runs (24h)</div><b>${fmt(p.runs_24h)}</b></div><div><div class="muted small">Inserted (24h)</div><b>${fmt(p.inserted_24h)}</b></div>
            <div><div class="muted small">Upcoming events</div><b>${fmt(p.upcoming_events)}</b></div><div><div class="muted small">Unsupported areas</div><b>${fmt(p.unsupported_cells)}</b></div>
            <div><div class="muted small">Daily quota</div><b>${fmt(p.daily_quota)}</b></div><div><div class="muted small">Last success</div><b>${when(p.last_success_at)}</b></div></div>
          ${p.last_error ? `<p class="small" style="color:var(--bad)">Last error: ${esc(p.last_error)}</p>` : ''}</div>`).join('') || '<div class="card empty">No providers registered.</div>'}`)
      document.querySelectorAll('[data-p]').forEach((b) => (b.onclick = async () => { await rpc('admin_set_provider', { p_id: b.dataset.p, p_enabled: b.dataset.on === 'true' }); VIEWS.providers() }))
    },

    async revenue() {
      const r = await rpc('admin_revenue')
      view(`<h2>Revenue & subscriptions</h2><div class="grid">
        <div class="card stat"><div class="v">${fmt(r.new_30d)}</div><div class="l">New subscriptions (30d)</div></div>
        <div class="card stat"><div class="v">${fmt(r.churned_30d)}</div><div class="l">Cancelled / expired (30d)</div></div>
        <div class="card stat"><div class="v">${r.premium_conversion_pct ?? 0}%</div><div class="l">Premium conversion</div></div></div>
        <table><thead><tr><th>Product</th><th>Status</th><th>Count</th><th>Gross</th></tr></thead><tbody>${r.by_product.map((p) => `<tr><td data-l="Product">${esc(p.product_id)}</td><td data-l="Status">${esc(p.status)}</td><td data-l="Count">${fmt(p.n)}</td><td data-l="Gross">${fmt(p.gross)}</td></tr>`).join('') || '<tr><td class="empty">No subscriptions yet</td></tr>'}</tbody></table>
        <h2>Regional pricing</h2><p class="muted small">Test prices — adjust per region. Play Console prices must be updated to match.</p>
        <table><tbody>${r.pricing.map((p) => `<tr data-r="${esc(p.region)}"><td data-l="Region"><b>${esc(p.region)}</b></td><td data-l="Currency"><input class="cur" value="${esc(p.currency)}" /></td>
          <td data-l="Monthly"><input class="m" type="number" value="${p.monthly_price}" /></td><td data-l="Annual"><input class="a" type="number" value="${p.annual_price}" /></td>
          <td data-l="Note"><input class="n" value="${esc(p.note || '')}" /></td><td><button class="save">Save</button></td></tr>`).join('')}</tbody></table>`)
      document.querySelectorAll('tr[data-r] .save').forEach((b) => (b.onclick = async () => {
        const row = b.closest('tr'), v = (s) => row.querySelector(s).value
        await rpc('admin_set_pricing', { p_region: row.dataset.r, p_currency: v('.cur'), p_monthly: Number(v('.m')), p_annual: Number(v('.a')), p_note: v('.n') }); toast('Pricing saved')
      }))
    },
  }
}
