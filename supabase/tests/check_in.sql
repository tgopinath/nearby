-- Smoke test for supabase/migrations/20261215000006_check_in.sql (run: npm run test:check-in).
insert into auth.users (id, phone) values
  ('00000000-0000-0000-0000-00000000000a', '+911'), ('00000000-0000-0000-0000-00000000000b', '+912'), ('00000000-0000-0000-0000-00000000000c', '+913');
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

select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
insert into public.events (organizer_id, title, category, venue_name, latitude, longitude, start_time)
values (auth.uid(), 'Door Test', 'running', 'Beach', 13.0, 80.27, now() + interval '2 days');

-- B is going, C only interested
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
select public.rsvp_event(id, 'going') from public.events where title = 'Door Test';
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
select public.rsvp_event(id, 'interested') from public.events where title = 'Door Test';
do $$ begin perform public.my_event_pass((select id from public.events where title = 'Door Test')); insert into results values ('pass_needs_going', false, 'issued');
exception when others then insert into results values ('pass_needs_going', sqlerrm = 'not_going', sqlerrm); end $$;
do $$ begin perform public.event_guest_list((select id from public.events where title = 'Door Test')); insert into results values ('door_list_organizer_only', false, 'listed');
exception when others then insert into results values ('door_list_organizer_only', sqlerrm = 'forbidden', sqlerrm); end $$;

select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
create temp table pass as select public.my_event_pass(id) p, id from public.events where title = 'Door Test';
grant all on pass to authenticated;
insert into results select 'pass_code_shape', (p->>'code') ~ '^[ABCDEFGHJKMNPQRSTUVWXYZ23456789]{8}$', p->>'code' from pass;
insert into results select 'pass_is_stable', (public.my_event_pass(id)->>'code') = (p->>'code'), null from pass;
do $$ begin perform public.check_in_by_code((select id from pass), (select p->>'code' from pass)); insert into results values ('guest_cannot_self_check_in', false, 'allowed');
exception when others then insert into results values ('guest_cannot_self_check_in', sqlerrm = 'forbidden', sqlerrm); end $$;

select pg_temp.as_user('00000000-0000-0000-0000-00000000000a');
insert into results select 'door_list_going_only', jsonb_array_length(public.event_guest_list(id)) = 1, public.event_guest_list(id)::text from pass;
do $$ begin perform public.check_in_by_code((select id from pass), 'ABCD2345'); insert into results values ('wrong_code', false, 'checked in');
exception when others then insert into results values ('wrong_code', sqlerrm = 'pass_not_found', sqlerrm); end $$;
insert into results select 'check_in_by_code', (public.check_in_by_code(id, lower(substr(p->>'code', 1, 4) || '-' || substr(p->>'code', 5)))->>'checked_in_at') is not null, null from pass;
insert into results select 'check_in_twice_keeps_time',
  (public.check_in_by_code(id, p->>'code')->>'checked_in_at') = (public.event_guest_list(id)->0->>'checked_in_at'), null from pass;
insert into results select 'undo_check_in', (public.set_checked_in(id, '00000000-0000-0000-0000-00000000000b', false)->>'checked_in_at') is null, null from pass;
insert into results select 'check_in_by_name', (public.set_checked_in(id, '00000000-0000-0000-0000-00000000000b', true)->>'checked_in_at') is not null, null from pass;
do $$ begin perform public.set_checked_in((select id from pass), '00000000-0000-0000-0000-00000000000c', true); insert into results values ('interested_not_checked_in', false, 'allowed');
exception when others then insert into results values ('interested_not_checked_in', sqlerrm = 'not_going', sqlerrm); end $$;
select pg_temp.as_user('00000000-0000-0000-0000-00000000000b');
insert into results select 'pass_shows_check_in', (public.my_event_pass(id)->>'checked_in_at') is not null, null from pass;

-- another user can't read pass codes from the table
select pg_temp.as_user('00000000-0000-0000-0000-00000000000c');
do $$ begin perform pass_code from public.event_attendees limit 1; insert into results values ('pass_code_not_selectable', false, 'readable');
exception when others then insert into results values ('pass_code_not_selectable', sqlerrm like 'permission denied%', sqlerrm); end $$;
insert into results select 'other_columns_still_readable', count(*) >= 0, null from (select id, status from public.event_attendees) x;

reset role;
select name, ok, detail from results order by ok, name;
