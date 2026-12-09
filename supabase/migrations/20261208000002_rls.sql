-- Nearby — Row Level Security. Every user-facing table has RLS on.
-- Rule of thumb: reads are scoped by visibility/membership/blocks; writes are scoped by auth.uid();
-- anything that changes counters, capacity or someone else's row goes through a security-definer RPC.

do $$ declare t text; begin
  for t in select unnest(array[
    'categories','external_providers','profiles','profile_private','admin_users','user_blocks','places',
    'communities','community_members','events','event_attendees','activities','activity_participants',
    'community_posts','poll_options','poll_votes','follows','conversations','conversation_members','messages',
    'saved_items','notifications','reports','device_tokens','user_preferences','subscriptions','referrals',
    'regional_pricing','plan_limits','rate_limits','provider_runs','provider_coverage','daily_activity',
    'search_log','banned_users','admin_audit_log','geocode_cache'])
  loop execute format('alter table public.%I enable row level security', t); end loop;
end $$;

-- Definer helpers so policies on parent/child tables never reference each other (no RLS recursion).
create or replace function public.is_event_attendee(eid uuid) returns boolean language sql stable security definer set search_path = public as $$
  select exists (select 1 from public.event_attendees where event_id = eid and user_id = auth.uid()) $$;
create or replace function public.event_organizer(eid uuid) returns uuid language sql stable security definer set search_path = public as $$
  select organizer_id from public.events where id = eid $$;
create or replace function public.is_activity_participant(aid uuid) returns boolean language sql stable security definer set search_path = public as $$
  select exists (select 1 from public.activity_participants where activity_id = aid and user_id = auth.uid()) $$;
create or replace function public.activity_creator(aid uuid) returns uuid language sql stable security definer set search_path = public as $$
  select creator_id from public.activities where id = aid $$;
create or replace function public.activity_is_public(aid uuid) returns boolean language sql stable security definer set search_path = public as $$
  select coalesce((select visibility = 'public' from public.activities where id = aid), false) $$;
create or replace function public.community_is_public(cid uuid) returns boolean language sql stable security definer set search_path = public as $$
  select coalesce((select visibility = 'public' from public.communities where id = cid), false) $$;
create or replace function public.has_open_membership(cid uuid) returns boolean language sql stable security definer set search_path = public as $$
  select exists (select 1 from public.community_members where community_id = cid and user_id = auth.uid() and membership_status in ('pending','invited')) $$;
create or replace function public.shows_attendance(uid uuid) returns boolean language sql stable security definer set search_path = public as $$
  select coalesce((select (privacy_settings->>'show_attendance')::boolean from public.user_preferences where user_id = uid), true) $$;
create or replace function public.post_visible(pid uuid) returns boolean language sql stable security definer set search_path = public as $$
  select exists (select 1 from public.community_posts p where p.id = pid and p.status = 'published'
    and (public.community_is_public(p.community_id) or public.is_community_member(p.community_id))) $$;
grant execute on function public.is_event_attendee, public.event_organizer, public.is_activity_participant, public.activity_creator,
  public.activity_is_public, public.community_is_public, public.has_open_membership, public.shows_attendance, public.post_visible to authenticated;

-- reference data: readable by everyone signed in, writable by admins (via RPC)
create policy categories_read on public.categories for select using (true);
create policy providers_read on public.external_providers for select using (true);
create policy pricing_read on public.regional_pricing for select using (true);
create policy plan_limits_read on public.plan_limits for select using (true);
create policy places_read on public.places for select to authenticated using (true);

-- profiles
-- Own row (and admins) only. Everyone else reads public.public_profiles, a view that applies
-- visibility masking and block filtering (views run as owner, so they can see all rows).
create policy profiles_read on public.profiles for select to authenticated using (id = auth.uid() or public.is_admin());

create or replace view public.public_profiles as
select p.id, p.username, p.full_name, p.avatar_url, p.is_verified, p.is_premium,
  case when v.can_see then p.bio end as bio,
  case when v.can_see then p.city end as city,
  case when v.can_see then p.interests else '[]'::jsonb end as interests,
  case when v.can_see then p.follower_count end as follower_count,
  case when v.can_see then p.following_count end as following_count,
  p.profile_visibility, v.can_see as details_visible, p.created_at
from public.profiles p
cross join lateral (select (p.id = auth.uid() or p.profile_visibility = 'public'
  or (p.profile_visibility = 'followers' and exists (select 1 from public.follows f where f.follower_id = auth.uid() and f.following_id = p.id))) as can_see) v
where p.is_active and auth.uid() is not null and not public.is_blocked_between(p.id, auth.uid())
  and not exists (select 1 from public.banned_users b where b.user_id = p.id and (b.banned_until is null or b.banned_until > now()));
grant select on public.public_profiles to authenticated;

create policy profiles_insert on public.profiles for insert to authenticated with check (id = auth.uid());
create policy profiles_update on public.profiles for update to authenticated using (id = auth.uid()) with check (id = auth.uid());
-- columns a user may not change themselves
revoke update (is_verified, is_premium, premium_until, follower_count, following_count, referral_code) on public.profiles from authenticated;

create policy private_owner on public.profile_private for all to authenticated using (user_id = auth.uid()) with check (user_id = auth.uid());
create policy admin_users_self on public.admin_users for select to authenticated using (user_id = auth.uid() or public.is_admin());

-- blocks
create policy blocks_own on public.user_blocks for all to authenticated using (blocker_id = auth.uid()) with check (blocker_id = auth.uid());

-- communities
create policy communities_read on public.communities for select to authenticated using (
  status <> 'removed' and (visibility = 'public' or public.is_community_member(id) or owner_id = auth.uid()
    or public.has_open_membership(id))
  or public.is_admin()
);
-- private communities stay discoverable by name/cover only through discover_communities(), never their feed.
create policy communities_insert on public.communities for insert to authenticated with check (owner_id = auth.uid());
create policy communities_update on public.communities for update to authenticated
  using (owner_id = auth.uid() or public.community_role(id, auth.uid()) = 'admin')
  with check (owner_id = auth.uid() or public.community_role(id, auth.uid()) = 'admin');
create policy communities_delete on public.communities for delete to authenticated using (owner_id = auth.uid());
revoke update (member_count, is_featured, owner_id) on public.communities from authenticated;

create policy members_read on public.community_members for select to authenticated using (
  user_id = auth.uid() or public.is_community_member(community_id)
  or public.community_is_public(community_id)
);
-- all membership writes go through RPCs (join_community, decide_membership, set_member_role, leave_community)

-- events
create policy events_read on public.events for select to authenticated using (
  (status in ('published','cancelled','completed') and (
     visibility = 'public'
     or organizer_id = auth.uid()
     or public.is_event_attendee(id)
     or (community_id is not null and public.is_community_member(community_id))
  ) and (organizer_id is null or not public.is_blocked_between(organizer_id, auth.uid())))
  or organizer_id = auth.uid() or public.is_admin()
);
create policy events_insert on public.events for insert to authenticated with check (
  organizer_id = auth.uid() and source = 'nearby'
  and (community_id is null or public.is_community_staff(community_id))
);
create policy events_update on public.events for update to authenticated using (organizer_id = auth.uid()) with check (organizer_id = auth.uid() and source = 'nearby');
create policy events_delete on public.events for delete to authenticated using (organizer_id = auth.uid());
revoke update (going_count, interested_count, view_count, save_count, is_featured, is_sponsored, source, external_event_id, organizer_id) on public.events from authenticated;

create policy attendees_read on public.event_attendees for select to authenticated using (
  user_id = auth.uid()
  or public.event_organizer(event_id) = auth.uid()
  or (status = 'going' and public.shows_attendance(user_id))
);
-- writes via rsvp_event()

-- activities
create policy activities_read on public.activities for select to authenticated using (
  (status in ('published','cancelled','completed') and (visibility = 'public' or creator_id = auth.uid()
     or public.is_activity_participant(id)
     or (community_id is not null and public.is_community_member(community_id)))
   and not public.is_blocked_between(creator_id, auth.uid()))
  or creator_id = auth.uid() or public.is_admin()
);
create policy activities_insert on public.activities for insert to authenticated with check (creator_id = auth.uid());
create policy activities_update on public.activities for update to authenticated using (creator_id = auth.uid()) with check (creator_id = auth.uid());
create policy activities_delete on public.activities for delete to authenticated using (creator_id = auth.uid());
revoke update (participant_count, creator_id) on public.activities from authenticated;

create policy participants_read on public.activity_participants for select to authenticated using (
  user_id = auth.uid()
  or public.activity_creator(activity_id) = auth.uid()
  or (status = 'approved' and public.activity_is_public(activity_id))
);

-- posts & polls
create policy posts_read on public.community_posts for select to authenticated using (
  status = 'published' and (public.is_community_member(community_id)
    or public.community_is_public(community_id))
  and not public.is_blocked_between(author_id, auth.uid())
);
create policy posts_insert on public.community_posts for insert to authenticated with check (
  author_id = auth.uid() and public.is_community_member(community_id));
create policy posts_update on public.community_posts for update to authenticated
  using (author_id = auth.uid() or public.is_community_staff(community_id));
create policy posts_delete on public.community_posts for delete to authenticated
  using (author_id = auth.uid() or public.is_community_staff(community_id));

create policy poll_options_read on public.poll_options for select to authenticated using (
  public.post_visible(post_id)
);
create policy poll_votes_own on public.poll_votes for select to authenticated using (user_id = auth.uid());

-- follows
create policy follows_read on public.follows for select to authenticated using (true);
create policy follows_insert on public.follows for insert to authenticated with check (
  follower_id = auth.uid() and not public.is_blocked_between(follower_id, following_id));
create policy follows_delete on public.follows for delete to authenticated using (follower_id = auth.uid());

-- messaging
create policy conversations_read on public.conversations for select to authenticated using (public.is_conversation_member(id));
create policy conv_members_read on public.conversation_members for select to authenticated using (public.is_conversation_member(conversation_id));
create policy conv_members_update_self on public.conversation_members for update to authenticated
  using (user_id = auth.uid()) with check (user_id = auth.uid());
create policy messages_read on public.messages for select to authenticated using (
  public.is_conversation_member(conversation_id) and not public.is_blocked_between(sender_id, auth.uid()));
create policy messages_insert on public.messages for insert to authenticated with check (
  sender_id = auth.uid() and public.is_conversation_member(conversation_id));
create policy messages_soft_delete on public.messages for update to authenticated using (sender_id = auth.uid()) with check (sender_id = auth.uid());

-- personal tables
create policy saved_own on public.saved_items for all to authenticated using (user_id = auth.uid()) with check (user_id = auth.uid());
create policy notifications_own_read on public.notifications for select to authenticated using (user_id = auth.uid());
create policy notifications_own_update on public.notifications for update to authenticated using (user_id = auth.uid()) with check (user_id = auth.uid());
create policy notifications_own_delete on public.notifications for delete to authenticated using (user_id = auth.uid());
create policy reports_insert on public.reports for insert to authenticated with check (reporter_id = auth.uid());
create policy reports_read on public.reports for select to authenticated using (reporter_id = auth.uid() or public.is_admin());
create policy tokens_own on public.device_tokens for all to authenticated using (user_id = auth.uid()) with check (user_id = auth.uid());
create policy prefs_own on public.user_preferences for all to authenticated using (user_id = auth.uid()) with check (user_id = auth.uid());
create policy subs_own on public.subscriptions for select to authenticated using (user_id = auth.uid() or public.is_admin());
create policy referrals_own on public.referrals for select to authenticated using (referrer_id = auth.uid() or referred_id = auth.uid());
create policy daily_activity_own on public.daily_activity for insert to authenticated with check (user_id = auth.uid());

-- ops tables: admin read only (writes by service role / RPCs)
create policy provider_runs_admin on public.provider_runs for select to authenticated using (public.is_admin());
create policy coverage_admin on public.provider_coverage for select to authenticated using (public.is_admin());
create policy banned_admin on public.banned_users for select to authenticated using (public.is_admin() or user_id = auth.uid());
create policy audit_admin on public.admin_audit_log for select to authenticated using (public.admin_role_of(auth.uid()) = 'super_admin');
-- rate_limits, search_log, geocode_cache: no policies => only service role / definer functions.

-- ---------------------------------------------------------------- storage buckets
insert into storage.buckets (id, name, public, file_size_limit, allowed_mime_types) values
  ('avatars', 'avatars', true, 3145728, array['image/jpeg','image/png','image/webp']),
  ('covers', 'covers', true, 5242880, array['image/jpeg','image/png','image/webp']),
  ('chat-media', 'chat-media', false, 5242880, array['image/jpeg','image/png','image/webp'])
on conflict (id) do nothing;

-- Files live under <bucket>/<auth.uid()>/... so ownership is the first path segment.
create policy storage_public_read on storage.objects for select using (bucket_id in ('avatars','covers'));
create policy storage_own_write on storage.objects for insert to authenticated
  with check (bucket_id in ('avatars','covers','chat-media') and (storage.foldername(name))[1] = auth.uid()::text);
create policy storage_own_update on storage.objects for update to authenticated
  using ((storage.foldername(name))[1] = auth.uid()::text);
create policy storage_own_delete on storage.objects for delete to authenticated
  using ((storage.foldername(name))[1] = auth.uid()::text);
-- chat-media/<uid>/<conversation_id>/file — readable by members of that conversation
create policy storage_chat_read on storage.objects for select to authenticated using (
  bucket_id = 'chat-media' and public.is_conversation_member(((storage.foldername(name))[2])::uuid));
