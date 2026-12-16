-- Paperless check-in. NOT applied yet: kept out of supabase/migrations so `supabase db push` won't pick it up.
-- To switch it on, move this file into supabase/migrations and push. Until then the app shows
-- "This isn't switched on yet" on the pass and door-list screens (PostgREST PGRST202 → not_deployed).
--
-- Each attendee who is going gets an 8-character pass code (no look-alike characters). The organizer checks
-- people in by scanning the pass QR code, typing the code, or tapping a name. Only the organizer can see the
-- door list or check anyone in; an attendee can only read their own pass.

alter table public.event_attendees
  add column if not exists pass_code text,
  add column if not exists checked_in_at timestamptz,
  add column if not exists checked_in_by uuid references public.profiles(id) on delete set null;
-- Pass codes must never be readable through the table (other attendees can see who is going).
-- A column-level revoke does nothing while a table-level grant exists, so re-grant the other columns only.
revoke select on public.event_attendees from authenticated, anon;
grant select (id, event_id, user_id, status, joined_at, updated_at, checked_in_at) on public.event_attendees to authenticated;
create unique index if not exists event_attendees_pass on public.event_attendees (event_id, pass_code) where pass_code is not null;

create or replace function public.new_pass_code() returns text language plpgsql volatile set search_path = public as $$
declare alphabet constant text := 'ABCDEFGHJKMNPQRSTUVWXYZ23456789'; code text := ''; i int;
begin
  for i in 1..8 loop code := code || substr(alphabet, 1 + floor(random() * length(alphabet))::int, 1); end loop;
  return code;
end $$;

create or replace function public.guest_json(a public.event_attendees) returns jsonb language sql stable security definer set search_path = public as $$
  select jsonb_build_object('user', jsonb_build_object('id', u.id, 'full_name', u.full_name, 'username', u.username,
      'avatar_url', u.avatar_url, 'is_verified', u.is_verified), 'status', a.status, 'checked_in_at', a.checked_in_at)
  from public.profiles u where u.id = a.user_id
$$;

-- The signed-in attendee's pass; the code is created on first ask.
create or replace function public.my_event_pass(p_event uuid)
returns jsonb language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); a public.event_attendees; e public.events; tries int := 0;
begin
  select * into e from public.events where id = p_event;
  if not found then raise exception 'not_found' using errcode = 'P0404'; end if;
  if e.source <> 'nearby' then raise exception 'external_event' using errcode = 'P0409'; end if;
  select * into a from public.event_attendees where event_id = p_event and user_id = uid for update;
  if not found or a.status <> 'going' then raise exception 'not_going' using errcode = 'P0409'; end if;
  while a.pass_code is null loop
    tries := tries + 1;
    begin
      update public.event_attendees set pass_code = public.new_pass_code() where id = a.id returning * into a;
    exception when unique_violation then if tries > 5 then raise; end if;
    end;
  end loop;
  return jsonb_build_object('event_id', p_event, 'code', a.pass_code, 'checked_in_at', a.checked_in_at);
end $$;

-- Organizer only: everyone going, with check-in times.
create or replace function public.event_guest_list(p_event uuid)
returns jsonb language plpgsql stable security definer set search_path = public as $$
declare uid uuid := public.require_user();
begin
  if not exists (select 1 from public.events where id = p_event and organizer_id = uid) then raise exception 'forbidden' using errcode = 'P0403'; end if;
  return (select coalesce(jsonb_agg(public.guest_json(a) order by a.checked_in_at nulls first, a.joined_at), '[]')
          from public.event_attendees a where a.event_id = p_event and a.status = 'going');
end $$;

-- Organizer only: check in the holder of a pass code. Checking in twice keeps the first time.
create or replace function public.check_in_by_code(p_event uuid, p_code text)
returns jsonb language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); a public.event_attendees;
begin
  perform public.hit_rate_limit('check_in', 600, 3600);
  if not exists (select 1 from public.events where id = p_event and organizer_id = uid) then raise exception 'forbidden' using errcode = 'P0403'; end if;
  select * into a from public.event_attendees
   where event_id = p_event and pass_code = upper(regexp_replace(coalesce(p_code, ''), '[\s-]', '', 'g')) for update;
  if not found then raise exception 'pass_not_found' using errcode = 'P0404'; end if;
  if a.status <> 'going' then raise exception 'not_going' using errcode = 'P0409'; end if;
  update public.event_attendees set checked_in_at = coalesce(checked_in_at, now()), checked_in_by = coalesce(checked_in_by, uid)
   where id = a.id returning * into a;
  return public.guest_json(a);
end $$;

-- Organizer only: check a guest in by name, or undo a check-in.
create or replace function public.set_checked_in(p_event uuid, p_user uuid, p_checked_in boolean)
returns jsonb language plpgsql security definer set search_path = public as $$
declare uid uuid := public.require_user(); a public.event_attendees;
begin
  if not exists (select 1 from public.events where id = p_event and organizer_id = uid) then raise exception 'forbidden' using errcode = 'P0403'; end if;
  select * into a from public.event_attendees where event_id = p_event and user_id = p_user for update;
  if not found or a.status <> 'going' then raise exception 'not_going' using errcode = 'P0409'; end if;
  update public.event_attendees
     set checked_in_at = case when p_checked_in then coalesce(checked_in_at, now()) end,
         checked_in_by = case when p_checked_in then coalesce(checked_in_by, uid) end
   where id = a.id returning * into a;
  return public.guest_json(a);
end $$;

revoke all on function public.new_pass_code(), public.guest_json(public.event_attendees), public.my_event_pass(uuid),
  public.event_guest_list(uuid), public.check_in_by_code(uuid, text), public.set_checked_in(uuid, uuid, boolean) from public, anon;
grant execute on function public.my_event_pass(uuid), public.event_guest_list(uuid), public.check_in_by_code(uuid, text),
  public.set_checked_in(uuid, uuid, boolean) to authenticated;
