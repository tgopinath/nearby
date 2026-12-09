-- Nearby — core schema
-- Postgres 15 on Supabase. Run with `supabase db push` (see docs/SETUP.md).

create extension if not exists postgis with schema extensions;
create extension if not exists pg_trgm with schema extensions;
create extension if not exists citext with schema extensions;

-- ---------------------------------------------------------------- enums
create type public.visibility as enum ('public', 'private');
create type public.content_status as enum ('draft', 'published', 'cancelled', 'completed', 'removed');
create type public.rsvp_status as enum ('interested', 'going', 'maybe', 'cancelled', 'waitlisted');
create type public.participant_status as enum ('pending', 'approved', 'rejected', 'left', 'removed');
create type public.member_role as enum ('owner', 'admin', 'moderator', 'member');
create type public.membership_status as enum ('pending', 'invited', 'active', 'rejected', 'left', 'banned');
create type public.post_type as enum ('text', 'image', 'poll', 'event', 'activity');
create type public.conversation_type as enum ('direct', 'event', 'activity', 'community');
create type public.saved_item_type as enum ('event', 'activity', 'community', 'place');
create type public.report_status as enum ('open', 'reviewing', 'actioned', 'dismissed');
create type public.registration_method as enum ('rsvp', 'approval', 'external');
create type public.admin_role as enum ('super_admin', 'moderator', 'support_admin');

-- ---------------------------------------------------------------- helpers
create or replace function public.touch_updated_at() returns trigger
language plpgsql as $$ begin new.updated_at = now(); return new; end $$;

create or replace function public.make_point(lat double precision, lng double precision)
returns extensions.geography language sql immutable as $$
  select case when lat is null or lng is null then null
    else extensions.st_setsrid(extensions.st_makepoint(lng, lat), 4326)::extensions.geography end
$$;

-- ---------------------------------------------------------------- reference data
create table public.categories (
  slug text primary key,
  label text not null,
  parent_slug text references public.categories(slug) on delete set null,
  icon text not null default 'sparkles',
  sort_order int not null default 100,
  is_active boolean not null default true
);

create table public.external_providers (
  id text primary key,                       -- 'ticketmaster'
  display_name text not null,
  is_enabled boolean not null default true,
  attribution text not null,
  daily_quota int not null default 5000,
  last_success_at timestamptz,
  last_error text,
  updated_at timestamptz not null default now()
);

-- ---------------------------------------------------------------- profiles
create table public.profiles (
  id uuid primary key references auth.users(id) on delete cascade,
  username extensions.citext not null unique check (username ~ '^[a-zA-Z0-9_.]{3,24}$'),
  full_name text not null check (char_length(full_name) between 1 and 80),
  avatar_url text,
  bio text check (char_length(bio) <= 280),
  city text,
  area text,
  interests jsonb not null default '[]'::jsonb,
  is_verified boolean not null default false,
  is_active boolean not null default true,
  is_premium boolean not null default false,       -- maintained by verify-purchase only
  premium_until timestamptz,
  profile_visibility text not null default 'public' check (profile_visibility in ('public','followers','private')),
  referral_code text unique default substr(md5(gen_random_uuid()::text), 1, 8),
  follower_count int not null default 0,
  following_count int not null default 0,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);
create index profiles_username_trgm on public.profiles using gin ((username::text) extensions.gin_trgm_ops);
create index profiles_name_trgm on public.profiles using gin (full_name extensions.gin_trgm_ops);
create trigger profiles_touch before update on public.profiles for each row execute function public.touch_updated_at();

-- Private, owner-only columns (spec: date_of_birth must never be public).
create table public.profile_private (
  user_id uuid primary key references public.profiles(id) on delete cascade,
  date_of_birth date not null check (date_of_birth <= (current_date - interval '18 years')),
  phone text,
  updated_at timestamptz not null default now()
);

create table public.admin_users (
  user_id uuid primary key references public.profiles(id) on delete cascade,
  role public.admin_role not null,
  created_at timestamptz not null default now()
);

create or replace function public.admin_role_of(uid uuid) returns public.admin_role
language sql stable security definer set search_path = public as $$
  select role from public.admin_users where user_id = uid
$$;
create or replace function public.is_admin() returns boolean
language sql stable security definer set search_path = public as $$
  select exists (select 1 from public.admin_users where user_id = auth.uid())
$$;

-- ---------------------------------------------------------------- blocks (needed by policies below)
create table public.user_blocks (
  blocker_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  blocked_id uuid not null references public.profiles(id) on delete cascade,
  created_at timestamptz not null default now(),
  primary key (blocker_id, blocked_id),
  check (blocker_id <> blocked_id)
);
create index user_blocks_blocked on public.user_blocks (blocked_id);

create or replace function public.is_blocked_between(a uuid, b uuid) returns boolean
language sql stable security definer set search_path = public as $$
  select exists (select 1 from public.user_blocks
    where (blocker_id = a and blocked_id = b) or (blocker_id = b and blocked_id = a))
$$;

-- ---------------------------------------------------------------- places (cached venue data)
create table public.places (
  id uuid primary key default gen_random_uuid(),
  source text not null default 'google_places',
  external_place_id text,
  name text not null,
  address text,
  category text,
  latitude double precision not null,
  longitude double precision not null,
  location extensions.geography(point, 4326) generated always as (public.make_point(latitude, longitude)) stored,
  rating numeric(2,1),
  photo_url text,
  attribution text,
  fetched_at timestamptz not null default now(),
  unique (source, external_place_id)
);
create index places_location_gix on public.places using gist (location);
create index places_name_trgm on public.places using gin (name extensions.gin_trgm_ops);

-- ---------------------------------------------------------------- communities
create table public.communities (
  id uuid primary key default gen_random_uuid(),
  owner_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  name text not null check (char_length(name) between 3 and 60),
  slug text unique,
  description text check (char_length(description) <= 2000),
  category text not null references public.categories(slug),
  cover_image text,
  icon_image text,
  city text,
  latitude double precision,
  longitude double precision,
  location extensions.geography(point, 4326) generated always as (public.make_point(latitude, longitude)) stored,
  visibility public.visibility not null default 'public',
  requires_approval boolean not null default false,
  rules text check (char_length(rules) <= 2000),
  member_count int not null default 0,
  status public.content_status not null default 'published',
  is_featured boolean not null default false,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now()
);
create index communities_location_gix on public.communities using gist (location);
create index communities_name_trgm on public.communities using gin (name extensions.gin_trgm_ops);
create index communities_category on public.communities (category, member_count desc);
create trigger communities_touch before update on public.communities for each row execute function public.touch_updated_at();

create table public.community_members (
  id uuid primary key default gen_random_uuid(),
  community_id uuid not null references public.communities(id) on delete cascade,
  user_id uuid not null references public.profiles(id) on delete cascade,
  role public.member_role not null default 'member',
  membership_status public.membership_status not null default 'active',
  invited_by uuid references public.profiles(id) on delete set null,
  joined_at timestamptz not null default now(),
  unique (community_id, user_id)
);
create index community_members_user on public.community_members (user_id, membership_status);
create index community_members_comm on public.community_members (community_id, membership_status, role);

create or replace function public.community_role(cid uuid, uid uuid) returns public.member_role
language sql stable security definer set search_path = public as $$
  select role from public.community_members
  where community_id = cid and user_id = uid and membership_status = 'active'
$$;
create or replace function public.is_community_member(cid uuid) returns boolean
language sql stable security definer set search_path = public as $$
  select public.community_role(cid, auth.uid()) is not null
$$;
create or replace function public.is_community_staff(cid uuid) returns boolean
language sql stable security definer set search_path = public as $$
  select coalesce(public.community_role(cid, auth.uid()) in ('owner','admin','moderator'), false)
$$;

-- ---------------------------------------------------------------- events
create table public.events (
  id uuid primary key default gen_random_uuid(),
  organizer_id uuid default auth.uid() references public.profiles(id) on delete cascade,   -- null for external events (service role)
  community_id uuid references public.communities(id) on delete set null,
  place_id uuid references public.places(id) on delete set null,
  title text not null check (char_length(title) between 3 and 120),
  description text check (char_length(description) <= 5000),
  category text not null references public.categories(slug),
  cover_image text,
  cover_attribution text,
  venue_name text not null,
  address text,
  city text,
  latitude double precision not null check (latitude between -90 and 90),
  longitude double precision not null check (longitude between -180 and 180),
  location extensions.geography(point, 4326) generated always as (public.make_point(latitude, longitude)) stored,
  start_time timestamptz not null,
  end_time timestamptz,
  capacity int check (capacity is null or capacity > 0),
  price numeric(10,2) not null default 0 check (price >= 0),
  currency char(3) not null default 'INR',
  visibility public.visibility not null default 'public',
  status public.content_status not null default 'published',
  registration_method public.registration_method not null default 'rsvp',
  organizer_contact text,
  is_family_friendly boolean not null default false,
  is_featured boolean not null default false,
  is_sponsored boolean not null default false,
  source text not null default 'nearby' references public.external_providers(id) deferrable initially deferred,
  external_event_id text,
  external_url text,
  going_count int not null default 0,
  interested_count int not null default 0,
  view_count int not null default 0,
  save_count int not null default 0,
  conversation_id uuid,
  dedupe_key text,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  check (end_time is null or end_time > start_time),
  check ((source = 'nearby') = (organizer_id is not null)),
  check (source = 'nearby' or external_url is not null),
  unique (source, external_event_id)
);
insert into public.external_providers (id, display_name, attribution) values
  ('nearby', 'Nearby', 'Created on Nearby'),
  ('ticketmaster', 'Ticketmaster', 'Event data provided by Ticketmaster');
create index events_location_gix on public.events using gist (location);
create index events_start on public.events (start_time) where status = 'published' and visibility = 'public';
create index events_category_start on public.events (category, start_time);
create index events_organizer on public.events (organizer_id, start_time desc);
create index events_community on public.events (community_id, start_time);
create index events_title_trgm on public.events using gin (title extensions.gin_trgm_ops);
create index events_trending on public.events ((going_count + interested_count + save_count) desc) where status = 'published';
create unique index events_dedupe on public.events (dedupe_key) where dedupe_key is not null;
create trigger events_touch before update on public.events for each row execute function public.touch_updated_at();

create table public.event_attendees (
  id uuid primary key default gen_random_uuid(),
  event_id uuid not null references public.events(id) on delete cascade,
  user_id uuid not null references public.profiles(id) on delete cascade,
  status public.rsvp_status not null,
  joined_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  unique (event_id, user_id)                     -- prevents duplicate registrations
);
create index event_attendees_user on public.event_attendees (user_id, status);
create index event_attendees_event on public.event_attendees (event_id, status);

-- ---------------------------------------------------------------- activities
create table public.activities (
  id uuid primary key default gen_random_uuid(),
  creator_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  community_id uuid references public.communities(id) on delete set null,
  title text not null check (char_length(title) between 3 and 120),
  description text check (char_length(description) <= 3000),
  category text not null references public.categories(slug),
  cover_image text,
  latitude double precision not null,
  longitude double precision not null,
  location extensions.geography(point, 4326) generated always as (public.make_point(latitude, longitude)) stored,
  meeting_place text not null,
  city text,
  start_time timestamptz not null,
  end_time timestamptz,
  max_participants int not null check (max_participants between 2 and 500),
  required_participants int not null default 1 check (required_participants >= 1),
  price numeric(10,2) not null default 0 check (price >= 0),
  currency char(3) not null default 'INR',
  visibility public.visibility not null default 'public',
  requires_approval boolean not null default false,
  group_rules text check (char_length(group_rules) <= 2000),
  status public.content_status not null default 'published',
  participant_count int not null default 1,           -- creator counts as a participant
  conversation_id uuid,
  created_at timestamptz not null default now(),
  updated_at timestamptz not null default now(),
  check (end_time is null or end_time > start_time),
  check (required_participants <= max_participants)
);
create index activities_location_gix on public.activities using gist (location);
create index activities_start on public.activities (start_time) where status = 'published';
create index activities_creator on public.activities (creator_id, start_time desc);
create index activities_title_trgm on public.activities using gin (title extensions.gin_trgm_ops);
create trigger activities_touch before update on public.activities for each row execute function public.touch_updated_at();

create table public.activity_participants (
  id uuid primary key default gen_random_uuid(),
  activity_id uuid not null references public.activities(id) on delete cascade,
  user_id uuid not null references public.profiles(id) on delete cascade,
  status public.participant_status not null,
  message text check (char_length(message) <= 280),
  joined_at timestamptz not null default now(),
  decided_at timestamptz,
  unique (activity_id, user_id)
);
create index activity_participants_user on public.activity_participants (user_id, status);
create index activity_participants_act on public.activity_participants (activity_id, status);

-- ---------------------------------------------------------------- community posts & polls
create table public.community_posts (
  id uuid primary key default gen_random_uuid(),
  community_id uuid not null references public.communities(id) on delete cascade,
  author_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  content text check (char_length(content) <= 4000),
  media_urls jsonb not null default '[]'::jsonb,
  post_type public.post_type not null default 'text',
  related_event_id uuid references public.events(id) on delete set null,
  related_activity_id uuid references public.activities(id) on delete set null,
  is_pinned boolean not null default false,
  status public.content_status not null default 'published',
  created_at timestamptz not null default now()
);
create index community_posts_feed on public.community_posts (community_id, created_at desc);

create table public.poll_options (
  id uuid primary key default gen_random_uuid(),
  post_id uuid not null references public.community_posts(id) on delete cascade,
  label text not null check (char_length(label) between 1 and 80),
  position int not null,
  vote_count int not null default 0,
  unique (post_id, position)
);
create table public.poll_votes (
  post_id uuid not null references public.community_posts(id) on delete cascade,
  option_id uuid not null references public.poll_options(id) on delete cascade,
  user_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  created_at timestamptz not null default now(),
  primary key (post_id, user_id)
);

-- ---------------------------------------------------------------- social graph
create table public.follows (
  follower_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  following_id uuid not null references public.profiles(id) on delete cascade,
  created_at timestamptz not null default now(),
  primary key (follower_id, following_id),
  check (follower_id <> following_id)
);
create index follows_following on public.follows (following_id, created_at desc);

-- ---------------------------------------------------------------- messaging
create table public.conversations (
  id uuid primary key default gen_random_uuid(),
  conversation_type public.conversation_type not null,
  title text,
  related_item_id uuid,
  direct_key text unique,                     -- 'uuidA:uuidB' sorted, for 1:1 de-duplication
  last_message_at timestamptz,
  last_message_preview text,
  created_at timestamptz not null default now()
);
create index conversations_related on public.conversations (conversation_type, related_item_id);

create table public.conversation_members (
  conversation_id uuid not null references public.conversations(id) on delete cascade,
  user_id uuid not null references public.profiles(id) on delete cascade,
  joined_at timestamptz not null default now(),
  last_read_at timestamptz,
  is_muted boolean not null default false,
  left_at timestamptz,
  primary key (conversation_id, user_id)
);
create index conversation_members_user on public.conversation_members (user_id) where left_at is null;

create or replace function public.is_conversation_member(cid uuid) returns boolean
language sql stable security definer set search_path = public as $$
  select exists (select 1 from public.conversation_members
    where conversation_id = cid and user_id = auth.uid() and left_at is null)
$$;

create table public.messages (
  id uuid primary key default gen_random_uuid(),
  conversation_id uuid not null references public.conversations(id) on delete cascade,
  sender_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  content text check (char_length(content) <= 4000),
  media_url text,
  client_id text,                                    -- idempotency key from the device
  created_at timestamptz not null default now(),
  read_at timestamptz,
  is_deleted boolean not null default false,
  check (content is not null or media_url is not null),
  unique (sender_id, client_id)
);
create index messages_conv_time on public.messages (conversation_id, created_at desc);

alter table public.events add constraint events_conversation_fk foreign key (conversation_id) references public.conversations(id) on delete set null;
alter table public.activities add constraint activities_conversation_fk foreign key (conversation_id) references public.conversations(id) on delete set null;
alter table public.communities add column conversation_id uuid references public.conversations(id) on delete set null;

-- ---------------------------------------------------------------- saved, notifications, reports
create table public.saved_items (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  item_type public.saved_item_type not null,
  item_id uuid not null,
  created_at timestamptz not null default now(),
  unique (user_id, item_type, item_id)
);
create index saved_items_user on public.saved_items (user_id, created_at desc);

create table public.notifications (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references public.profiles(id) on delete cascade,
  type text not null,
  title text not null,
  body text,
  related_item_id uuid,
  related_item_type text,
  actor_id uuid references public.profiles(id) on delete set null,
  is_promotional boolean not null default false,
  is_read boolean not null default false,
  pushed_at timestamptz,
  created_at timestamptz not null default now()
);
create index notifications_user on public.notifications (user_id, created_at desc);
create index notifications_unread on public.notifications (user_id) where not is_read;

create table public.reports (
  id uuid primary key default gen_random_uuid(),
  reporter_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  reported_user_id uuid references public.profiles(id) on delete set null,
  content_type text not null check (content_type in ('user','event','activity','community','post','message')),
  content_id uuid,
  reason text not null check (reason in ('spam','harassment','inappropriate','scam','unsafe_meetup','impersonation','underage','other')),
  details text check (char_length(details) <= 1000),
  status public.report_status not null default 'open',
  handled_by uuid references public.profiles(id) on delete set null,
  handled_at timestamptz,
  created_at timestamptz not null default now(),
  unique (reporter_id, content_type, content_id)
);
create index reports_status on public.reports (status, created_at);

create table public.device_tokens (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null default auth.uid() references public.profiles(id) on delete cascade,
  fcm_token text not null unique,
  platform text not null default 'android' check (platform in ('android','ios','web')),
  updated_at timestamptz not null default now()
);
create index device_tokens_user on public.device_tokens (user_id);

create table public.user_preferences (
  user_id uuid primary key references public.profiles(id) on delete cascade,
  selected_interests jsonb not null default '[]'::jsonb,
  preferred_radius int not null default 10 check (preferred_radius in (1,3,5,10,25,50)),
  preferred_city text,
  notification_settings jsonb not null default '{"nearby_events":true,"invitations":true,"join_requests":true,"community":true,"reminders":true,"messages":true,"follows":true,"promotional":false,"daily_push_cap":6}'::jsonb,
  privacy_settings jsonb not null default '{"allow_dms":"followers","show_attendance":true,"show_communities":true,"discoverable":true}'::jsonb,
  updated_at timestamptz not null default now()
);
create trigger user_preferences_touch before update on public.user_preferences for each row execute function public.touch_updated_at();

-- ---------------------------------------------------------------- monetization & growth
create table public.subscriptions (
  id uuid primary key default gen_random_uuid(),
  user_id uuid not null references public.profiles(id) on delete cascade,
  provider text not null check (provider in ('google_play','revenuecat','referral')),
  product_id text not null,
  purchase_token text unique,
  status text not null check (status in ('active','grace','paused','cancelled','expired','refunded')),
  price_micros bigint,
  currency char(3),
  started_at timestamptz not null default now(),
  expires_at timestamptz,
  updated_at timestamptz not null default now()
);
create index subscriptions_user on public.subscriptions (user_id, expires_at desc);

create table public.referrals (
  id uuid primary key default gen_random_uuid(),
  referrer_id uuid not null references public.profiles(id) on delete cascade,
  referred_id uuid not null unique references public.profiles(id) on delete cascade,
  status text not null default 'pending' check (status in ('pending','qualified','rewarded','rejected')),
  device_fingerprint text,
  created_at timestamptz not null default now(),
  qualified_at timestamptz,
  check (referrer_id <> referred_id)
);

create table public.regional_pricing (
  region char(2) primary key,
  currency char(3) not null,
  monthly_price numeric(10,2) not null,
  annual_price numeric(10,2) not null,
  note text
);
insert into public.regional_pricing values ('IN', 'INR', 99, 699, 'Launch test price — not a confirmed market price');

create table public.plan_limits (
  plan text primary key check (plan in ('free','premium')),
  events_per_month int not null,
  activities_per_month int not null,
  communities_owned int not null
);
insert into public.plan_limits values ('free', 3, 10, 1), ('premium', 30, 100, 10);

-- ---------------------------------------------------------------- ops: rate limiting, provider runs, analytics
create table public.rate_limits (
  user_id uuid not null references public.profiles(id) on delete cascade,
  bucket text not null,
  window_start timestamptz not null,
  hits int not null default 0,
  primary key (user_id, bucket, window_start)
);

create table public.provider_runs (
  id bigserial primary key,
  provider_id text not null references public.external_providers(id) on delete cascade,
  cell text not null,
  fetched int not null default 0,
  inserted int not null default 0,
  updated int not null default 0,
  skipped int not null default 0,
  error text,
  duration_ms int,
  created_at timestamptz not null default now()
);
create index provider_runs_recent on public.provider_runs (provider_id, created_at desc);

create table public.provider_coverage (
  provider_id text not null references public.external_providers(id) on delete cascade,
  cell text not null,
  empty_runs int not null default 0,
  unsupported_until timestamptz,
  primary key (provider_id, cell)
);

create table public.daily_activity (
  user_id uuid not null references public.profiles(id) on delete cascade,
  day date not null default current_date,
  primary key (user_id, day)
);
create index daily_activity_day on public.daily_activity (day);

create table public.search_log (
  id bigserial primary key,
  query_norm text not null,
  result_count int not null,
  created_at timestamptz not null default now()
);
create index search_log_recent on public.search_log (created_at desc);

create table public.banned_users (
  user_id uuid primary key references public.profiles(id) on delete cascade,
  reason text not null,
  banned_by uuid references public.profiles(id) on delete set null,
  banned_until timestamptz,
  created_at timestamptz not null default now()
);

create table public.admin_audit_log (
  id bigserial primary key,
  admin_id uuid not null references public.profiles(id) on delete cascade,
  action text not null,
  target_type text,
  target_id uuid,
  details jsonb,
  created_at timestamptz not null default now()
);

create table public.geocode_cache (
  query text primary key,
  latitude double precision,
  longitude double precision,
  display_name text,
  fetched_at timestamptz not null default now()
);

-- ---------------------------------------------------------------- seed categories
insert into public.categories (slug, label, icon, sort_order) values
  ('sports','Sports','sports',10), ('cricket','Cricket','cricket',11), ('football','Football','football',12),
  ('badminton','Badminton','badminton',13), ('pickleball','Pickleball','pickleball',14), ('running','Running','running',15),
  ('cycling','Cycling','cycling',16), ('fitness','Fitness','fitness',17), ('music','Music','music',20),
  ('dance','Dance','dance',21), ('movies','Movies','movies',22), ('food','Food','food',30), ('travel','Travel','travel',31),
  ('photography','Photography','photography',32), ('technology','Technology','technology',40), ('startups','Startups','startups',41),
  ('gaming','Gaming','gaming',42), ('education','Education','education',43), ('art','Art','art',50),
  ('volunteering','Volunteering','volunteering',51), ('networking','Networking','networking',52), ('outdoors','Outdoor activities','outdoors',53),
  ('festivals','Festivals','festivals',60), ('cultural','Cultural','cultural',61), ('workshops','Workshops','workshops',62),
  ('exhibitions','Exhibitions','exhibitions',63), ('social','Social','social',64);
update public.categories set parent_slug = 'sports' where slug in ('cricket','football','badminton','pickleball','running','cycling','fitness');
update public.categories set parent_slug = 'music' where slug in ('dance');
update public.categories set parent_slug = 'technology' where slug in ('startups','gaming');
update public.categories set parent_slug = 'outdoors' where slug in ('travel','photography');
update public.categories set parent_slug = 'social' where slug in ('networking','volunteering','cultural','festivals');
