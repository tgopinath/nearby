-- Nearby — list RPCs. People data is always read through public_profiles (privacy masking + block filtering).

create or replace function public.get_activity(p_id uuid, p_lat double precision default null, p_lng double precision default null)
returns jsonb language plpgsql stable security definer set search_path = public, extensions as $$
declare a public.activities; uid uuid := auth.uid();
begin
  select * into a from public.activities where id = p_id and status <> 'removed';
  if not found or public.is_blocked_between(a.creator_id, uid) then raise exception 'not_found' using errcode = 'P0404'; end if;
  if a.visibility = 'private' and a.creator_id <> uid and not public.is_activity_participant(a.id)
     and not (a.community_id is not null and public.is_community_member(a.community_id)) then
    raise exception 'not_found' using errcode = 'P0404';
  end if;
  return to_jsonb(a) - 'location' || jsonb_build_object(
    'creator_name', p.full_name, 'creator_username', p.username, 'creator_avatar', p.avatar_url, 'creator_verified', p.is_verified,
    'distance_km', case when p_lat is null then null else public.round_km(st_distance(a.location, public.make_point(p_lat, p_lng))) end,
    'my_status', (select status from public.activity_participants where activity_id = a.id and user_id = uid),
    'is_saved', exists (select 1 from public.saved_items where user_id = uid and item_type = 'activity' and item_id = a.id))
  from public.profiles p where p.id = a.creator_id;
end $$;

create or replace function public.event_attendees_list(p_event uuid)
returns jsonb language sql stable security definer set search_path = public as $$
  select coalesce(jsonb_agg(jsonb_build_object('user', jsonb_build_object('id', u.id, 'full_name', u.full_name, 'username', u.username,
      'avatar_url', u.avatar_url, 'is_verified', u.is_verified), 'status', a.status) order by a.joined_at), '[]')
  from public.event_attendees a join public.public_profiles u on u.id = a.user_id
  join public.events e on e.id = a.event_id
  where a.event_id = p_event and a.status <> 'cancelled'
    and (e.organizer_id = auth.uid() or (a.status = 'going' and public.shows_attendance(a.user_id)) or a.user_id = auth.uid())
$$;

create or replace function public.activity_participants_list(p_activity uuid)
returns jsonb language sql stable security definer set search_path = public as $$
  select coalesce(jsonb_agg(jsonb_build_object('id', p.id, 'user_id', p.user_id, 'status', p.status, 'message',
      case when x.creator_id = auth.uid() then p.message end,
      'user', jsonb_build_object('id', u.id, 'full_name', u.full_name, 'username', u.username, 'avatar_url', u.avatar_url, 'is_verified', u.is_verified))
      order by p.status, p.joined_at), '[]')
  from public.activity_participants p join public.public_profiles u on u.id = p.user_id join public.activities x on x.id = p.activity_id
  where p.activity_id = p_activity
    and (x.creator_id = auth.uid() or p.status = 'approved' or p.user_id = auth.uid())
    and p.status in ('pending','approved')
$$;

create or replace function public.community_members_list(p_community uuid, p_status public.membership_status default 'active')
returns jsonb language plpgsql stable security definer set search_path = public as $$
begin
  if p_status <> 'active' and not public.is_community_staff(p_community) then raise exception 'forbidden' using errcode = 'P0403'; end if;
  if not public.community_is_public(p_community) and not public.is_community_member(p_community) then return '[]'::jsonb; end if;
  return (select coalesce(jsonb_agg(jsonb_build_object('id', m.id, 'user_id', m.user_id, 'role', m.role, 'membership_status', m.membership_status,
      'user', jsonb_build_object('id', u.id, 'full_name', u.full_name, 'username', u.username, 'avatar_url', u.avatar_url, 'is_verified', u.is_verified))
      order by case m.role when 'owner' then 0 when 'admin' then 1 when 'moderator' then 2 else 3 end, m.joined_at), '[]')
    from public.community_members m join public.public_profiles u on u.id = m.user_id
    where m.community_id = p_community and m.membership_status = p_status);
end $$;

create or replace function public.list_follows(p_user uuid, p_following boolean)
returns jsonb language plpgsql stable security definer set search_path = public as $$
declare vis text;
begin
  select profile_visibility into vis from public.profiles where id = p_user;
  if p_user <> auth.uid() and vis = 'private' then return '[]'::jsonb; end if;
  return (select coalesce(jsonb_agg(jsonb_build_object('id', u.id, 'full_name', u.full_name, 'username', u.username, 'avatar_url', u.avatar_url, 'is_verified', u.is_verified)
      order by f.created_at desc), '[]')
    from public.follows f join public.public_profiles u on u.id = case when p_following then f.following_id else f.follower_id end
    where (p_following and f.follower_id = p_user) or (not p_following and f.following_id = p_user));
end $$;

create or replace function public.my_blocked_users()
returns jsonb language sql stable security definer set search_path = public as $$
  select coalesce(jsonb_agg(jsonb_build_object('id', p.id, 'full_name', p.full_name, 'username', p.username, 'avatar_url', p.avatar_url) order by b.created_at desc), '[]')
  from public.user_blocks b join public.profiles p on p.id = b.blocked_id where b.blocker_id = auth.uid()
$$;

-- Events I organize or RSVP'd to, as feed cards.
create or replace function public.my_events()
returns jsonb language sql stable security definer set search_path = public as $$
  select coalesce(jsonb_agg(to_jsonb(e) - 'location' - 'dedupe_key' || jsonb_build_object(
      'my_rsvp', a.status, 'organizer_name', o.full_name, 'organizer_avatar', o.avatar_url, 'is_saved',
      exists (select 1 from public.saved_items s where s.user_id = auth.uid() and s.item_type = 'event' and s.item_id = e.id))
    order by e.start_time desc), '[]')
  from public.events e left join public.event_attendees a on a.event_id = e.id and a.user_id = auth.uid()
  left join public.profiles o on o.id = e.organizer_id
  where e.organizer_id = auth.uid() or (a.status is not null and a.status <> 'cancelled')
$$;

create or replace function public.my_activities()
returns jsonb language sql stable security definer set search_path = public as $$
  select coalesce(jsonb_agg(to_jsonb(x) - 'location' || jsonb_build_object('my_status', p.status, 'creator_name', o.full_name, 'creator_avatar', o.avatar_url)
    order by x.start_time desc), '[]')
  from public.activities x left join public.activity_participants p on p.activity_id = x.id and p.user_id = auth.uid()
  join public.profiles o on o.id = x.creator_id
  where x.status <> 'removed' and (x.creator_id = auth.uid() or p.status in ('approved','pending'))
$$;

grant execute on function public.get_activity, public.event_attendees_list, public.activity_participants_list, public.community_members_list,
  public.list_follows, public.my_blocked_users, public.my_events, public.my_activities to authenticated;
