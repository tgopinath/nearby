-- Nearby — admin & moderation RPCs. Every function checks the caller's admin role server-side.

grant execute on function public.admin_role_of(uuid) to authenticated;

create or replace function public.require_admin(p_roles public.admin_role[] default array['super_admin','moderator','support_admin']::public.admin_role[])
returns uuid language plpgsql stable security definer set search_path = public as $$
declare r public.admin_role := public.admin_role_of(auth.uid());
begin
  if r is null or not (r = any(p_roles)) then raise exception 'admin_forbidden' using errcode = 'P0403'; end if;
  return auth.uid();
end $$;

create or replace function public.admin_log(p_action text, p_type text, p_id uuid, p_details jsonb default null)
returns void language sql security definer set search_path = public as $$
  insert into public.admin_audit_log (admin_id, action, target_type, target_id, details) values (auth.uid(), p_action, p_type, p_id, p_details)
$$;

create or replace function public.admin_metrics() returns jsonb
language plpgsql stable security definer set search_path = public as $$
begin
  perform public.require_admin();
  return jsonb_build_object(
    'total_users', (select count(*) from public.profiles),
    'dau', (select count(*) from public.daily_activity where day = current_date),
    'mau', (select count(distinct user_id) from public.daily_activity where day > current_date - 30),
    'total_events', (select count(*) from public.events where source = 'nearby'),
    'external_events', (select count(*) from public.events where source <> 'nearby'),
    'total_activities', (select count(*) from public.activities),
    'total_communities', (select count(*) from public.communities),
    'event_registrations', (select count(*) from public.event_attendees where status = 'going'),
    'open_reports', (select count(*) from public.reports where status in ('open','reviewing')),
    'banned_users', (select count(*) from public.banned_users where banned_until is null or banned_until > now()),
    'active_subscriptions', (select count(*) from public.subscriptions where status in ('active','grace') and coalesce(expires_at, 'infinity') > now()),
    'mrr_estimate', (select coalesce(sum(case when product_id like '%annual%' then price_micros / 12.0 else price_micros end) / 1e6, 0)
                     from public.subscriptions where status in ('active','grace') and coalesce(expires_at, 'infinity') > now()),
    'retention', (select jsonb_build_object(
        'd1', public.retention_rate(1), 'd7', public.retention_rate(7), 'd30', public.retention_rate(30))),
    'dau_series', (select coalesce(jsonb_agg(jsonb_build_object('day', d, 'users', n) order by d), '[]') from (
        select day d, count(*) n from public.daily_activity where day > current_date - 30 group by day) s),
    'referrals', (select jsonb_build_object('total', count(*), 'qualified', count(*) filter (where status in ('qualified','rewarded')))
                  from public.referrals));
end $$;

-- share of users who signed up N days ago (cohort = signup day) and were active on day N
create or replace function public.retention_rate(n int) returns numeric
language sql stable security definer set search_path = public as $$
  with cohort as (select id, created_at::date d from public.profiles where created_at::date between current_date - n - 30 and current_date - n)
  select case when count(*) = 0 then null else round(100.0 * count(*) filter (where exists (
      select 1 from public.daily_activity a where a.user_id = cohort.id and a.day = cohort.d + n)) / count(*), 1) end
  from cohort
$$;

create or replace function public.admin_reports(p_status public.report_status default 'open', p_limit int default 50, p_offset int default 0)
returns jsonb language plpgsql stable security definer set search_path = public as $$
begin
  perform public.require_admin();
  return (select coalesce(jsonb_agg(x order by x.created_at), '[]') from (
    select r.*, rp.full_name as reporter_name, ru.full_name as reported_name, ru.username as reported_username,
      (select count(*) from public.reports r2 where r2.content_id = r.content_id) as report_count,
      case r.content_type
        when 'event' then (select title from public.events where id = r.content_id)
        when 'activity' then (select title from public.activities where id = r.content_id)
        when 'community' then (select name from public.communities where id = r.content_id)
        when 'post' then (select left(content, 200) from public.community_posts where id = r.content_id)
        when 'message' then '[message content hidden — open thread with support role]'
        else null end as content_preview
    from public.reports r join public.profiles rp on rp.id = r.reporter_id
    left join public.profiles ru on ru.id = r.reported_user_id
    where r.status = p_status order by r.created_at limit p_limit offset p_offset) x);
end $$;

create or replace function public.admin_resolve_report(p_report uuid, p_action text, p_note text default null)
returns void language plpgsql security definer set search_path = public as $$
declare r public.reports;
begin
  perform public.require_admin(array['super_admin','moderator']::public.admin_role[]);
  select * into r from public.reports where id = p_report for update;
  if p_action = 'remove_content' then
    case r.content_type
      when 'event' then update public.events set status = 'removed' where id = r.content_id;
      when 'activity' then update public.activities set status = 'removed' where id = r.content_id;
      when 'community' then update public.communities set status = 'removed' where id = r.content_id;
      when 'post' then update public.community_posts set status = 'removed' where id = r.content_id;
      when 'message' then update public.messages set is_deleted = true, content = null, media_url = null where id = r.content_id;
      else null;
    end case;
  end if;
  update public.reports set status = case when p_action = 'dismiss' then 'dismissed'::public.report_status else 'actioned' end,
    handled_by = auth.uid(), handled_at = now()
  where content_id = r.content_id and content_type = r.content_type and status in ('open','reviewing');
  perform public.admin_log('resolve_report:' || p_action, r.content_type, r.content_id, jsonb_build_object('note', p_note, 'report', p_report));
end $$;

create or replace function public.admin_ban_user(p_user uuid, p_reason text, p_days int default null)
returns void language plpgsql security definer set search_path = public as $$
begin
  perform public.require_admin(array['super_admin','moderator']::public.admin_role[]);
  if exists (select 1 from public.admin_users where user_id = p_user) then raise exception 'cannot_ban_admin'; end if;
  insert into public.banned_users (user_id, reason, banned_by, banned_until)
  values (p_user, p_reason, auth.uid(), case when p_days is null then null else now() + make_interval(days => p_days) end)
  on conflict (user_id) do update set reason = excluded.reason, banned_by = excluded.banned_by, banned_until = excluded.banned_until, created_at = now();
  delete from public.device_tokens where user_id = p_user;
  perform public.admin_log('ban_user', 'user', p_user, jsonb_build_object('reason', p_reason, 'days', p_days));
end $$;

create or replace function public.admin_unban_user(p_user uuid) returns void
language plpgsql security definer set search_path = public as $$
begin
  perform public.require_admin(array['super_admin','moderator']::public.admin_role[]);
  delete from public.banned_users where user_id = p_user;
  perform public.admin_log('unban_user', 'user', p_user);
end $$;

create or replace function public.admin_banned(p_limit int default 100) returns jsonb
language plpgsql stable security definer set search_path = public as $$
begin
  perform public.require_admin();
  return (select coalesce(jsonb_agg(x), '[]') from (select b.*, p.full_name, p.username from public.banned_users b join public.profiles p on p.id = b.user_id order by b.created_at desc limit p_limit) x);
end $$;

create or replace function public.admin_set_featured(p_type text, p_id uuid, p_featured boolean, p_sponsored boolean default null)
returns void language plpgsql security definer set search_path = public as $$
begin
  perform public.require_admin(array['super_admin','moderator']::public.admin_role[]);
  if p_type = 'event' then
    update public.events set is_featured = p_featured, is_sponsored = coalesce(p_sponsored, is_sponsored) where id = p_id;
  elsif p_type = 'community' then
    update public.communities set is_featured = p_featured where id = p_id;
  end if;
  perform public.admin_log('set_featured', p_type, p_id, jsonb_build_object('featured', p_featured, 'sponsored', p_sponsored));
end $$;

create or replace function public.admin_search_content(p_type text, p_query text, p_limit int default 30) returns jsonb
language plpgsql stable security definer set search_path = public as $$
begin
  perform public.require_admin();
  if p_type = 'event' then
    return (select coalesce(jsonb_agg(x), '[]') from (select id, title, city, start_time, status, source, is_featured, is_sponsored, going_count
      from public.events where p_query = '' or title ilike '%' || p_query || '%' order by created_at desc limit p_limit) x);
  elsif p_type = 'community' then
    return (select coalesce(jsonb_agg(x), '[]') from (select id, name as title, city, status, is_featured, member_count
      from public.communities where p_query = '' or name ilike '%' || p_query || '%' order by created_at desc limit p_limit) x);
  else
    return (select coalesce(jsonb_agg(x), '[]') from (select id, full_name as title, username, city, created_at, is_verified
      from public.profiles where p_query = '' or full_name ilike '%' || p_query || '%' or username::text ilike '%' || p_query || '%' order by created_at desc limit p_limit) x);
  end if;
end $$;

create or replace function public.admin_upsert_category(p_slug text, p_label text, p_parent text, p_icon text, p_sort int, p_active boolean)
returns void language plpgsql security definer set search_path = public as $$
begin
  perform public.require_admin(array['super_admin']::public.admin_role[]);
  insert into public.categories (slug, label, parent_slug, icon, sort_order, is_active) values (p_slug, p_label, nullif(p_parent, ''), p_icon, p_sort, p_active)
  on conflict (slug) do update set label = excluded.label, parent_slug = excluded.parent_slug, icon = excluded.icon, sort_order = excluded.sort_order, is_active = excluded.is_active;
  perform public.admin_log('upsert_category', 'category', null, jsonb_build_object('slug', p_slug));
end $$;

create or replace function public.admin_verify_user(p_user uuid, p_verified boolean) returns void
language plpgsql security definer set search_path = public as $$
begin
  perform public.require_admin(array['super_admin','support_admin']::public.admin_role[]);
  update public.profiles set is_verified = p_verified where id = p_user;
  perform public.admin_log('verify_user', 'user', p_user, jsonb_build_object('verified', p_verified));
end $$;

create or replace function public.admin_provider_health() returns jsonb
language plpgsql stable security definer set search_path = public as $$
begin
  perform public.require_admin();
  return (select coalesce(jsonb_agg(x), '[]') from (
    select p.id, p.display_name, p.is_enabled, p.daily_quota, p.last_success_at, p.last_error,
      (select count(*) from public.provider_runs r where r.provider_id = p.id and r.created_at > now() - interval '24 hours') as runs_24h,
      (select count(*) from public.provider_runs r where r.provider_id = p.id and r.error is not null and r.created_at > now() - interval '24 hours') as errors_24h,
      (select coalesce(sum(inserted), 0) from public.provider_runs r where r.provider_id = p.id and r.created_at > now() - interval '24 hours') as inserted_24h,
      (select count(*) from public.events e where e.source = p.id and e.start_time > now()) as upcoming_events,
      (select count(*) from public.provider_coverage c where c.provider_id = p.id and c.unsupported_until > now()) as unsupported_cells
    from public.external_providers p where p.id <> 'nearby' order by p.id) x);
end $$;

create or replace function public.admin_set_provider(p_id text, p_enabled boolean) returns void
language plpgsql security definer set search_path = public as $$
begin
  perform public.require_admin(array['super_admin']::public.admin_role[]);
  update public.external_providers set is_enabled = p_enabled, updated_at = now() where id = p_id;
  perform public.admin_log('set_provider', 'provider', null, jsonb_build_object('id', p_id, 'enabled', p_enabled));
end $$;

create or replace function public.admin_revenue() returns jsonb
language plpgsql stable security definer set search_path = public as $$
begin
  perform public.require_admin(array['super_admin']::public.admin_role[]);
  return jsonb_build_object(
    'by_product', (select coalesce(jsonb_agg(x), '[]') from (select product_id, status, count(*) n, sum(price_micros) / 1e6 as gross
        from public.subscriptions group by product_id, status order by product_id) x),
    'new_30d', (select count(*) from public.subscriptions where started_at > now() - interval '30 days' and provider <> 'referral'),
    'churned_30d', (select count(*) from public.subscriptions where status in ('cancelled','expired') and updated_at > now() - interval '30 days'),
    'premium_conversion_pct', (select round(100.0 * count(*) filter (where is_premium) / nullif(count(*), 0), 2) from public.profiles),
    'pricing', (select coalesce(jsonb_agg(to_jsonb(r)), '[]') from public.regional_pricing r));
end $$;

create or replace function public.admin_set_pricing(p_region text, p_currency text, p_monthly numeric, p_annual numeric, p_note text)
returns void language plpgsql security definer set search_path = public as $$
begin
  perform public.require_admin(array['super_admin']::public.admin_role[]);
  insert into public.regional_pricing values (upper(p_region), upper(p_currency), p_monthly, p_annual, p_note)
  on conflict (region) do update set currency = excluded.currency, monthly_price = excluded.monthly_price, annual_price = excluded.annual_price, note = excluded.note;
  perform public.admin_log('set_pricing', 'pricing', null, jsonb_build_object('region', p_region));
end $$;

grant execute on function public.require_admin, public.admin_metrics, public.retention_rate, public.admin_reports, public.admin_resolve_report,
  public.admin_ban_user, public.admin_unban_user, public.admin_banned, public.admin_set_featured, public.admin_search_content,
  public.admin_upsert_category, public.admin_verify_user, public.admin_provider_health, public.admin_set_provider,
  public.admin_revenue, public.admin_set_pricing to authenticated;

-- Realtime: publish the tables clients subscribe to (RLS still applies to every change event).
alter publication supabase_realtime add table public.messages, public.notifications, public.conversation_members;

-- The dashboard asks only for the caller's own role (no lookup of other users' roles).
create or replace function public.my_admin_role() returns public.admin_role
language sql stable security definer set search_path = public as $$ select role from public.admin_users where user_id = auth.uid() $$;
grant execute on function public.my_admin_role() to authenticated;
