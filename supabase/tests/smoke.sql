-- Behavioral smoke test for the core rules. Runs as the `authenticated` role with a fake JWT subject.
insert into auth.users (id, phone) values
  ('00000000-0000-0000-0000-00000000000a', '+911'), ('00000000-0000-0000-0000-00000000000b', '+912'),
  ('00000000-0000-0000-0000-00000000000c', '+913');
create or replace function pg_temp.as_user(u text) returns void language sql as $$ select set_config('request.jwt.claim.sub', u, false) $$;
create temp table results (name text, ok boolean, detail text);
grant all on results to authenticated;
set role authenticated;

select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
select public.complete_profile('asha', 'Asha R', '1995-01-01', 'Chennai', 'Adyar', 'Runner', '["running"]', null);
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
select public.complete_profile('bala', 'Bala K', '1992-05-05', 'Chennai', null, null, '["cricket"]', null);
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
-- under 18 must fail
do $$ begin perform public.complete_profile('kid', 'Kid', (current_date - interval '10 years')::date, 'Chennai', null, null, '[]', null);
  insert into results values ('under18_rejected', false, 'accepted');
exception when others then insert into results values ('under18_rejected', sqlerrm = 'must_be_18', sqlerrm); end $$;
select public.complete_profile('chitra', 'Chitra M', '1990-03-03', 'Chennai', null, null, '[]', null);
-- duplicate username
do $$ begin perform public.complete_profile('ASHA', 'X', '1990-01-01', 'C', null, null, '[]', null); insert into results values ('username_unique', false, 'accepted');
exception when others then insert into results values ('username_unique', sqlerrm = 'username_taken', sqlerrm); end $$;
select public.complete_profile('chitra', 'Chitra M', '1990-03-03', 'Chennai', null, null, '[]', null);

-- A creates an event with capacity 1
select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
insert into public.events (organizer_id, title, category, venue_name, latitude, longitude, start_time, capacity)
values (auth.uid(), 'Sunrise 5K', 'running', 'Besant Nagar Beach', 13.0003, 80.2667, now() + interval '2 days', 1);
insert into results select 'event_group_chat_created', conversation_id is not null, null from public.events where title = 'Sunrise 5K';
-- A cannot spoof organizer
do $$ begin insert into public.events (organizer_id, title, category, venue_name, latitude, longitude, start_time)
  values ('00000000-0000-0000-0000-00000000000b', 'Spoof', 'music', 'X', 13, 80, now() + interval '1 day'); insert into results values ('rls_no_spoof', false, 'inserted');
exception when others then insert into results values ('rls_no_spoof', true, sqlerrm); end $$;

-- B goes (fills capacity), C gets waitlisted, B duplicate is idempotent
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
insert into results select 'rsvp_going', (public.rsvp_event(id, 'going')->>'status') = 'going', null from public.events where title = 'Sunrise 5K';
insert into results select 'rsvp_duplicate', (public.rsvp_event(id, 'going')->>'duplicate')::boolean, null from public.events where title = 'Sunrise 5K';
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
insert into results select 'capacity_waitlist', (public.rsvp_event(id, 'going')->>'status') = 'waitlisted', null from public.events where title = 'Sunrise 5K';
-- B cancels -> C promoted
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
select public.rsvp_event(id, 'cancelled') from public.events where title = 'Sunrise 5K';
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
insert into results select 'waitlist_promoted', a.status = 'going', e.going_count::text from public.event_attendees a join public.events e on e.id = a.event_id
  where e.title = 'Sunrise 5K' and a.user_id = auth.uid();
insert into results select 'promotion_notified', count(*) = 1, null from public.notifications where type = 'join_approved';

-- geo feed: within 5 km of Chennai centre finds it; within 1 km of Bangalore does not
insert into results select 'feed_radius_hit', count(*) = 1, max(distance_km)::text from public.discover_events(13.0827, 80.2707, 25);
insert into results select 'feed_radius_miss', count(*) = 0, null from public.discover_events(12.97, 77.59, 5);
insert into results select 'search_typo', count(*) >= 1, string_agg(title, ',') from public.search_all('sunrse 5k', 13.08, 80.27);

-- activity with approval and max 2 (creator counts as one)
select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
insert into public.activities (title, category, latitude, longitude, meeting_place, start_time, max_participants, requires_approval)
values ('Need 1 badminton partner', 'badminton', 13.01, 80.25, 'Adyar Indoor Stadium', now() + interval '1 day', 2, true);
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
insert into results select 'activity_pending', (public.join_activity(id)->>'status') = 'pending', null from public.activities where title like 'Need 1%';
select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
select public.decide_activity_request(p.id, true) from public.activity_participants p join public.activities a on a.id = p.activity_id
  where a.title like 'Need 1%' and p.status = 'pending';
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
do $$ begin perform public.join_activity((select id from public.activities where title like 'Need 1%')); insert into results values ('activity_full', false, 'joined');
exception when others then insert into results values ('activity_full', sqlerrm = 'activity_full', sqlerrm); end $$;

-- private community requires approval
select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
insert into public.communities (name, category, visibility) values ('Chennai Runners', 'running', 'private');
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
insert into results select 'private_community_pending', (public.join_community(id)->>'status') = 'pending', null from public.discover_communities(13.08, 80.27) where name = 'Chennai Runners';
insert into results select 'private_feed_hidden', jsonb_array_length(public.community_feed(id)) = 0, null from public.discover_communities(13.08, 80.27) where name = 'Chennai Runners';

-- DMs: default 'followers' setting blocks a stranger; following unlocks; blocking blocks
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
do $$ begin perform public.get_or_create_direct('00000000-0000-0000-0000-00000000000a'); insert into results values ('dm_privacy', false, 'created');
exception when others then insert into results values ('dm_privacy', sqlerrm = 'dm_not_allowed', sqlerrm); end $$;
insert into public.follows (following_id) values ('00000000-0000-0000-0000-00000000000a');
insert into results select 'follow_counter', follower_count = 1, null from public.public_profiles where username = 'asha';
insert into results values ('dm_after_follow', public.get_or_create_direct('00000000-0000-0000-0000-00000000000a') is not null, null);
insert into public.messages (conversation_id, content) select public.get_or_create_direct('00000000-0000-0000-0000-00000000000a'), 'Hi! Running Sunday?';
select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
insert into results select 'message_notification', count(*) = 1, null from public.notifications where type = 'message';
insert into public.user_blocks (blocked_id) values ('00000000-0000-0000-0000-00000000000c');
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
do $$ begin insert into public.messages (conversation_id, content) select public.get_or_create_direct('00000000-0000-0000-0000-00000000000a'), 'still there?'; insert into results values ('block_stops_dm', false, 'sent');
exception when others then insert into results values ('block_stops_dm', sqlerrm = 'blocked', sqlerrm); end $$;
insert into results select 'blocked_profile_hidden', count(*) = 0, null from public.public_profiles where username = 'asha';
-- private DOB never readable by others
insert into results select 'dob_private', count(*) = 1, null from public.profile_private;

-- admin functions refuse non-admins
do $$ begin perform public.admin_metrics(); insert into results values ('admin_guard', false, 'allowed');
exception when others then insert into results values ('admin_guard', sqlerrm = 'admin_forbidden', sqlerrm); end $$;

-- free plan limit: 3 events / month
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
do $$ declare i int; begin
  for i in 1..4 loop insert into public.events (organizer_id, title, category, venue_name, latitude, longitude, start_time) values (auth.uid(), 'Meetup ' || i, 'technology', 'Hub', 13.05, 80.24, now() + interval '3 days'); end loop;
  insert into results values ('plan_limit', false, 'created 4');
exception when others then insert into results values ('plan_limit', sqlerrm like 'plan_limit_events%', sqlerrm); end $$;
insert into results select 'export_data', (public.export_my_data()->'profile'->>'username') = 'bala', null;

-- list RPCs respect privacy
select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
-- A blocked C (the only remaining attendee) earlier, so C must be hidden from A's attendee list
insert into results select 'attendees_hide_blocked_users', jsonb_array_length(public.event_attendees_list(id)) = 0, null from public.events where title = 'Sunrise 5K';
insert into results select 'organizer_sees_requests', jsonb_array_length(public.activity_participants_list(id)) = 2, null from public.activities where title like 'Need 1%';
insert into results select 'my_events_lists_own', jsonb_array_length(public.my_events()) >= 1, null;
insert into results select 'get_activity_shape', (public.get_activity(id)->>'creator_name') = 'Asha R', null from public.activities where title like 'Need 1%';
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
do $$ begin perform public.community_members_list((select id from public.communities where name = 'Chennai Runners'), 'pending'); insert into results values ('pending_list_staff_only', false, 'listed');
exception when others then insert into results values ('pending_list_staff_only', sqlerrm = 'forbidden', sqlerrm); end $$;

reset role;
select name, ok, detail from results order by ok, name;
