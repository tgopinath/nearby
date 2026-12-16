-- Tickets, friends going and online events.
--
-- 1. Online events: events.is_online + time_zone, no location for online events, and the join link in its own
--    table that only the organizer and people going can read.
-- 2. Tickets: organizers add ticket types (free or priced). Free tickets are claimed in the app with
--    claim_ticket(), which makes you "going" and gives you the paperless pass from 20261215000006_check_in.sql.
--    Paid ticket types are listed with their price, but claiming one fails with payment_required: paying in the
--    app needs a payment provider account, which this project doesn't have yet. my_tickets() lists every pass.
-- 3. Friends going: who can see that you're going is now everyone / people you follow / only you
--    (privacy_settings.attendance_visibility). friends_going() lists the people you follow who are going and let
--    you see it; friends_events() lists upcoming events your friends are going to. Every attendee list and count
--    now goes through attendance_visible_to().
--
-- Runs after 20261215000006_check_in.sql (pass codes). Tests: supabase/tests/tickets_friends_online.sql.

-- ================================================================= 1. online events
alter table public.events alter column latitude drop not null, alter column longitude drop not null;
alter table public.events
  add column if not exists is_online boolean not null default false,
  add column if not exists time_zone text check (time_zone is null or (char_length(time_zone) <= 64 and time_zone ~ '^[A-Za-z_]+(/[A-Za-z0-9_+-]+){0,2}$'));
alter table public.events add constraint events_location_or_online check (is_online or (latitude is not null and longitude is not null));

-- Online events never carry a location, and the time zone must be a real one.
create or replace function public.events_online_guard() returns trigger language plpgsql set search_path = public as $$
begin
  if new.time_zone is not null then perform now() at time zone new.time_zone; end if;   -- raises on an unknown zone
  if new.is_online then
    new.latitude := null; new.longitude := null; new.address := null;
    new.venue_name := coalesce(nullif(trim(new.venue_name), ''), 'Online');
  end if;
  return new;
end $$;
drop trigger if exists events_online_guard on public.events;
create trigger events_online_guard before insert or update on public.events for each row execute function public.events_online_guard();

create table if not exists public.event_online_links (
  event_id uuid primary key references public.events(id) on delete cascade,
  url text not null check (char_length(url) <= 500 and url ~* '^https://[^/\s:@]+\.[^/\s:@]+'),
  updated_at timestamptz not null default now()
);
alter table public.event_online_links enable row level security;
create policy online_links_read on public.event_online_links for select to authenticated using (
  public.event_organizer(event_id) = auth.uid()
  or exists (select 1 from public.event_attendees a where a.event_id = event_online_links.event_id and a.user_id = auth.uid() and a.status = 'going'));
revoke insert, update, delete on public.event_online_links from authenticated, anon;

-- Organizer only: set or clear the join link of an online event.
create or replace function public.set_online_link(p_event uuid, p_url text)
returns void language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); e public.events;
begin
  select * into e from public.events where id = p_event;
  if not found or e.organizer_id is distinct from uid then raise exception 'forbidden' using errcode = 'P0403'; end if;
  if nullif(trim(coalesce(p_url, '')), '') is null or not e.is_online then
    delete from public.event_online_links where event_id = p_event; return;
  end if;
  if char_length(trim(p_url)) > 500 or trim(p_url) !~* '^https://[^/\s:@]+\.[^/\s:@]+' then raise exception 'invalid_online_url' using errcode = 'P0422'; end if;
  insert into public.event_online_links (event_id, url) values (p_event, trim(p_url))
  on conflict (event_id) do update set url = excluded.url, updated_at = now();
end $$;

-- ================================================================= 2. tickets
create table if not exists public.event_ticket_types (
  id uuid primary key default gen_random_uuid(),
  event_id uuid not null references public.events(id) on delete cascade,
  name text not null check (char_length(trim(name)) between 1 and 60),
  description text check (char_length(description) <= 300),
  price numeric(10,2) not null default 0 check (price >= 0),
  currency char(3) not null default 'INR',
  quantity int check (quantity is null or quantity > 0),
  sold_count int not null default 0 check (sold_count >= 0),
  sales_end timestamptz,
  sort_order int not null default 0,
  created_at timestamptz not null default now(),
  unique (event_id, name)
);
create index if not exists event_ticket_types_event on public.event_ticket_types (event_id, sort_order);
alter table public.event_ticket_types enable row level security;
-- readable by anyone who can read the event (the events policy applies inside the subquery)
create policy ticket_types_read on public.event_ticket_types for select to authenticated using (exists (select 1 from public.events e where e.id = event_id));
revoke insert, update, delete on public.event_ticket_types from authenticated, anon;

alter table public.event_attendees add column if not exists ticket_type_id uuid references public.event_ticket_types(id) on delete set null;
grant select (ticket_type_id) on public.event_attendees to authenticated;

-- Makes sure nobody on a ticketed event is "going" without a ticket, and keeps ticket counts right.
-- claim_ticket() sets nearby.ticket_claim for the length of its transaction; a waitlisted ticket holder who is
-- promoted keeps the ticket type they reserved. Counting happens in an AFTER trigger, because with
-- INSERT ... ON CONFLICT DO UPDATE the BEFORE INSERT trigger also runs for a row that ends up as an update.
create or replace function public.event_attendees_ticket_guard() returns trigger language plpgsql security definer set search_path = public as $$
declare claim text;
begin
  if tg_op = 'UPDATE' and old.status is not distinct from new.status then return new; end if;
  if new.status in ('going', 'waitlisted') and (tg_op = 'INSERT' or old.status not in ('going', 'waitlisted'))
     and exists (select 1 from public.event_ticket_types where event_id = new.event_id) then
    claim := nullif(current_setting('nearby.ticket_claim', true), '');
    if claim is null then raise exception 'ticket_required' using errcode = 'P0422', hint = 'Choose a ticket type'; end if;
    new.ticket_type_id := claim::uuid;
  end if;
  if new.status not in ('going', 'waitlisted') then new.ticket_type_id := null; end if;
  return new;
end $$;
drop trigger if exists event_attendees_ticket_guard on public.event_attendees;
create trigger event_attendees_ticket_guard before insert or update on public.event_attendees for each row execute function public.event_attendees_ticket_guard();

create or replace function public.event_attendees_ticket_count() returns trigger language plpgsql security definer set search_path = public as $$
begin
  if tg_op in ('UPDATE', 'DELETE') and old.status = 'going' and old.ticket_type_id is not null
     and (tg_op = 'DELETE' or new.status <> 'going' or new.ticket_type_id is distinct from old.ticket_type_id) then
    update public.event_ticket_types set sold_count = greatest(sold_count - 1, 0) where id = old.ticket_type_id;
  end if;
  if tg_op in ('INSERT', 'UPDATE') and new.status = 'going' and new.ticket_type_id is not null
     and (tg_op = 'INSERT' or old.status <> 'going' or new.ticket_type_id is distinct from old.ticket_type_id) then
    update public.event_ticket_types set sold_count = sold_count + 1 where id = new.ticket_type_id;
  end if;
  return null;
end $$;
drop trigger if exists event_attendees_ticket_count on public.event_attendees;
create trigger event_attendees_ticket_count after insert or update or delete on public.event_attendees for each row execute function public.event_attendees_ticket_count();

-- Organizer only: replace the event's ticket types. Types that people already hold can't be removed.
create or replace function public.set_ticket_types(p_event uuid, p_types jsonb)
returns jsonb language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); e public.events; x jsonb; keep uuid[] := '{}'; tid uuid; n int := 0;
begin
  select * into e from public.events where id = p_event for update;
  if not found or e.organizer_id is distinct from uid then raise exception 'forbidden' using errcode = 'P0403'; end if;
  if jsonb_array_length(coalesce(p_types, '[]')) > 6 then raise exception 'too_many_ticket_types' using errcode = 'P0422'; end if;
  for x in select * from jsonb_array_elements(coalesce(p_types, '[]')) loop
    n := n + 1; tid := null;
    -- an entry without an id that has the name of an existing type updates that type
    if nullif(x->>'id', '') is null then
      x := x || jsonb_build_object('id', (select id from public.event_ticket_types where event_id = p_event and lower(name) = lower(trim(x->>'name'))));
    end if;
    if nullif(x->>'id', '') is not null then
      update public.event_ticket_types set name = trim(x->>'name'), price = coalesce((x->>'price')::numeric, 0), currency = e.currency,
        quantity = nullif(x->>'quantity', '')::int, sales_end = nullif(x->>'sales_end', '')::timestamptz, sort_order = n
       where id = (x->>'id')::uuid and event_id = p_event returning id into tid;
      if tid is null then raise exception 'not_found' using errcode = 'P0404'; end if;
      if exists (select 1 from public.event_ticket_types where id = tid and quantity is not null and quantity < sold_count) then
        raise exception 'quantity_below_sold' using errcode = 'P0422';
      end if;
    else
      insert into public.event_ticket_types (event_id, name, price, currency, quantity, sales_end, sort_order)
      values (p_event, trim(x->>'name'), coalesce((x->>'price')::numeric, 0), e.currency, nullif(x->>'quantity', '')::int,
              nullif(x->>'sales_end', '')::timestamptz, n)
      returning id into tid;
    end if;
    keep := keep || tid;
  end loop;
  if exists (select 1 from public.event_ticket_types t where t.event_id = p_event and not (t.id = any(keep))
             and (t.sold_count > 0 or exists (select 1 from public.event_attendees a where a.ticket_type_id = t.id))) then
    raise exception 'ticket_type_in_use' using errcode = 'P0409';
  end if;
  delete from public.event_ticket_types where event_id = p_event and not (id = any(keep));
  return (select coalesce(jsonb_agg(to_jsonb(t) order by t.sort_order), '[]') from public.event_ticket_types t where t.event_id = p_event);
end $$;

-- Claim a ticket. Free: you're going (or waitlisted when the event is full) and get a pass.
-- Paid: refused with payment_required until a payment provider is connected.
create or replace function public.claim_ticket(p_ticket_type uuid)
returns jsonb language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); t public.event_ticket_types; prev public.rsvp_status; cur uuid; r jsonb;
begin
  select * into t from public.event_ticket_types where id = p_ticket_type for update;
  if not found or not exists (select 1 from public.events e where e.id = t.event_id and (e.visibility = 'public' or e.organizer_id = uid
       or exists (select 1 from public.event_attendees a where a.event_id = e.id and a.user_id = uid)
       or (e.community_id is not null and public.is_community_member(e.community_id)))) then
    raise exception 'not_found' using errcode = 'P0404';
  end if;
  select status, ticket_type_id into prev, cur from public.event_attendees where event_id = t.event_id and user_id = uid;
  if prev in ('going', 'waitlisted') then
    return jsonb_build_object('status', prev, 'ticket_type_id', cur, 'going_count', (select going_count from public.events where id = t.event_id), 'duplicate', true);
  end if;
  if t.sales_end is not null and now() > t.sales_end then raise exception 'sales_ended' using errcode = 'P0422'; end if;
  if t.quantity is not null and t.sold_count >= t.quantity then raise exception 'sold_out' using errcode = 'P0409'; end if;
  if t.price > 0 then raise exception 'payment_required' using errcode = 'P0402', hint = 'Paid checkout needs a payment provider'; end if;
  perform set_config('nearby.ticket_claim', t.id::text, true);
  r := public.rsvp_event(t.event_id, 'going');
  perform set_config('nearby.ticket_claim', '', true);
  return r || jsonb_build_object('ticket_type_id', t.id);
end $$;

-- Every upcoming (or just finished) Nearby event I'm going to, with its pass. Pass codes are created on first ask.
create or replace function public.my_tickets()
returns jsonb language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); rid uuid; tries int;
begin
  for rid in select a.id from public.event_attendees a join public.events e on e.id = a.event_id
             where a.user_id = uid and a.status = 'going' and a.pass_code is null and e.source = 'nearby' loop
    tries := 0;
    loop
      begin
        update public.event_attendees set pass_code = public.new_pass_code() where id = rid; exit;
      exception when unique_violation then tries := tries + 1; if tries > 5 then raise; end if;
      end;
    end loop;
  end loop;
  return (select coalesce(jsonb_agg(jsonb_build_object(
      'event', to_jsonb(e) - 'location' - 'dedupe_key' || jsonb_build_object('my_rsvp', a.status, 'organizer_name', o.full_name, 'organizer_avatar', o.avatar_url),
      'ticket_name', t.name, 'price', coalesce(t.price, e.price), 'currency', e.currency, 'code', a.pass_code, 'checked_in_at', a.checked_in_at)
      order by e.start_time), '[]')
    from public.event_attendees a join public.events e on e.id = a.event_id
    left join public.event_ticket_types t on t.id = a.ticket_type_id
    left join public.profiles o on o.id = e.organizer_id
    where a.user_id = uid and a.status = 'going' and e.source = 'nearby'
      and coalesce(e.end_time, e.start_time + interval '3 hours') >= now() - interval '1 day');
end $$;

-- ================================================================= 3. friends going
-- Whether p_viewer may see that p_attendee is going: everyone / people the attendee follows / only the attendee.
-- Older saves have only show_attendance (false = only me).
create or replace function public.attendance_visible_to(p_attendee uuid, p_viewer uuid) returns boolean
language sql stable security definer set search_path = public as $$
  select p_attendee = p_viewer or (
    p_viewer is not null and not public.is_blocked_between(p_attendee, p_viewer) and
    case coalesce((select coalesce(pr.privacy_settings->>'attendance_visibility',
                          case when (pr.privacy_settings->>'show_attendance')::boolean is false then 'nobody' else 'everyone' end)
                   from public.user_preferences pr where pr.user_id = p_attendee), 'everyone')
      when 'everyone' then true
      when 'following' then exists (select 1 from public.follows f where f.follower_id = p_attendee and f.following_id = p_viewer)
      else false end)
$$;

drop policy if exists attendees_read on public.event_attendees;
create policy attendees_read on public.event_attendees for select to authenticated using (
  user_id = auth.uid()
  or public.event_organizer(event_id) = auth.uid()
  or (status = 'going' and public.attendance_visible_to(user_id, auth.uid()))
);

create or replace function public.user_json(p public.profiles) returns jsonb language sql stable as $$
  select jsonb_build_object('id', p.id, 'full_name', p.full_name, 'username', p.username, 'avatar_url', p.avatar_url, 'is_verified', p.is_verified)
$$;

-- People I follow who are going to an event I can see, and who let me see it.
create or replace function public.friends_going(p_event uuid)
returns jsonb language sql stable security definer set search_path = public as $$
  select coalesce(jsonb_agg(public.user_json(p) order by p.full_name), '[]')
  from public.event_attendees a
  join public.follows f on f.following_id = a.user_id and f.follower_id = auth.uid()
  join public.profiles p on p.id = a.user_id
  join public.events e on e.id = a.event_id
  where a.event_id = p_event and a.status = 'going' and public.attendance_visible_to(a.user_id, auth.uid())
    and (e.visibility = 'public' or e.organizer_id = auth.uid() or public.is_event_attendee(e.id)
         or (e.community_id is not null and public.is_community_member(e.community_id)))
$$;

-- Upcoming public events that people I follow are going to, most friends first.
create or replace function public.friends_events(p_lat double precision default null, p_lng double precision default null, p_limit int default 20)
returns jsonb language sql stable security definer set search_path = public, extensions as $$
  with fr as (
    select a.event_id, p.* from public.event_attendees a
    join public.follows f on f.following_id = a.user_id and f.follower_id = auth.uid()
    join public.profiles p on p.id = a.user_id
    where a.status = 'going' and public.attendance_visible_to(a.user_id, auth.uid())
  )
  select coalesce(jsonb_agg(x.j order by x.n desc, x.st), '[]') from (
    select e.start_time as st, (select count(*) from fr where fr.event_id = e.id) as n,
      to_jsonb(e) - 'location' - 'dedupe_key' || jsonb_build_object(
        'organizer_name', o.full_name, 'organizer_username', o.username, 'organizer_avatar', o.avatar_url, 'organizer_verified', coalesce(o.is_verified, false),
        'distance_km', case when e.location is null or p_lat is null then null else public.round_km(st_distance(e.location, public.make_point(p_lat, p_lng))) end,
        'my_rsvp', (select status from public.event_attendees where event_id = e.id and user_id = auth.uid()),
        'is_saved', exists (select 1 from public.saved_items s where s.user_id = auth.uid() and s.item_type = 'event' and s.item_id = e.id),
        'friends_going', (select count(*) from fr where fr.event_id = e.id),
        'friends_preview', (select jsonb_agg(jsonb_build_object('id', z.id, 'full_name', z.full_name, 'username', z.username, 'avatar_url', z.avatar_url,
              'is_verified', z.is_verified)) from (select * from fr where fr.event_id = e.id order by fr.full_name limit 3) z)) as j
    from public.events e left join public.profiles o on o.id = e.organizer_id
    where exists (select 1 from fr where fr.event_id = e.id)
      and e.status = 'published' and e.visibility = 'public'
      and coalesce(e.end_time, e.start_time + interval '3 hours') >= now()
      and (e.organizer_id is null or not public.is_blocked_between(e.organizer_id, auth.uid()))
    order by n desc, e.start_time
    limit least(p_limit, 50)) x
$$;

-- Attendee list: organizer sees everyone; others see only people whose setting lets them.
create or replace function public.event_attendees_list(p_event uuid)
returns jsonb language sql stable security definer set search_path = public as $$
  select coalesce(jsonb_agg(jsonb_build_object('user', jsonb_build_object('id', u.id, 'full_name', u.full_name, 'username', u.username,
      'avatar_url', u.avatar_url, 'is_verified', u.is_verified), 'status', a.status) order by a.joined_at), '[]')
  from public.event_attendees a join public.public_profiles u on u.id = a.user_id
  join public.events e on e.id = a.event_id
  where a.event_id = p_event and a.status <> 'cancelled'
    and (e.organizer_id = auth.uid() or (a.status = 'going' and public.attendance_visible_to(a.user_id, auth.uid())) or a.user_id = auth.uid())
$$;

-- ================================================================= feeds and event details
drop function if exists public.discover_events(double precision, double precision, int, text[], timestamptz, timestamptz, text, boolean, text, uuid, int, int);
create or replace function public.discover_events(
  p_lat double precision, p_lng double precision, p_radius_km int default 10,
  p_categories text[] default null, p_from timestamptz default now(), p_to timestamptz default null,
  p_price text default 'any', p_family_only boolean default false, p_sort text default 'soonest',
  p_community uuid default null, p_limit int default 20, p_offset int default 0, p_online text default 'exclude')
returns table (
  id uuid, title text, category text, cover_image text, venue_name text, city text,
  latitude double precision, longitude double precision, start_time timestamptz, end_time timestamptz,
  is_online boolean, time_zone text,
  price numeric, currency text, capacity int, going_count int, interested_count int,
  source text, external_url text, is_sponsored boolean, is_featured boolean, status text,
  organizer_id uuid, organizer_name text, organizer_username text, organizer_avatar text, organizer_verified boolean,
  distance_km numeric, my_rsvp text, is_saved boolean, friends_going int, score double precision)
language sql stable security definer set search_path = public, extensions as $$
  with me as (select public.make_point(p_lat, p_lng) as pt, auth.uid() as uid)
  select e.id, e.title, e.category, e.cover_image, e.venue_name, e.city, e.latitude, e.longitude, e.start_time, e.end_time,
    e.is_online, e.time_zone,
    e.price, e.currency::text, e.capacity, e.going_count, e.interested_count, e.source, e.external_url, e.is_sponsored, e.is_featured, e.status::text,
    e.organizer_id, o.full_name, o.username::text, o.avatar_url, coalesce(o.is_verified, false),
    case when e.location is null then null else public.round_km(st_distance(e.location, me.pt)) end,
    (select a.status::text from public.event_attendees a where a.event_id = e.id and a.user_id = me.uid),
    exists (select 1 from public.saved_items s where s.user_id = me.uid and s.item_type = 'event' and s.item_id = e.id),
    (select count(*)::int from public.event_attendees a join public.follows f on f.following_id = a.user_id and f.follower_id = me.uid
       where a.event_id = e.id and a.status = 'going' and public.attendance_visible_to(a.user_id, me.uid)),
    (e.going_count * 3 + e.interested_count + e.save_count * 2 + e.view_count * 0.05)
      / power(extract(epoch from (now() - e.created_at)) / 3600 + 2, 1.2)
  from public.events e cross join me
  left join public.profiles o on o.id = e.organizer_id
  where e.status = 'published' and e.visibility = 'public'
    and (case p_online
           when 'only' then e.is_online
           when 'include' then e.is_online or st_dwithin(e.location, me.pt, p_radius_km * 1000)
           else not e.is_online and st_dwithin(e.location, me.pt, p_radius_km * 1000) end)
    and coalesce(e.end_time, e.start_time + interval '3 hours') >= p_from
    and (p_to is null or e.start_time < p_to)
    and (p_categories is null or e.category = any(p_categories)
         or e.category in (select slug from public.categories where parent_slug = any(p_categories)))
    and (p_price = 'any' or (p_price = 'free' and e.price = 0) or (p_price = 'paid' and e.price > 0))
    and (not p_family_only or e.is_family_friendly)
    and (p_community is null or e.community_id = p_community)
    and (e.organizer_id is null or not public.is_blocked_between(e.organizer_id, me.uid))
  order by
    case when p_sort = 'distance' then st_distance(e.location, me.pt) end asc nulls last,
    case when p_sort = 'popular' then (e.going_count * 3 + e.interested_count + e.save_count * 2) end desc,
    case when p_sort = 'trending' then (e.going_count * 3 + e.interested_count + e.save_count * 2 + e.view_count * 0.05)
      / power(extract(epoch from (now() - e.created_at)) / 3600 + 2, 1.2) end desc,
    e.start_time asc, e.id
  limit least(p_limit, 50) offset p_offset
$$;

create or replace function public.get_event(p_id uuid, p_lat double precision default null, p_lng double precision default null)
returns jsonb language plpgsql security definer set search_path = public, extensions as $$
declare e public.events; uid uuid := auth.uid(); res jsonb; mine public.event_attendees;
begin
  select * into e from public.events where id = p_id;
  if not found then return null; end if;
  if not (e.visibility = 'public' or e.organizer_id = uid
     or exists (select 1 from public.event_attendees a where a.event_id = e.id and a.user_id = uid)
     or (e.community_id is not null and public.is_community_member(e.community_id))) then
    raise exception 'not_found' using errcode = 'P0404';
  end if;
  if e.organizer_id is not null and public.is_blocked_between(e.organizer_id, uid) then raise exception 'not_found' using errcode = 'P0404'; end if;
  update public.events set view_count = view_count + 1 where id = p_id;
  select * into mine from public.event_attendees where event_id = e.id and user_id = uid;
  select to_jsonb(e) - 'location' - 'dedupe_key' || jsonb_build_object(
    'distance_km', case when p_lat is null or e.location is null then null else public.round_km(st_distance(e.location, public.make_point(p_lat, p_lng))) end,
    'organizer', (select to_jsonb(o) from (select id, full_name, username, avatar_url, is_verified from public.profiles where id = e.organizer_id) o),
    'provider', (select to_jsonb(pv) from (select id, display_name, attribution from public.external_providers where id = e.source) pv),
    'my_rsvp', mine.status,
    'my_ticket_type_id', mine.ticket_type_id,
    'online_url', case when e.is_online and (e.organizer_id = uid or mine.status = 'going')
                    then (select url from public.event_online_links where event_id = e.id) end,
    'ticket_types', coalesce((select jsonb_agg(to_jsonb(t) order by t.sort_order) from public.event_ticket_types t where t.event_id = e.id), '[]'::jsonb),
    'is_saved', exists (select 1 from public.saved_items where user_id = uid and item_type = 'event' and item_id = e.id),
    'spots_left', case when e.capacity is null then null else greatest(e.capacity - e.going_count, 0) end,
    'attendee_preview', coalesce((select jsonb_agg(x) from (
        select p.id, p.full_name, p.avatar_url from public.event_attendees a join public.profiles p on p.id = a.user_id
        where a.event_id = e.id and a.status = 'going' and public.attendance_visible_to(a.user_id, uid)
        order by (exists (select 1 from public.follows f where f.follower_id = uid and f.following_id = a.user_id)) desc, a.joined_at
        limit 8) x), '[]'::jsonb),
    'friends_going', (select count(*) from public.event_attendees a join public.follows f on f.following_id = a.user_id and f.follower_id = uid
        where a.event_id = e.id and a.status = 'going' and public.attendance_visible_to(a.user_id, uid)),
    'friends_preview', coalesce((select jsonb_agg(public.user_json(p) order by p.full_name) from (
        select p.* from public.event_attendees a join public.follows f on f.following_id = a.user_id and f.follower_id = uid
        join public.profiles p on p.id = a.user_id
        where a.event_id = e.id and a.status = 'going' and public.attendance_visible_to(a.user_id, uid)
        order by p.full_name limit 3) p), '[]'::jsonb),
    'community', (select jsonb_build_object('id', c.id, 'name', c.name) from public.communities c where c.id = e.community_id)
  ) into res;
  return res;
end $$;

grant execute on function public.set_online_link, public.set_ticket_types, public.claim_ticket, public.my_tickets,
  public.attendance_visible_to, public.friends_going, public.friends_events, public.event_attendees_list,
  public.discover_events, public.get_event to authenticated;
