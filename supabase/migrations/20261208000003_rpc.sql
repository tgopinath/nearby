-- Nearby — RPCs, triggers and business rules.
-- Security definer functions re-check auth.uid() themselves; never trust a user id from the client.

-- ================================================================= utilities
create or replace function public.round_km(meters double precision) returns numeric
language sql immutable as $$
  -- Coarse distance shown to users: 0.5 km steps, never below 0.5 (no precise positions leak).
  select greatest(0.5, round((meters / 1000.0)::numeric * 2) / 2)
$$;

create or replace function public.hit_rate_limit(p_bucket text, p_max_hits int, p_window_seconds int)
returns void language plpgsql security definer set search_path = public as $$
declare w timestamptz := to_timestamp(floor(extract(epoch from now()) / p_window_seconds) * p_window_seconds); n int;
begin
  if auth.uid() is null then raise exception 'not_authenticated' using errcode = '28000'; end if;
  insert into public.rate_limits as rl (user_id, bucket, window_start, hits) values (auth.uid(), p_bucket, w, 1)
  on conflict (user_id, bucket, window_start) do update set hits = rl.hits + 1 returning rl.hits into n;
  if n > p_max_hits then raise exception 'rate_limited:%', p_bucket using errcode = 'P0429'; end if;
end $$;

create or replace function public.require_user() returns uuid
language plpgsql stable security definer set search_path = public as $$
declare uid uuid := auth.uid();
begin
  if uid is null then raise exception 'not_authenticated' using errcode = '28000'; end if;
  if exists (select 1 from public.banned_users b where b.user_id = uid and (b.banned_until is null or b.banned_until > now())) then
    raise exception 'account_banned' using errcode = 'P0403';
  end if;
  return uid;
end $$;

create or replace function public.notify(p_user uuid, p_type text, p_title text, p_body text,
  p_item uuid default null, p_item_type text default null, p_actor uuid default null, p_promo boolean default false)
returns void language plpgsql security definer set search_path = public as $$
declare settings jsonb; key text;
begin
  if p_user is null or p_user = p_actor then return; end if;
  if p_actor is not null and public.is_blocked_between(p_user, p_actor) then return; end if;
  select notification_settings into settings from public.user_preferences where user_id = p_user;
  key := case p_type
    when 'nearby_event' then 'nearby_events' when 'event_invite' then 'invitations' when 'activity_invite' then 'invitations'
    when 'join_request' then 'join_requests' when 'join_approved' then 'join_requests' when 'join_rejected' then 'join_requests'
    when 'community_member' then 'community' when 'community_announcement' then 'community'
    when 'event_reminder' then 'reminders' when 'event_cancelled' then 'reminders'
    when 'message' then 'messages' when 'follow' then 'follows' else null end;
  if p_promo and not coalesce((settings->>'promotional')::boolean, false) then return; end if;
  -- the in-app row is always written for transactional types; the push function checks the toggle again
  insert into public.notifications (user_id, type, title, body, related_item_id, related_item_type, actor_id, is_promotional)
  values (p_user, p_type, p_title, p_body, p_item, p_item_type, p_actor, p_promo);
end $$;

-- ================================================================= profile lifecycle
create or replace function public.complete_profile(p_username text, p_full_name text, p_dob date, p_city text,
  p_area text, p_bio text, p_interests jsonb, p_avatar_url text, p_referral_code text default null)
returns public.profiles language plpgsql security definer set search_path = public as $$
declare uid uuid := auth.uid(); rec public.profiles; ref_owner uuid;
begin
  if uid is null then raise exception 'not_authenticated'; end if;
  if p_dob > current_date - interval '18 years' then raise exception 'must_be_18' using errcode = 'P0422'; end if;
  insert into public.profiles (id, username, full_name, city, area, bio, interests, avatar_url)
  values (uid, p_username, p_full_name, p_city, p_area, p_bio, coalesce(p_interests, '[]'), p_avatar_url)
  on conflict (id) do update set username = excluded.username, full_name = excluded.full_name, city = excluded.city,
    area = excluded.area, bio = excluded.bio, interests = excluded.interests, avatar_url = coalesce(excluded.avatar_url, profiles.avatar_url)
  returning * into rec;
  insert into public.profile_private (user_id, date_of_birth, phone)
  values (uid, p_dob, (select phone from auth.users where id = uid))
  on conflict (user_id) do update set date_of_birth = excluded.date_of_birth;
  insert into public.user_preferences (user_id, selected_interests, preferred_city)
  values (uid, coalesce(p_interests, '[]'), p_city)
  on conflict (user_id) do update set selected_interests = excluded.selected_interests, preferred_city = excluded.preferred_city;
  if p_referral_code is not null then
    select id into ref_owner from public.profiles where referral_code = p_referral_code and id <> uid;
    if ref_owner is not null then
      insert into public.referrals (referrer_id, referred_id) values (ref_owner, uid) on conflict (referred_id) do nothing;
    end if;
  end if;
  return rec;
exception when unique_violation then
  raise exception 'username_taken' using errcode = 'P0409';
end $$;

create or replace function public.username_available(p_username text) returns boolean
language sql stable security definer set search_path = public as $$
  select p_username ~ '^[a-zA-Z0-9_.]{3,24}$' and not exists (select 1 from public.profiles where username = p_username::extensions.citext and id <> coalesce(auth.uid(), '00000000-0000-0000-0000-000000000000'))
$$;

create or replace function public.touch_daily_activity() returns void
language sql security definer set search_path = public as $$
  insert into public.daily_activity (user_id) select auth.uid() where auth.uid() is not null on conflict do nothing
$$;

-- ================================================================= discovery feeds
-- Every feed is radius-bounded (ST_DWithin on a GiST index) and paginated.
create or replace function public.discover_events(
  p_lat double precision, p_lng double precision, p_radius_km int default 10,
  p_categories text[] default null, p_from timestamptz default now(), p_to timestamptz default null,
  p_price text default 'any', p_family_only boolean default false, p_sort text default 'soonest',
  p_community uuid default null, p_limit int default 20, p_offset int default 0)
returns table (
  id uuid, title text, category text, cover_image text, venue_name text, city text,
  latitude double precision, longitude double precision, start_time timestamptz, end_time timestamptz,
  price numeric, currency text, capacity int, going_count int, interested_count int,
  source text, external_url text, is_sponsored boolean, is_featured boolean, status text,
  organizer_id uuid, organizer_name text, organizer_username text, organizer_avatar text, organizer_verified boolean,
  distance_km numeric, my_rsvp text, is_saved boolean, friends_going int, score double precision)
language sql stable security definer set search_path = public, extensions as $$
  with me as (select public.make_point(p_lat, p_lng) as pt, auth.uid() as uid)
  select e.id, e.title, e.category, e.cover_image, e.venue_name, e.city, e.latitude, e.longitude, e.start_time, e.end_time,
    e.price, e.currency::text, e.capacity, e.going_count, e.interested_count, e.source, e.external_url, e.is_sponsored, e.is_featured, e.status::text,
    e.organizer_id, o.full_name, o.username::text, o.avatar_url, coalesce(o.is_verified, false),
    public.round_km(st_distance(e.location, me.pt)),
    (select a.status::text from public.event_attendees a where a.event_id = e.id and a.user_id = me.uid),
    exists (select 1 from public.saved_items s where s.user_id = me.uid and s.item_type = 'event' and s.item_id = e.id),
    (select count(*)::int from public.event_attendees a join public.follows f on f.following_id = a.user_id and f.follower_id = me.uid
       where a.event_id = e.id and a.status = 'going'),
    (e.going_count * 3 + e.interested_count + e.save_count * 2 + e.view_count * 0.05)
      / power(extract(epoch from (now() - e.created_at)) / 3600 + 2, 1.2)
  from public.events e cross join me
  left join public.profiles o on o.id = e.organizer_id
  where e.status = 'published' and e.visibility = 'public'
    and st_dwithin(e.location, me.pt, p_radius_km * 1000)
    and coalesce(e.end_time, e.start_time + interval '3 hours') >= p_from
    and (p_to is null or e.start_time < p_to)
    and (p_categories is null or e.category = any(p_categories)
         or e.category in (select slug from public.categories where parent_slug = any(p_categories)))
    and (p_price = 'any' or (p_price = 'free' and e.price = 0) or (p_price = 'paid' and e.price > 0))
    and (not p_family_only or e.is_family_friendly)
    and (p_community is null or e.community_id = p_community)
    and (e.organizer_id is null or not public.is_blocked_between(e.organizer_id, me.uid))
  order by
    case when p_sort = 'distance' then st_distance(e.location, me.pt) end asc,
    case when p_sort = 'popular' then (e.going_count * 3 + e.interested_count + e.save_count * 2) end desc,
    case when p_sort = 'trending' then (e.going_count * 3 + e.interested_count + e.save_count * 2 + e.view_count * 0.05)
      / power(extract(epoch from (now() - e.created_at)) / 3600 + 2, 1.2) end desc,
    e.start_time asc, e.id
  limit least(p_limit, 50) offset p_offset
$$;

create or replace function public.discover_activities(
  p_lat double precision, p_lng double precision, p_radius_km int default 10,
  p_categories text[] default null, p_from timestamptz default now(), p_to timestamptz default null,
  p_needs_people boolean default false, p_price text default 'any', p_sort text default 'soonest',
  p_community uuid default null, p_limit int default 20, p_offset int default 0)
returns table (
  id uuid, title text, category text, cover_image text, meeting_place text, city text,
  latitude double precision, longitude double precision, start_time timestamptz, end_time timestamptz,
  max_participants int, required_participants int, participant_count int, price numeric, currency text,
  requires_approval boolean, status text, creator_id uuid, creator_name text, creator_username text, creator_avatar text,
  creator_verified boolean, distance_km numeric, my_status text, is_saved boolean)
language sql stable security definer set search_path = public, extensions as $$
  with me as (select public.make_point(p_lat, p_lng) as pt, auth.uid() as uid)
  select a.id, a.title, a.category, a.cover_image, a.meeting_place, a.city, a.latitude, a.longitude, a.start_time, a.end_time,
    a.max_participants, a.required_participants, a.participant_count, a.price, a.currency::text, a.requires_approval, a.status::text,
    a.creator_id, o.full_name, o.username::text, o.avatar_url, o.is_verified,
    public.round_km(st_distance(a.location, me.pt)),
    (select p.status::text from public.activity_participants p where p.activity_id = a.id and p.user_id = me.uid),
    exists (select 1 from public.saved_items s where s.user_id = me.uid and s.item_type = 'activity' and s.item_id = a.id)
  from public.activities a cross join me join public.profiles o on o.id = a.creator_id
  where a.status = 'published' and a.visibility = 'public'
    and st_dwithin(a.location, me.pt, p_radius_km * 1000)
    and coalesce(a.end_time, a.start_time + interval '2 hours') >= p_from
    and (p_to is null or a.start_time < p_to)
    and (p_categories is null or a.category = any(p_categories)
         or a.category in (select slug from public.categories where parent_slug = any(p_categories)))
    and (not p_needs_people or a.participant_count < a.max_participants)
    and (p_price = 'any' or (p_price = 'free' and a.price = 0) or (p_price = 'paid' and a.price > 0))
    and (p_community is null or a.community_id = p_community)
    and not public.is_blocked_between(a.creator_id, me.uid)
  order by
    case when p_sort = 'distance' then st_distance(a.location, me.pt) end asc,
    case when p_needs_people then (a.max_participants - a.participant_count) end asc,
    a.start_time asc, a.id
  limit least(p_limit, 50) offset p_offset
$$;

create or replace function public.discover_communities(
  p_lat double precision, p_lng double precision, p_radius_km int default 25,
  p_categories text[] default null, p_mine boolean default false, p_limit int default 20, p_offset int default 0)
returns table (id uuid, name text, description text, category text, cover_image text, icon_image text, city text,
  latitude double precision, longitude double precision, visibility text, requires_approval boolean, member_count int,
  is_featured boolean, distance_km numeric, my_role text, my_status text, owner_id uuid)
language sql stable security definer set search_path = public, extensions as $$
  with me as (select public.make_point(p_lat, p_lng) as pt, auth.uid() as uid)
  select c.id, c.name, left(c.description, 240), c.category, c.cover_image, c.icon_image, c.city, c.latitude, c.longitude,
    c.visibility::text, c.requires_approval, c.member_count, c.is_featured,
    case when c.location is null then null else public.round_km(st_distance(c.location, me.pt)) end,
    m.role::text, m.membership_status::text, c.owner_id
  from public.communities c cross join me
  left join public.community_members m on m.community_id = c.id and m.user_id = me.uid
  where c.status = 'published'
    and (case when p_mine then m.membership_status in ('active','pending','invited')
         else (c.location is null or st_dwithin(c.location, me.pt, p_radius_km * 1000)) end)
    and (p_categories is null or c.category = any(p_categories))
    and not public.is_blocked_between(c.owner_id, me.uid)
  order by c.is_featured desc, c.member_count desc, c.created_at desc
  limit least(p_limit, 50) offset p_offset
$$;

create or replace function public.discover_places(p_lat double precision, p_lng double precision, p_radius_km int default 10,
  p_category text default null, p_limit int default 20)
returns table (id uuid, name text, address text, category text, latitude double precision, longitude double precision,
  rating numeric, photo_url text, attribution text, distance_km numeric, upcoming_events int)
language sql stable security definer set search_path = public, extensions as $$
  select p.id, p.name, p.address, p.category, p.latitude, p.longitude, p.rating, p.photo_url, p.attribution,
    public.round_km(st_distance(p.location, public.make_point(p_lat, p_lng))),
    (select count(*)::int from public.events e where e.place_id = p.id and e.start_time > now() and e.status = 'published')
  from public.places p
  where st_dwithin(p.location, public.make_point(p_lat, p_lng), p_radius_km * 1000)
    and (p_category is null or p.category = p_category)
  order by (select count(*) from public.events e where e.place_id = p.id and e.start_time > now()) desc, p.rating desc nulls last
  limit least(p_limit, 50)
$$;

-- typo-tolerant global search (pg_trgm similarity + prefix)
create or replace function public.search_all(p_query text, p_lat double precision, p_lng double precision,
  p_radius_km int default 50, p_types text[] default array['event','activity','community','user','place'],
  p_category text default null, p_from timestamptz default null, p_to timestamptz default null, p_limit int default 30)
returns table (item_type text, id uuid, title text, subtitle text, image text, category text, start_time timestamptz,
  distance_km numeric, rank real)
language plpgsql volatile security definer set search_path = public, extensions as $$
declare q text := lower(trim(p_query)); pt geography := public.make_point(p_lat, p_lng);
begin
  if char_length(q) < 2 then return; end if;
  perform set_config('pg_trgm.similarity_threshold', '0.2', true);
  return query
  select * from (
    select 'event'::text, e.id, e.title, e.venue_name, e.cover_image, e.category, e.start_time,
      public.round_km(st_distance(e.location, pt)), greatest(similarity(lower(e.title), q), word_similarity(q, lower(e.title)))
    from public.events e
    where 'event' = any(p_types) and e.status = 'published' and e.visibility = 'public'
      and coalesce(e.end_time, e.start_time) >= coalesce(p_from, now()) and (p_to is null or e.start_time < p_to)
      and (p_category is null or e.category = p_category)
      and st_dwithin(e.location, pt, p_radius_km * 1000)
      and (lower(e.title) % q or q <% lower(e.title) or lower(e.title) like q || '%' or e.category = q)
    union all
    select 'activity', a.id, a.title, a.meeting_place, a.cover_image, a.category, a.start_time,
      public.round_km(st_distance(a.location, pt)), greatest(similarity(lower(a.title), q), word_similarity(q, lower(a.title)))
    from public.activities a
    where 'activity' = any(p_types) and a.status = 'published' and a.visibility = 'public' and a.start_time >= coalesce(p_from, now() - interval '2 hours')
      and (p_to is null or a.start_time < p_to) and (p_category is null or a.category = p_category)
      and st_dwithin(a.location, pt, p_radius_km * 1000)
      and (lower(a.title) % q or q <% lower(a.title) or a.category = q)
    union all
    select 'community', c.id, c.name, c.member_count || ' members', c.cover_image, c.category, null::timestamptz,
      case when c.location is null then null else public.round_km(st_distance(c.location, pt)) end,
      greatest(similarity(lower(c.name), q), word_similarity(q, lower(c.name)))
    from public.communities c
    where 'community' = any(p_types) and c.status = 'published' and (p_category is null or c.category = p_category)
      and (lower(c.name) % q or q <% lower(c.name) or c.category = q)
    union all
    select 'user', u.id, u.full_name, '@' || u.username, u.avatar_url, null, null, null,
      greatest(similarity(lower(u.full_name), q), similarity(lower(u.username), q))
    from public.public_profiles u
    where 'user' = any(p_types) and u.id <> auth.uid()
      and coalesce((select (pr.privacy_settings->>'discoverable')::boolean from public.user_preferences pr where pr.user_id = u.id), true)
      and (lower(u.full_name) % q or lower(u.username::text) % q or lower(u.username::text) like q || '%')
    union all
    select 'place', p.id, p.name, p.address, p.photo_url, p.category, null, public.round_km(st_distance(p.location, pt)),
      similarity(lower(p.name), q)
    from public.places p
    where 'place' = any(p_types) and st_dwithin(p.location, pt, p_radius_km * 1000) and (lower(p.name) % q or q <% lower(p.name))
  ) r
  order by 9 desc, 8 asc nulls last
  limit least(p_limit, 60);
  insert into public.search_log (query_norm, result_count) values (left(q, 80), 0);
end $$;

create or replace function public.popular_searches(p_limit int default 8) returns table (query text, hits bigint)
language sql stable security definer set search_path = public as $$
  select query_norm, count(*) from public.search_log where created_at > now() - interval '7 days'
  group by query_norm having count(*) >= 3 order by 2 desc limit p_limit
$$;

-- ================================================================= events: details, RSVP with capacity
create or replace function public.get_event(p_id uuid, p_lat double precision default null, p_lng double precision default null)
returns jsonb language plpgsql security definer set search_path = public, extensions as $$
declare e public.events; uid uuid := auth.uid(); res jsonb;
begin
  select * into e from public.events where id = p_id;
  if not found then return null; end if;
  -- reuse table RLS semantics explicitly
  if not (e.visibility = 'public' or e.organizer_id = uid
     or exists (select 1 from public.event_attendees a where a.event_id = e.id and a.user_id = uid)
     or (e.community_id is not null and public.is_community_member(e.community_id))) then
    raise exception 'not_found' using errcode = 'P0404';
  end if;
  if e.organizer_id is not null and public.is_blocked_between(e.organizer_id, uid) then raise exception 'not_found' using errcode = 'P0404'; end if;
  update public.events set view_count = view_count + 1 where id = p_id;
  select to_jsonb(e) - 'location' - 'dedupe_key' || jsonb_build_object(
    'distance_km', case when p_lat is null then null else public.round_km(st_distance(e.location, public.make_point(p_lat, p_lng))) end,
    'organizer', (select to_jsonb(o) from (select id, full_name, username, avatar_url, is_verified from public.profiles where id = e.organizer_id) o),
    'provider', (select to_jsonb(pv) from (select id, display_name, attribution from public.external_providers where id = e.source) pv),
    'my_rsvp', (select status from public.event_attendees where event_id = e.id and user_id = uid),
    'is_saved', exists (select 1 from public.saved_items where user_id = uid and item_type = 'event' and item_id = e.id),
    'spots_left', case when e.capacity is null then null else greatest(e.capacity - e.going_count, 0) end,
    'attendee_preview', coalesce((select jsonb_agg(x) from (
        select p.id, p.full_name, p.avatar_url from public.event_attendees a join public.profiles p on p.id = a.user_id
        left join public.user_preferences pr on pr.user_id = a.user_id
        where a.event_id = e.id and a.status = 'going' and coalesce((pr.privacy_settings->>'show_attendance')::boolean, true)
          and not public.is_blocked_between(a.user_id, uid)
        order by (exists (select 1 from public.follows f where f.follower_id = uid and f.following_id = a.user_id)) desc, a.joined_at
        limit 8) x), '[]'::jsonb),
    'friends_going', (select count(*) from public.event_attendees a join public.follows f on f.following_id = a.user_id and f.follower_id = uid
        where a.event_id = e.id and a.status = 'going'),
    'community', (select jsonb_build_object('id', c.id, 'name', c.name) from public.communities c where c.id = e.community_id)
  ) into res;
  return res;
end $$;

create or replace function public.rsvp_event(p_event uuid, p_status public.rsvp_status)
returns jsonb language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); e public.events; prev public.rsvp_status; final public.rsvp_status := p_status; promoted uuid;
begin
  perform public.hit_rate_limit('rsvp', 60, 3600);
  select * into e from public.events where id = p_event for update;           -- serialize capacity checks
  if not found then raise exception 'not_found' using errcode = 'P0404'; end if;
  if e.source <> 'nearby' then raise exception 'external_event' using errcode = 'P0422', hint = 'Use the official ticket page'; end if;
  if e.status <> 'published' then raise exception 'event_not_open' using errcode = 'P0422'; end if;
  if coalesce(e.end_time, e.start_time + interval '3 hours') < now() then raise exception 'event_ended' using errcode = 'P0422'; end if;
  if e.organizer_id = uid then raise exception 'organizer_cannot_rsvp' using errcode = 'P0422'; end if;
  if public.is_blocked_between(uid, e.organizer_id) then raise exception 'not_found' using errcode = 'P0404'; end if;
  if e.visibility = 'private' and not exists (select 1 from public.event_attendees where event_id = e.id and user_id = uid)
     and not (e.community_id is not null and public.is_community_member(e.community_id)) then
    raise exception 'invite_only' using errcode = 'P0403';
  end if;

  select status into prev from public.event_attendees where event_id = p_event and user_id = uid;
  if prev = p_status then
    return jsonb_build_object('status', prev, 'going_count', e.going_count, 'duplicate', true);
  end if;
  if p_status = 'going' and e.capacity is not null and e.going_count >= e.capacity and prev is distinct from 'going' then
    final := 'waitlisted';
  end if;

  insert into public.event_attendees (event_id, user_id, status) values (p_event, uid, final)
  on conflict (event_id, user_id) do update set status = excluded.status, updated_at = now();

  update public.events set
    going_count = going_count + (case when final = 'going' then 1 else 0 end) - (case when prev = 'going' then 1 else 0 end),
    interested_count = interested_count + (case when final in ('interested','maybe') then 1 else 0 end) - (case when prev in ('interested','maybe') then 1 else 0 end)
  where id = p_event returning * into e;

  -- a freed seat promotes the oldest waitlisted attendee
  if prev = 'going' and final <> 'going' and e.capacity is not null then
    with nxt as (select id, user_id from public.event_attendees where event_id = p_event and status = 'waitlisted' order by joined_at limit 1 for update skip locked)
    update public.event_attendees a set status = 'going', updated_at = now() from nxt where a.id = nxt.id
    returning a.user_id into promoted;
    if promoted is not null then
      update public.events set going_count = going_count + 1 where id = p_event returning * into e;
      perform public.notify(promoted, 'join_approved', 'You''re in!', 'A spot opened up for ' || e.title, e.id, 'event');
    end if;
  end if;

  if final = 'going' and e.conversation_id is not null then
    insert into public.conversation_members (conversation_id, user_id) values (e.conversation_id, uid)
    on conflict (conversation_id, user_id) do update set left_at = null;
  elsif final = 'cancelled' and e.conversation_id is not null then
    update public.conversation_members set left_at = now() where conversation_id = e.conversation_id and user_id = uid;
  end if;
  return jsonb_build_object('status', final, 'going_count', e.going_count, 'duplicate', false);
end $$;

-- ================================================================= activities: join with limits & approval
create or replace function public.join_activity(p_activity uuid, p_message text default null)
returns jsonb language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); a public.activities; prev public.participant_status; final public.participant_status;
begin
  perform public.hit_rate_limit('join_activity', 30, 3600);
  select * into a from public.activities where id = p_activity for update;
  if not found or public.is_blocked_between(uid, a.creator_id) then raise exception 'not_found' using errcode = 'P0404'; end if;
  if a.status <> 'published' then raise exception 'activity_not_open' using errcode = 'P0422'; end if;
  if a.start_time < now() - interval '15 minutes' then raise exception 'activity_started' using errcode = 'P0422'; end if;
  if a.creator_id = uid then raise exception 'creator_cannot_join' using errcode = 'P0422'; end if;
  select status into prev from public.activity_participants where activity_id = p_activity and user_id = uid;
  if prev in ('pending','approved') then
    return jsonb_build_object('status', prev, 'participant_count', a.participant_count, 'duplicate', true);
  end if;
  if prev = 'removed' then raise exception 'removed_by_organizer' using errcode = 'P0403'; end if;
  if a.participant_count >= a.max_participants then raise exception 'activity_full' using errcode = 'P0409'; end if;
  final := case when a.requires_approval then 'pending' else 'approved' end;
  insert into public.activity_participants (activity_id, user_id, status, message) values (p_activity, uid, final, p_message)
  on conflict (activity_id, user_id) do update set status = excluded.status, message = excluded.message, joined_at = now(), decided_at = null;
  if final = 'approved' then
    update public.activities set participant_count = participant_count + 1 where id = p_activity returning * into a;
    if a.conversation_id is not null then
      insert into public.conversation_members (conversation_id, user_id) values (a.conversation_id, uid)
      on conflict (conversation_id, user_id) do update set left_at = null;
    end if;
    perform public.notify(a.creator_id, 'community_member', 'New participant', (select full_name from public.profiles where id = uid) || ' joined ' || a.title, a.id, 'activity', uid);
  else
    perform public.notify(a.creator_id, 'join_request', 'Join request', (select full_name from public.profiles where id = uid) || ' wants to join ' || a.title, a.id, 'activity', uid);
  end if;
  return jsonb_build_object('status', final, 'participant_count', a.participant_count, 'duplicate', false);
end $$;

create or replace function public.decide_activity_request(p_participant uuid, p_approve boolean)
returns jsonb language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); p public.activity_participants; a public.activities;
begin
  select * into p from public.activity_participants where id = p_participant for update;
  if not found then raise exception 'not_found' using errcode = 'P0404'; end if;
  select * into a from public.activities where id = p.activity_id for update;
  if a.creator_id <> uid then raise exception 'forbidden' using errcode = 'P0403'; end if;
  if p.status <> 'pending' then raise exception 'not_pending' using errcode = 'P0422'; end if;
  if p_approve and a.participant_count >= a.max_participants then raise exception 'activity_full' using errcode = 'P0409'; end if;
  update public.activity_participants set status = case when p_approve then 'approved'::public.participant_status else 'rejected' end, decided_at = now()
  where id = p_participant;
  if p_approve then
    update public.activities set participant_count = participant_count + 1 where id = a.id returning * into a;
    if a.conversation_id is not null then
      insert into public.conversation_members (conversation_id, user_id) values (a.conversation_id, p.user_id)
      on conflict (conversation_id, user_id) do update set left_at = null;
    end if;
    perform public.notify(p.user_id, 'join_approved', 'Request approved', 'You''re in for ' || a.title, a.id, 'activity', uid);
  else
    perform public.notify(p.user_id, 'join_rejected', 'Request declined', 'Your request for ' || a.title || ' was declined', a.id, 'activity', uid);
  end if;
  return jsonb_build_object('participant_count', a.participant_count);
end $$;

create or replace function public.leave_activity(p_activity uuid, p_remove_user uuid default null)
returns void language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); a public.activities; target uuid := coalesce(p_remove_user, uid); prev public.participant_status;
begin
  select * into a from public.activities where id = p_activity for update;
  if not found then raise exception 'not_found' using errcode = 'P0404'; end if;
  if p_remove_user is not null and a.creator_id <> uid then raise exception 'forbidden' using errcode = 'P0403'; end if;
  select status into prev from public.activity_participants where activity_id = p_activity and user_id = target for update;
  if prev is null then return; end if;
  update public.activity_participants set status = case when p_remove_user is null then 'left'::public.participant_status else 'removed' end, decided_at = now()
  where activity_id = p_activity and user_id = target;
  if prev = 'approved' then update public.activities set participant_count = greatest(participant_count - 1, 1) where id = p_activity; end if;
  if a.conversation_id is not null then
    update public.conversation_members set left_at = now() where conversation_id = a.conversation_id and user_id = target;
  end if;
end $$;

create or replace function public.remove_event_attendee(p_event uuid, p_user uuid)
returns void language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); e public.events; prev public.rsvp_status;
begin
  select * into e from public.events where id = p_event for update;
  if e.organizer_id is distinct from uid then raise exception 'forbidden' using errcode = 'P0403'; end if;
  select status into prev from public.event_attendees where event_id = p_event and user_id = p_user;
  delete from public.event_attendees where event_id = p_event and user_id = p_user;
  if prev = 'going' then update public.events set going_count = greatest(going_count - 1, 0) where id = p_event; end if;
  if prev in ('interested','maybe') then update public.events set interested_count = greatest(interested_count - 1, 0) where id = p_event; end if;
  if e.conversation_id is not null then update public.conversation_members set left_at = now() where conversation_id = e.conversation_id and user_id = p_user; end if;
end $$;

-- ================================================================= communities
create or replace function public.join_community(p_community uuid)
returns jsonb language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); c public.communities; prev public.membership_status; final public.membership_status;
begin
  perform public.hit_rate_limit('join_community', 30, 3600);
  select * into c from public.communities where id = p_community for update;
  if not found or c.status <> 'published' or public.is_blocked_between(uid, c.owner_id) then raise exception 'not_found' using errcode = 'P0404'; end if;
  select membership_status into prev from public.community_members where community_id = p_community and user_id = uid;
  if prev = 'banned' then raise exception 'banned_from_community' using errcode = 'P0403'; end if;
  if prev in ('active','pending') then return jsonb_build_object('status', prev, 'duplicate', true); end if;
  final := case when prev = 'invited' then 'active'
                when c.visibility = 'private' or c.requires_approval then 'pending' else 'active' end;
  insert into public.community_members (community_id, user_id, membership_status) values (p_community, uid, final)
  on conflict (community_id, user_id) do update set membership_status = excluded.membership_status, role = 'member', joined_at = now();
  if final = 'active' then
    update public.communities set member_count = member_count + 1 where id = p_community returning * into c;
    if c.conversation_id is not null then
      insert into public.conversation_members (conversation_id, user_id) values (c.conversation_id, uid)
      on conflict (conversation_id, user_id) do update set left_at = null;
    end if;
    perform public.notify(c.owner_id, 'community_member', 'New member', (select full_name from public.profiles where id = uid) || ' joined ' || c.name, c.id, 'community', uid);
  else
    perform public.notify(m.user_id, 'join_request', 'Membership request', (select full_name from public.profiles where id = uid) || ' asked to join ' || c.name, c.id, 'community', uid)
    from public.community_members m where m.community_id = c.id and m.role in ('owner','admin') and m.membership_status = 'active';
  end if;
  return jsonb_build_object('status', final, 'member_count', c.member_count, 'duplicate', false);
end $$;

create or replace function public.leave_community(p_community uuid)
returns void language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); r public.member_role; s public.membership_status; cid uuid;
begin
  select role, membership_status into r, s from public.community_members where community_id = p_community and user_id = uid for update;
  if r = 'owner' then raise exception 'owner_must_transfer' using errcode = 'P0422'; end if;
  update public.community_members set membership_status = 'left' where community_id = p_community and user_id = uid;
  if s = 'active' then update public.communities set member_count = greatest(member_count - 1, 0) where id = p_community; end if;
  select conversation_id into cid from public.communities where id = p_community;
  if cid is not null then update public.conversation_members set left_at = now() where conversation_id = cid and user_id = uid; end if;
end $$;

create or replace function public.decide_membership(p_member uuid, p_approve boolean)
returns void language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); m public.community_members; c public.communities;
begin
  select * into m from public.community_members where id = p_member for update;
  if not found then raise exception 'not_found' using errcode = 'P0404'; end if;
  if coalesce(public.community_role(m.community_id, uid) not in ('owner','admin','moderator'), true) then raise exception 'forbidden' using errcode = 'P0403'; end if;
  if m.membership_status <> 'pending' then raise exception 'not_pending' using errcode = 'P0422'; end if;
  update public.community_members set membership_status = case when p_approve then 'active'::public.membership_status else 'rejected' end, joined_at = now() where id = p_member;
  select * into c from public.communities where id = m.community_id;
  if p_approve then
    update public.communities set member_count = member_count + 1 where id = m.community_id;
    if c.conversation_id is not null then
      insert into public.conversation_members (conversation_id, user_id) values (c.conversation_id, m.user_id) on conflict (conversation_id, user_id) do update set left_at = null;
    end if;
    perform public.notify(m.user_id, 'join_approved', 'Welcome to ' || c.name, 'Your membership was approved', c.id, 'community', uid);
  else
    perform public.notify(m.user_id, 'join_rejected', 'Membership request', 'Your request to join ' || c.name || ' was declined', c.id, 'community', uid);
  end if;
end $$;

create or replace function public.set_member_role(p_member uuid, p_role public.member_role, p_ban boolean default false)
returns void language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); m public.community_members; mine public.member_role;
begin
  select * into m from public.community_members where id = p_member for update;
  mine := public.community_role(m.community_id, uid);
  if mine is null or mine = 'member' then raise exception 'forbidden' using errcode = 'P0403'; end if;
  if m.role = 'owner' then raise exception 'cannot_change_owner' using errcode = 'P0403'; end if;
  if p_role in ('owner','admin') and mine <> 'owner' then raise exception 'forbidden' using errcode = 'P0403'; end if;
  if mine = 'moderator' and (m.role <> 'member' or p_role <> 'member') then raise exception 'forbidden' using errcode = 'P0403'; end if;
  if p_ban then
    update public.community_members set membership_status = 'banned', role = 'member' where id = p_member;
    if m.membership_status = 'active' then update public.communities set member_count = greatest(member_count - 1, 0) where id = m.community_id; end if;
  else
    update public.community_members set role = p_role where id = p_member;
  end if;
end $$;

create or replace function public.transfer_community(p_community uuid, p_new_owner uuid)
returns void language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user();
begin
  if public.community_role(p_community, uid) <> 'owner' then raise exception 'forbidden' using errcode = 'P0403'; end if;
  if public.community_role(p_community, p_new_owner) is null then raise exception 'not_member' using errcode = 'P0422'; end if;
  update public.community_members set role = 'admin' where community_id = p_community and user_id = uid;
  update public.community_members set role = 'owner' where community_id = p_community and user_id = p_new_owner;
  update public.communities set owner_id = p_new_owner where id = p_community;
end $$;

create or replace function public.invite_to_community(p_community uuid, p_user uuid)
returns void language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); c public.communities;
begin
  perform public.hit_rate_limit('invite', 50, 86400);
  if not public.is_community_member(p_community) then raise exception 'forbidden' using errcode = 'P0403'; end if;
  if public.is_blocked_between(uid, p_user) then raise exception 'not_found' using errcode = 'P0404'; end if;
  select * into c from public.communities where id = p_community;
  -- members of private communities can only invite if staff
  if c.visibility = 'private' and not public.is_community_staff(p_community) then raise exception 'forbidden' using errcode = 'P0403'; end if;
  insert into public.community_members (community_id, user_id, membership_status, invited_by) values (p_community, p_user, 'invited', uid)
  on conflict (community_id, user_id) do nothing;
  perform public.notify(p_user, 'event_invite', 'Community invitation', (select full_name from public.profiles where id = uid) || ' invited you to ' || c.name, c.id, 'community', uid);
end $$;

create or replace function public.invite_to_item(p_item_type text, p_item uuid, p_user uuid)
returns void language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); t text;
begin
  perform public.hit_rate_limit('invite', 50, 86400);
  if public.is_blocked_between(uid, p_user) then return; end if;
  if p_item_type = 'event' then
    select title into t from public.events where id = p_item;
    -- private events: an invite creates an 'interested' row so the invitee can see it
    if exists (select 1 from public.events where id = p_item and visibility = 'private' and organizer_id = uid) then
      insert into public.event_attendees (event_id, user_id, status) values (p_item, p_user, 'interested') on conflict do nothing;
    end if;
    perform public.notify(p_user, 'event_invite', 'Event invitation', (select full_name from public.profiles where id = uid) || ' invited you to ' || t, p_item, 'event', uid);
  elsif p_item_type = 'activity' then
    select title into t from public.activities where id = p_item;
    perform public.notify(p_user, 'activity_invite', 'Activity invitation', (select full_name from public.profiles where id = uid) || ' invited you to ' || t, p_item, 'activity', uid);
  end if;
end $$;

create or replace function public.get_community(p_id uuid)
returns jsonb language plpgsql security definer set search_path = public as $$
declare c public.communities; uid uuid := auth.uid(); m public.community_members; can_see boolean;
begin
  select * into c from public.communities where id = p_id and status <> 'removed';
  if not found then raise exception 'not_found' using errcode = 'P0404'; end if;
  select * into m from public.community_members where community_id = p_id and user_id = uid;
  can_see := c.visibility = 'public' or m.membership_status = 'active';
  return to_jsonb(c) - 'location' || jsonb_build_object(
    'my_role', case when m.membership_status = 'active' then m.role end,
    'my_status', m.membership_status,
    'content_visible', can_see,
    'admins', (select coalesce(jsonb_agg(jsonb_build_object('id', p.id, 'full_name', p.full_name, 'avatar_url', p.avatar_url, 'role', cm.role) order by cm.role), '[]')
               from public.community_members cm join public.profiles p on p.id = cm.user_id
               where cm.community_id = p_id and cm.role in ('owner','admin','moderator') and cm.membership_status = 'active'),
    'pending_requests', case when public.is_community_staff(p_id) then (select count(*) from public.community_members where community_id = p_id and membership_status = 'pending') else 0 end,
    'rules', case when can_see then c.rules else null end
  );
end $$;

-- polls
create or replace function public.create_poll(p_community uuid, p_question text, p_options text[])
returns uuid language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); pid uuid; i int;
begin
  if not public.is_community_member(p_community) then raise exception 'forbidden' using errcode = 'P0403'; end if;
  if array_length(p_options, 1) not between 2 and 6 then raise exception 'poll_options_2_to_6' using errcode = 'P0422'; end if;
  perform public.hit_rate_limit('post', 20, 3600);
  insert into public.community_posts (community_id, author_id, content, post_type) values (p_community, uid, p_question, 'poll') returning id into pid;
  for i in 1 .. array_length(p_options, 1) loop
    insert into public.poll_options (post_id, label, position) values (pid, p_options[i], i);
  end loop;
  return pid;
end $$;

create or replace function public.vote_poll(p_option uuid)
returns void language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); o public.poll_options; c uuid; prev uuid;
begin
  select * into o from public.poll_options where id = p_option;
  select community_id into c from public.community_posts where id = o.post_id;
  if not public.is_community_member(c) then raise exception 'members_only' using errcode = 'P0403'; end if;
  select option_id into prev from public.poll_votes where post_id = o.post_id and user_id = uid;
  if prev = p_option then return; end if;
  if prev is not null then update public.poll_options set vote_count = vote_count - 1 where id = prev; end if;
  insert into public.poll_votes (post_id, option_id, user_id) values (o.post_id, p_option, uid)
  on conflict (post_id, user_id) do update set option_id = excluded.option_id, created_at = now();
  update public.poll_options set vote_count = vote_count + 1 where id = p_option;
end $$;

create or replace function public.community_feed(p_community uuid, p_before timestamptz default null, p_limit int default 20)
returns jsonb language sql stable security definer set search_path = public as $$
  select coalesce(jsonb_agg(x order by x.is_pinned desc, x.created_at desc), '[]') from (
    select p.id, p.content, p.media_urls, p.post_type, p.related_event_id, p.related_activity_id, p.is_pinned, p.created_at,
      jsonb_build_object('id', a.id, 'full_name', a.full_name, 'avatar_url', a.avatar_url, 'username', a.username) as author,
      (select jsonb_agg(jsonb_build_object('id', o.id, 'label', o.label, 'votes', o.vote_count) order by o.position) from public.poll_options o where o.post_id = p.id) as poll,
      (select option_id from public.poll_votes v where v.post_id = p.id and v.user_id = auth.uid()) as my_vote
    from public.community_posts p join public.profiles a on a.id = p.author_id
    join public.communities c on c.id = p.community_id
    where p.community_id = p_community and p.status = 'published'
      and (c.visibility = 'public' or public.is_community_member(c.id))
      and not public.is_blocked_between(p.author_id, auth.uid())
      and (p_before is null or p.created_at < p_before)
    order by p.created_at desc limit least(p_limit, 50)) x
$$;

-- ================================================================= social
create or replace function public.get_profile(p_user uuid)
returns jsonb language plpgsql security definer set search_path = public as $$
declare uid uuid := auth.uid(); p public.public_profiles; prefs jsonb;
begin
  select * into p from public.public_profiles where id = p_user;
  if not found then raise exception 'not_found' using errcode = 'P0404'; end if;
  select privacy_settings into prefs from public.user_preferences where user_id = p_user;
  return to_jsonb(p) || jsonb_build_object(
    'is_following', exists (select 1 from public.follows where follower_id = uid and following_id = p_user),
    'follows_you', exists (select 1 from public.follows where follower_id = p_user and following_id = uid),
    'is_blocked', exists (select 1 from public.user_blocks where blocker_id = uid and blocked_id = p_user),
    'mutual_count', (select count(*) from public.follows a join public.follows b on a.following_id = b.following_id
                     where a.follower_id = uid and b.follower_id = p_user),
    'mutuals', (select coalesce(jsonb_agg(jsonb_build_object('id', x.id, 'full_name', x.full_name, 'avatar_url', x.avatar_url)), '[]') from (
                 select pr.id, pr.full_name, pr.avatar_url from public.follows a join public.follows b on a.following_id = b.following_id
                 join public.profiles pr on pr.id = a.following_id where a.follower_id = uid and b.follower_id = p_user limit 3) x),
    'events_attended', case when p.details_visible and coalesce((prefs->>'show_attendance')::boolean, true)
        then (select count(*) from public.event_attendees a join public.events e on e.id = a.event_id where a.user_id = p_user and a.status = 'going' and e.start_time < now()) end,
    'communities_joined', case when p.details_visible and coalesce((prefs->>'show_communities')::boolean, true)
        then (select count(*) from public.community_members where user_id = p_user and membership_status = 'active') end,
    'activities_created', case when p.details_visible then (select count(*) from public.activities where creator_id = p_user and status <> 'removed') end,
    'can_message', public.can_direct_message(p_user)
  );
end $$;

create or replace function public.can_direct_message(p_user uuid) returns boolean
language plpgsql stable security definer set search_path = public as $$
declare uid uuid := auth.uid(); mode text;
begin
  if uid is null or uid = p_user or public.is_blocked_between(uid, p_user) then return false; end if;
  select coalesce(privacy_settings->>'allow_dms', 'followers') into mode from public.user_preferences where user_id = p_user;
  return case coalesce(mode, 'followers')
    when 'everyone' then true
    when 'followers' then exists (select 1 from public.follows where follower_id = uid and following_id = p_user)
                          or exists (select 1 from public.follows where follower_id = p_user and following_id = uid)
    when 'mutuals' then exists (select 1 from public.follows where follower_id = uid and following_id = p_user)
                        and exists (select 1 from public.follows where follower_id = p_user and following_id = uid)
    else false end;
end $$;

create or replace function public.follow_counts() returns trigger
language plpgsql security definer set search_path = public as $$
begin
  if tg_op = 'INSERT' then
    update public.profiles set following_count = following_count + 1 where id = new.follower_id;
    update public.profiles set follower_count = follower_count + 1 where id = new.following_id;
    perform public.hit_rate_limit('follow', 200, 86400);
    perform public.notify(new.following_id, 'follow', 'New follower', (select full_name from public.profiles where id = new.follower_id) || ' started following you', new.follower_id, 'user', new.follower_id);
    return new;
  else
    update public.profiles set following_count = greatest(following_count - 1, 0) where id = old.follower_id;
    update public.profiles set follower_count = greatest(follower_count - 1, 0) where id = old.following_id;
    return old;
  end if;
end $$;
create trigger follows_count after insert or delete on public.follows for each row execute function public.follow_counts();

-- blocking also removes the follow edges both ways
create or replace function public.on_block() returns trigger
language plpgsql security definer set search_path = public as $$
begin
  delete from public.follows where (follower_id = new.blocker_id and following_id = new.blocked_id) or (follower_id = new.blocked_id and following_id = new.blocker_id);
  return new;
end $$;
create trigger user_blocks_after after insert on public.user_blocks for each row execute function public.on_block();

-- saved counters
create or replace function public.saved_counts() returns trigger
language plpgsql security definer set search_path = public as $$
begin
  if tg_op = 'INSERT' and new.item_type = 'event' then update public.events set save_count = save_count + 1 where id = new.item_id;
  elsif tg_op = 'DELETE' and old.item_type = 'event' then update public.events set save_count = greatest(save_count - 1, 0) where id = old.item_id; end if;
  return coalesce(new, old);
end $$;
create trigger saved_items_count after insert or delete on public.saved_items for each row execute function public.saved_counts();

-- ================================================================= messaging
create or replace function public.get_or_create_direct(p_user uuid)
returns uuid language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); k text; cid uuid;
begin
  k := least(uid::text, p_user::text) || ':' || greatest(uid::text, p_user::text);
  select id into cid from public.conversations where direct_key = k;
  if cid is not null then
    if public.is_blocked_between(uid, p_user) then raise exception 'blocked' using errcode = 'P0403'; end if;
    update public.conversation_members set left_at = null where conversation_id = cid and user_id = uid;
    return cid;
  end if;
  if not public.can_direct_message(p_user) then raise exception 'dm_not_allowed' using errcode = 'P0403'; end if;
  perform public.hit_rate_limit('new_dm', 20, 86400);
  insert into public.conversations (conversation_type, direct_key) values ('direct', k) returning id into cid;
  insert into public.conversation_members (conversation_id, user_id) values (cid, uid), (cid, p_user);
  return cid;
end $$;

create or replace function public.my_conversations(p_limit int default 30, p_before timestamptz default null)
returns jsonb language sql stable security definer set search_path = public as $$
  select coalesce(jsonb_agg(x order by x.last_message_at desc nulls last), '[]') from (
    select c.id, c.conversation_type, c.related_item_id, c.last_message_at, c.last_message_preview,
      coalesce(c.title, (select p.full_name from public.conversation_members om join public.profiles p on p.id = om.user_id
                         where om.conversation_id = c.id and om.user_id <> auth.uid() limit 1)) as title,
      (select p.avatar_url from public.conversation_members om join public.profiles p on p.id = om.user_id
         where c.conversation_type = 'direct' and om.conversation_id = c.id and om.user_id <> auth.uid() limit 1) as avatar_url,
      (select om.user_id from public.conversation_members om where c.conversation_type = 'direct' and om.conversation_id = c.id and om.user_id <> auth.uid() limit 1) as other_user_id,
      (select count(*) from public.messages m where m.conversation_id = c.id and m.sender_id <> auth.uid()
         and m.created_at > coalesce(me.last_read_at, '-infinity') and not m.is_deleted) as unread,
      (select count(*) from public.conversation_members om where om.conversation_id = c.id and om.left_at is null) as member_count,
      me.is_muted
    from public.conversations c join public.conversation_members me on me.conversation_id = c.id and me.user_id = auth.uid() and me.left_at is null
    where p_before is null or c.last_message_at < p_before
    order by c.last_message_at desc nulls last limit least(p_limit, 50)) x
$$;

create or replace function public.mark_read(p_conversation uuid)
returns void language sql security definer set search_path = public as $$
  update public.conversation_members set last_read_at = now() where conversation_id = p_conversation and user_id = auth.uid();
  update public.messages set read_at = now() where conversation_id = p_conversation and sender_id <> auth.uid() and read_at is null;
$$;

create or replace function public.leave_conversation(p_conversation uuid)
returns void language sql security definer set search_path = public as $$
  update public.conversation_members set left_at = now() where conversation_id = p_conversation and user_id = auth.uid();
$$;

-- spam prevention + block enforcement + conversation summary + coalesced notifications
create or replace function public.before_message() returns trigger
language plpgsql security definer set search_path = public as $$
declare other uuid; ctype public.conversation_type; recent int;
begin
  perform public.require_user();
  perform public.hit_rate_limit('message_min', 30, 60);
  perform public.hit_rate_limit('message_day', 2000, 86400);
  select conversation_type into ctype from public.conversations where id = new.conversation_id;
  if ctype = 'direct' then
    select user_id into other from public.conversation_members where conversation_id = new.conversation_id and user_id <> new.sender_id;
    if public.is_blocked_between(new.sender_id, other) then raise exception 'blocked' using errcode = 'P0403'; end if;
    -- first-contact spam guard: max 3 messages before the other person replies
    if not exists (select 1 from public.messages where conversation_id = new.conversation_id and sender_id = other) then
      select count(*) into recent from public.messages where conversation_id = new.conversation_id and sender_id = new.sender_id;
      if recent >= 3 then raise exception 'awaiting_reply' using errcode = 'P0429'; end if;
    end if;
  end if;
  -- the same link pasted repeatedly is a spam signal
  if new.content ~* 'https?://' and (select count(*) from public.messages where sender_id = new.sender_id and content = new.content and created_at > now() - interval '1 hour') >= 3 then
    raise exception 'spam_detected' using errcode = 'P0429';
  end if;
  return new;
end $$;
create trigger messages_before before insert on public.messages for each row execute function public.before_message();

create or replace function public.after_message() returns trigger
language plpgsql security definer set search_path = public as $$
declare sender_name text; conv public.conversations;
begin
  update public.conversations set last_message_at = new.created_at,
    last_message_preview = case when new.media_url is not null and new.content is null then '📷 Photo' else left(new.content, 120) end
  where id = new.conversation_id returning * into conv;
  update public.conversation_members set last_read_at = new.created_at where conversation_id = new.conversation_id and user_id = new.sender_id;
  select full_name into sender_name from public.profiles where id = new.sender_id;
  -- one message notification per conversation per 10 minutes per recipient (no spam)
  insert into public.notifications (user_id, type, title, body, related_item_id, related_item_type, actor_id)
  select m.user_id, 'message', coalesce(conv.title, sender_name), case when conv.title is not null then sender_name || ': ' else '' end || coalesce(left(new.content, 80), 'Sent a photo'),
    new.conversation_id, 'conversation', new.sender_id
  from public.conversation_members m
  where m.conversation_id = new.conversation_id and m.user_id <> new.sender_id and m.left_at is null and not m.is_muted
    and not public.is_blocked_between(m.user_id, new.sender_id)
    and not exists (select 1 from public.notifications n where n.user_id = m.user_id and n.type = 'message'
                    and n.related_item_id = new.conversation_id and n.created_at > now() - interval '10 minutes');
  return new;
end $$;
create trigger messages_after after insert on public.messages for each row execute function public.after_message();

-- ================================================================= content lifecycle triggers
create or replace function public.check_plan_limit() returns trigger
language plpgsql security definer set search_path = public as $$
declare v_plan text; lim public.plan_limits; n int;
begin
  select case when is_premium and coalesce(premium_until, 'infinity') > now() then 'premium' else 'free' end into v_plan from public.profiles where id = auth.uid();
  select * into lim from public.plan_limits pl where pl.plan = coalesce(v_plan, 'free');
  if tg_table_name = 'events' then
    select count(*) into n from public.events where organizer_id = new.organizer_id and created_at > date_trunc('month', now());
    if n >= lim.events_per_month then raise exception 'plan_limit_events:%', lim.events_per_month using errcode = 'P0402'; end if;
    perform public.hit_rate_limit('create_event', 10, 3600);
  elsif tg_table_name = 'activities' then
    select count(*) into n from public.activities where creator_id = new.creator_id and created_at > date_trunc('month', now());
    if n >= lim.activities_per_month then raise exception 'plan_limit_activities:%', lim.activities_per_month using errcode = 'P0402'; end if;
    perform public.hit_rate_limit('create_activity', 20, 3600);
  elsif tg_table_name = 'communities' then
    select count(*) into n from public.communities where owner_id = new.owner_id and status <> 'removed';
    if n >= lim.communities_owned then raise exception 'plan_limit_communities:%', lim.communities_owned using errcode = 'P0402'; end if;
  end if;
  return new;
end $$;
create trigger events_limit before insert on public.events for each row when (new.source = 'nearby') execute function public.check_plan_limit();
create trigger activities_limit before insert on public.activities for each row execute function public.check_plan_limit();
create trigger communities_limit before insert on public.communities for each row execute function public.check_plan_limit();

-- group chats are created with the content; creators become members/owners
create or replace function public.after_content_insert() returns trigger
language plpgsql security definer set search_path = public as $$
declare cid uuid;
begin
  if tg_table_name = 'events' then
    if new.source <> 'nearby' then return new; end if;
    insert into public.conversations (conversation_type, title, related_item_id) values ('event', new.title, new.id) returning id into cid;
    update public.events set conversation_id = cid where id = new.id;
    insert into public.conversation_members (conversation_id, user_id) values (cid, new.organizer_id);
  elsif tg_table_name = 'activities' then
    insert into public.conversations (conversation_type, title, related_item_id) values ('activity', new.title, new.id) returning id into cid;
    update public.activities set conversation_id = cid where id = new.id;
    insert into public.conversation_members (conversation_id, user_id) values (cid, new.creator_id);
    insert into public.activity_participants (activity_id, user_id, status, decided_at) values (new.id, new.creator_id, 'approved', now());
  elsif tg_table_name = 'communities' then
    insert into public.conversations (conversation_type, title, related_item_id) values ('community', new.name, new.id) returning id into cid;
    update public.communities set conversation_id = cid, member_count = 1,
      slug = coalesce(new.slug, regexp_replace(lower(new.name), '[^a-z0-9]+', '-', 'g') || '-' || substr(new.id::text, 1, 6)) where id = new.id;
    insert into public.community_members (community_id, user_id, role, membership_status) values (new.id, new.owner_id, 'owner', 'active');
    insert into public.conversation_members (conversation_id, user_id) values (cid, new.owner_id);
  end if;
  return new;
end $$;
create trigger events_after_insert after insert on public.events for each row execute function public.after_content_insert();
create trigger activities_after_insert after insert on public.activities for each row execute function public.after_content_insert();
create trigger communities_after_insert after insert on public.communities for each row execute function public.after_content_insert();

-- cancellation fan-out + community announcements
create or replace function public.after_content_update() returns trigger
language plpgsql security definer set search_path = public as $$
begin
  if new.status = 'cancelled' and old.status <> 'cancelled' then
    if tg_table_name = 'events' then
      perform public.notify(a.user_id, 'event_cancelled', 'Event cancelled', new.title || ' has been cancelled by the organizer', new.id, 'event', new.organizer_id)
      from public.event_attendees a where a.event_id = new.id and a.status in ('going','interested','maybe','waitlisted');
    else
      perform public.notify(p.user_id, 'event_cancelled', 'Activity cancelled', new.title || ' has been cancelled', new.id, 'activity', new.creator_id)
      from public.activity_participants p where p.activity_id = new.id and p.status in ('approved','pending') and p.user_id <> new.creator_id;
    end if;
  end if;
  return new;
end $$;
create trigger events_after_update after update of status on public.events for each row execute function public.after_content_update();
create trigger activities_after_update after update of status on public.activities for each row execute function public.after_content_update();

create or replace function public.after_post_insert() returns trigger
language plpgsql security definer set search_path = public as $$
begin
  if new.post_type in ('event','activity') or (new.is_pinned and public.is_community_staff(new.community_id)) then
    perform public.notify(m.user_id, 'community_announcement', (select name from public.communities where id = new.community_id),
      left(coalesce(new.content, 'New announcement'), 100), new.community_id, 'community', new.author_id)
    from public.community_members m where m.community_id = new.community_id and m.membership_status = 'active' and m.user_id <> new.author_id;
  end if;
  return new;
end $$;
create trigger community_posts_after after insert on public.community_posts for each row execute function public.after_post_insert();

-- ================================================================= reminders & nearby digests (pg_cron)
create or replace function public.send_event_reminders() returns int
language plpgsql security definer set search_path = public as $$
declare n int;
begin
  with due as (
    select a.user_id, e.id, e.title, e.start_time from public.events e join public.event_attendees a on a.event_id = e.id
    where e.status = 'published' and a.status = 'going'
      and e.start_time between now() + interval '110 minutes' and now() + interval '130 minutes'
      and not exists (select 1 from public.notifications n where n.user_id = a.user_id and n.type = 'event_reminder' and n.related_item_id = e.id))
  insert into public.notifications (user_id, type, title, body, related_item_id, related_item_type)
  select user_id, 'event_reminder', 'Starting in 2 hours', title, id, 'event' from due;
  get diagnostics n = row_count; return n;
end $$;

-- ================================================================= saved & mine
create or replace function public.my_saved(p_lat double precision, p_lng double precision)
returns jsonb language sql stable security definer set search_path = public, extensions as $$
  select jsonb_build_object(
    'events', coalesce((select jsonb_agg(to_jsonb(e) - 'location' || jsonb_build_object('distance_km', public.round_km(st_distance(e.location, public.make_point(p_lat, p_lng))), 'is_saved', true) order by e.start_time)
      from public.saved_items s join public.events e on e.id = s.item_id where s.user_id = auth.uid() and s.item_type = 'event'), '[]'),
    'activities', coalesce((select jsonb_agg(to_jsonb(a) - 'location' || jsonb_build_object('distance_km', public.round_km(st_distance(a.location, public.make_point(p_lat, p_lng))), 'is_saved', true) order by a.start_time)
      from public.saved_items s join public.activities a on a.id = s.item_id where s.user_id = auth.uid() and s.item_type = 'activity'), '[]'),
    'communities', coalesce((select jsonb_agg(to_jsonb(c) - 'location')
      from public.saved_items s join public.communities c on c.id = s.item_id where s.user_id = auth.uid() and s.item_type = 'community'), '[]'))
$$;

-- ================================================================= privacy: export & delete
create or replace function public.export_my_data() returns jsonb
language sql stable security definer set search_path = public as $$
  select jsonb_build_object(
    'exported_at', now(),
    'profile', (select to_jsonb(p) from public.profiles p where id = auth.uid()),
    'private', (select to_jsonb(x) from public.profile_private x where user_id = auth.uid()),
    'preferences', (select to_jsonb(x) from public.user_preferences x where user_id = auth.uid()),
    'events_created', (select coalesce(jsonb_agg(to_jsonb(e) - 'location'), '[]') from public.events e where organizer_id = auth.uid()),
    'activities_created', (select coalesce(jsonb_agg(to_jsonb(a) - 'location'), '[]') from public.activities a where creator_id = auth.uid()),
    'rsvps', (select coalesce(jsonb_agg(to_jsonb(x)), '[]') from public.event_attendees x where user_id = auth.uid()),
    'activity_participation', (select coalesce(jsonb_agg(to_jsonb(x)), '[]') from public.activity_participants x where user_id = auth.uid()),
    'communities', (select coalesce(jsonb_agg(to_jsonb(x)), '[]') from public.community_members x where user_id = auth.uid()),
    'follows', (select coalesce(jsonb_agg(to_jsonb(x)), '[]') from public.follows x where follower_id = auth.uid()),
    'saved', (select coalesce(jsonb_agg(to_jsonb(x)), '[]') from public.saved_items x where user_id = auth.uid()),
    'messages_sent', (select coalesce(jsonb_agg(jsonb_build_object('conversation_id', conversation_id, 'content', content, 'created_at', created_at)), '[]') from public.messages where sender_id = auth.uid()),
    'reports_filed', (select coalesce(jsonb_agg(to_jsonb(x)), '[]') from public.reports x where reporter_id = auth.uid()),
    'subscriptions', (select coalesce(jsonb_agg(to_jsonb(x) - 'purchase_token'), '[]') from public.subscriptions x where user_id = auth.uid()))
$$;

-- schedule (requires the pg_cron extension, enabled from the dashboard)
do $$ begin
  if exists (select 1 from pg_extension where extname = 'pg_cron') then
    perform cron.schedule('nearby-event-reminders', '*/10 * * * *', 'select public.send_event_reminders()');
    perform cron.schedule('nearby-complete-past', '15 * * * *', $c$update public.events set status = 'completed' where status = 'published' and coalesce(end_time, start_time + interval '3 hours') < now() - interval '1 day'; update public.activities set status = 'completed' where status = 'published' and coalesce(end_time, start_time + interval '2 hours') < now() - interval '1 day'$c$);
    perform cron.schedule('nearby-rate-limit-gc', '0 * * * *', $c$delete from public.rate_limits where window_start < now() - interval '2 days'$c$);
  end if;
end $$;

-- grants: RPCs callable by signed-in users only
revoke execute on all functions in schema public from anon, public;
grant execute on function public.discover_events, public.discover_activities, public.discover_communities, public.discover_places,
  public.search_all, public.popular_searches, public.get_event, public.rsvp_event, public.join_activity, public.decide_activity_request,
  public.leave_activity, public.remove_event_attendee, public.join_community, public.leave_community, public.decide_membership,
  public.set_member_role, public.transfer_community, public.invite_to_community, public.invite_to_item, public.get_community,
  public.create_poll, public.vote_poll, public.community_feed, public.get_profile, public.can_direct_message,
  public.get_or_create_direct, public.my_conversations, public.mark_read, public.leave_conversation, public.my_saved,
  public.export_my_data, public.complete_profile, public.username_available, public.touch_daily_activity,
  public.is_admin, public.is_blocked_between, public.is_community_member, public.is_community_staff, public.community_role,
  public.is_conversation_member, public.make_point, public.round_km to authenticated;
