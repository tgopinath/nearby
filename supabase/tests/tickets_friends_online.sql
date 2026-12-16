-- Tests for supabase/migrations/20261216000007_tickets_friends_online.sql (run: npm run test:tickets).
insert into auth.users (id, phone) values
  ('00000000-0000-0000-0000-00000000000a', '+911'), ('00000000-0000-0000-0000-00000000000b', '+912'),
  ('00000000-0000-0000-0000-00000000000c', '+913'), ('00000000-0000-0000-0000-00000000000d', '+914');
create or replace function pg_temp.as_user(u text) returns void language sql as $$ select set_config('request.jwt.claim.sub', u, false) $$;
create temp table results (name text, ok boolean, detail text);
grant all on results to authenticated;
set role authenticated;
select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
select public.complete_profile('asha', 'Asha R', '1995-01-01', 'Chennai', null, null, '["running"]', null);
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
select public.complete_profile('bala', 'Bala K', '1992-05-05', 'Chennai', null, null, '[]', null);
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
select public.complete_profile('chitra', 'Chitra M', '1990-03-03', 'Chennai', null, null, '[]', null);
select pg_temp.as_user('00000000-0000-0000-0000-00000000000d');
select public.complete_profile('deepa', 'Deepa S', '1991-04-04', 'Chennai', null, null, '[]', null);

-- ============================================================ online events
select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
insert into public.events (organizer_id, title, category, venue_name, latitude, longitude, start_time, is_online, time_zone)
values (auth.uid(), 'Online Talk', 'technology', '', 13.0, 80.27, now() + interval '2 days', true, 'Asia/Kolkata');
insert into public.events (organizer_id, title, category, venue_name, latitude, longitude, start_time)
values (auth.uid(), 'Beach Meetup', 'running', 'Beach', 13.0, 80.27, now() + interval '3 days');
insert into results select 'online_has_no_location', latitude is null and longitude is null and venue_name = 'Online', venue_name
  from public.events where title = 'Online Talk';
do $$ begin
  insert into public.events (organizer_id, title, category, venue_name, start_time) values (auth.uid(), 'Nowhere', 'running', 'X', now() + interval '1 day');
  insert into results values ('in_person_needs_location', false, 'inserted');
exception when others then insert into results values ('in_person_needs_location', sqlerrm like '%events_location_or_online%', sqlerrm); end $$;
do $$ begin
  insert into public.events (organizer_id, title, category, venue_name, start_time, is_online, time_zone) values (auth.uid(), 'Bad zone', 'technology', '', now() + interval '1 day', true, 'Mars/Olympus');
  insert into results values ('bad_time_zone', false, 'inserted');
exception when others then insert into results values ('bad_time_zone', true, sqlerrm); end $$;
do $$ begin perform public.set_online_link((select id from public.events where title = 'Online Talk'), 'http://insecure.example.com'); insert into results values ('link_must_be_https', false, 'saved');
exception when others then insert into results values ('link_must_be_https', sqlerrm = 'invalid_online_url', sqlerrm); end $$;
select public.set_online_link(id, 'https://meet.example.com/talk') from public.events where title = 'Online Talk';
insert into results select 'organizer_sees_link', public.get_event(id)->>'online_url' = 'https://meet.example.com/talk', null from public.events where title = 'Online Talk';
insert into results select 'event_json_online_fields', (public.get_event(id)->>'is_online')::boolean and public.get_event(id)->>'time_zone' = 'Asia/Kolkata', null
  from public.events where title = 'Online Talk';

select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
do $$ begin perform public.set_online_link((select id from public.events where title = 'Online Talk'), 'https://evil.example.com'); insert into results values ('link_organizer_only', false, 'saved');
exception when others then insert into results values ('link_organizer_only', sqlerrm = 'forbidden', sqlerrm); end $$;
insert into results select 'link_hidden_before_rsvp', public.get_event(id)->>'online_url' is null, null from public.events where title = 'Online Talk';
insert into results select 'link_table_hidden_before_rsvp', count(*) = 0, null from public.event_online_links;
insert into results select 'feed_excludes_online_by_default', count(*) filter (where title = 'Online Talk') = 0 and count(*) filter (where title = 'Beach Meetup') = 1, null
  from public.discover_events(13.0, 80.27, 10);
insert into results select 'feed_online_only', count(*) filter (where title = 'Online Talk') = 1 and count(*) filter (where title = 'Beach Meetup') = 0, null
  from public.discover_events(13.0, 80.27, 10, p_online => 'only');
insert into results select 'feed_online_far_away', count(*) filter (where title = 'Online Talk') = 1, null
  from public.discover_events(51.5, -0.12, 5, p_online => 'include');
select public.rsvp_event(id, 'going') from public.events where title = 'Online Talk';
insert into results select 'link_shown_when_going', public.get_event(id)->>'online_url' = 'https://meet.example.com/talk', null from public.events where title = 'Online Talk';

-- ============================================================ tickets
select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
insert into public.events (organizer_id, title, category, venue_name, latitude, longitude, start_time)
values (auth.uid(), 'Ticketed Gig', 'music', 'Hall', 13.0, 80.27, now() + interval '4 days');
create temp table gig as select id from public.events where title = 'Ticketed Gig';
grant all on gig to authenticated;
insert into results select 'set_ticket_types', jsonb_array_length(public.set_ticket_types(id,
  '[{"name":"General","price":0,"quantity":1},{"name":"VIP","price":499}]')) = 2, null from gig;

select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
do $$ begin perform public.set_ticket_types((select id from gig), '[]'); insert into results values ('ticket_types_organizer_only', false, 'changed');
exception when others then insert into results values ('ticket_types_organizer_only', sqlerrm = 'forbidden', sqlerrm); end $$;
do $$ begin insert into public.event_ticket_types (event_id, name) values ((select id from gig), 'Hack'); insert into results values ('ticket_table_not_writable', false, 'inserted');
exception when others then insert into results values ('ticket_table_not_writable', sqlerrm like 'permission denied%', sqlerrm); end $$;
do $$ begin perform public.rsvp_event((select id from gig), 'going'); insert into results values ('rsvp_needs_ticket', false, 'going without a ticket');
exception when others then insert into results values ('rsvp_needs_ticket', sqlerrm = 'ticket_required', sqlerrm); end $$;
insert into results select 'interested_without_ticket', (public.rsvp_event(id, 'interested')->>'status') = 'interested', null from gig;
do $$ begin perform public.claim_ticket((select t.id from public.event_ticket_types t join gig on gig.id = t.event_id where t.name = 'VIP'));
  insert into results values ('paid_needs_payment_provider', false, 'claimed');
exception when others then insert into results values ('paid_needs_payment_provider', sqlerrm = 'payment_required', sqlerrm); end $$;
create temp table claim as select public.claim_ticket(t.id) r, t.id tid from public.event_ticket_types t join gig on gig.id = t.event_id where t.name = 'General';
grant all on claim to authenticated;
insert into results select 'free_claim_going', r->>'status' = 'going' and (r->>'ticket_type_id')::uuid = tid, r::text from claim;
insert into results select 'claim_twice_duplicate', (public.claim_ticket(tid)->>'duplicate')::boolean, null from claim;
insert into results select 'sold_count_up', sold_count = 1, sold_count::text from public.event_ticket_types t join claim on claim.tid = t.id;
insert into results select 'event_shows_my_ticket', (public.get_event(id)->>'my_ticket_type_id')::uuid = (select tid from claim)
  and jsonb_array_length(public.get_event(id)->'ticket_types') = 2, null from gig;
insert into results select 'my_tickets_lists_pass', exists (select 1 from jsonb_array_elements(public.my_tickets()) x
  where x->'event'->>'title' = 'Ticketed Gig' and x->>'ticket_name' = 'General' and (x->>'code') ~ '^[ABCDEFGHJKMNPQRSTUVWXYZ23456789]{8}$'), public.my_tickets()::text;
insert into results select 'my_tickets_includes_online_rsvp', exists (select 1 from jsonb_array_elements(public.my_tickets()) x where x->'event'->>'title' = 'Online Talk'), null;

select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
do $$ begin perform public.claim_ticket((select tid from claim)); insert into results values ('sold_out', false, 'claimed');
exception when others then insert into results values ('sold_out', sqlerrm = 'sold_out', sqlerrm); end $$;

select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
do $$ begin perform public.set_ticket_types((select id from gig), '[{"name":"VIP","price":499}]'); insert into results values ('cannot_remove_held_type', false, 'removed');
exception when others then insert into results values ('cannot_remove_held_type', sqlerrm = 'ticket_type_in_use', sqlerrm); end $$;

select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
select public.rsvp_event(id, 'cancelled') from gig;
insert into results select 'cancel_releases_ticket', sold_count = 0, sold_count::text from public.event_ticket_types t join claim on claim.tid = t.id;
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
insert into results select 'released_ticket_claimable', (public.claim_ticket(tid)->>'status') = 'going', null from claim;

-- ============================================================ friends going + privacy
-- B follows C and D. C and D are going to the Beach Meetup.
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
select public.rsvp_event(id, 'going') from public.events where title = 'Beach Meetup';
select pg_temp.as_user('00000000-0000-0000-0000-00000000000d');
select public.rsvp_event(id, 'going') from public.events where title = 'Beach Meetup';
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
insert into public.follows (following_id) values ('00000000-0000-0000-0000-00000000000c'), ('00000000-0000-0000-0000-00000000000d');
create temp table beach as select id from public.events where title = 'Beach Meetup';
grant all on beach to authenticated;
insert into results select 'friends_going_lists_both', jsonb_array_length(public.friends_going(id)) = 2, public.friends_going(id)::text from beach;
insert into results select 'event_friends_count_and_preview', (public.get_event(id)->>'friends_going')::int = 2 and jsonb_array_length(public.get_event(id)->'friends_preview') = 2, null from beach;
insert into results select 'friends_events_lists_beach', exists (select 1 from jsonb_array_elements(public.friends_events(13.0, 80.27)) x
  where x->>'title' = 'Beach Meetup' and (x->>'friends_going')::int = 2), null;

-- D: only me. C: people I follow (C doesn't follow B yet).
select pg_temp.as_user('00000000-0000-0000-0000-00000000000d');
update public.user_preferences set privacy_settings = privacy_settings || '{"attendance_visibility":"nobody","show_attendance":false}' where user_id = auth.uid();
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
update public.user_preferences set privacy_settings = privacy_settings || '{"attendance_visibility":"following"}' where user_id = auth.uid();
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
insert into results select 'only_me_and_following_hidden', jsonb_array_length(public.friends_going(id)) = 0, public.friends_going(id)::text from beach;
insert into results select 'hidden_from_counts', (public.get_event(id)->>'friends_going')::int = 0 and jsonb_array_length(public.get_event(id)->'attendee_preview') = 0, null from beach;
insert into results select 'hidden_from_attendee_list', jsonb_array_length(public.event_attendees_list(id)) = 0, null from beach;
insert into results select 'hidden_from_table_reads', count(*) = 0, null from public.event_attendees a join beach on beach.id = a.event_id where a.user_id <> auth.uid();
insert into results select 'friends_events_hides_them', not exists (select 1 from jsonb_array_elements(public.friends_events()) x where x->>'title' = 'Beach Meetup'), null;
-- C follows B back: B may now see C
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
insert into public.follows (following_id) values ('00000000-0000-0000-0000-00000000000b');
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
insert into results select 'following_setting_shows_to_followed', (select array_agg(x->>'username') from jsonb_array_elements(public.friends_going(id)) x) = array['chitra'], public.friends_going(id)::text from beach;
-- A (not followed by C) still can't see C
select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
insert into results select 'organizer_still_sees_everyone', jsonb_array_length(public.event_attendees_list(id)) = 2, null from beach;
insert into results select 'older_saves_default_everyone', public.attendance_visible_to('00000000-0000-0000-0000-00000000000a', '00000000-0000-0000-0000-00000000000b'), null;

reset role;
select name, ok, detail from results order by ok, name;
