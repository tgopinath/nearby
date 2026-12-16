# Nearby

**Your city. Your people. Your moments.**

Android app for finding local events, casual activities, communities, places and people. Built with Kotlin and
Jetpack Compose, with a Supabase backend (Postgres + PostGIS, Auth, Storage, Realtime, Edge Functions). The same
backend can serve iOS and web clients later.

| | |
|---|---|
| Android | Kotlin 2.4 · Compose (Material 3) · MVVM + Clean · Hilt · Coroutines/Flow · Navigation (type-safe) · Retrofit/OkHttp · kotlinx.serialization · Coil 3 · Room · DataStore · WorkManager · Maps Compose (+ clustering) · Fused Location · Credential Manager (Google) · Play Billing · Firebase (FCM, Analytics, Crashlytics) |
| Backend | `supabase/` — 7 SQL migrations (tables, PostGIS, trigram search, RLS, RPCs, triggers, pg_cron, paperless check-in), 8 Edge Functions |
| Admin | `admin/` — static, phone-friendly web dashboard (supabase-js), admin-only RPCs |
| Docs | [Architecture, screen flow, ERD](docs/ARCHITECTURE.md) · [API integration plan](docs/API_INTEGRATION.md) · [Setup & release](docs/SETUP.md) · [Checklist](docs/CHECKLIST.md) |

## Project layout

```
core/model          domain models + business rules (pure Kotlin, KMP-ready)
core/designsystem   tokens, dark/light theme, Inter, components (cards, chips, sheets, skeletons, states)
core/data           Supabase client (auth/REST/RPC/storage/functions/realtime), Room cache, repositories, demo source
app                 feature screens, navigation, Hilt, FCM, billing, analytics, deep links, WorkManager
supabase/           migrations/, functions/, tests/ (database behavior tests on PGlite)
admin/              admin dashboard
build-logic/        Gradle convention plugins
```

## Quick start

```bash
cp secrets.properties.example secrets.properties   # optional: fill in Supabase/Maps keys
```

```bash
./gradlew :app:assembleDebug
```

If no Supabase URL is set, the app runs in **demo mode**. An in-memory backend applies the same rules as the server,
and everything it shows is sample content: each card carries a **Sample** badge and every main screen shows a
**Demo mode** banner. The demo sign-in code is `123456`. Set `nearby.supabaseUrl` and `nearby.supabaseAnonKey` to
use real data (see [docs/SETUP.md](docs/SETUP.md)).

## Features added in December 2026

- **Paperless check-in.** Everyone going to a Nearby event gets a pass: a QR code and an 8-character code
  (no look-alike letters) under **Show my pass** on the event page. The pass is cached, so it opens at a venue
  with no signal. The organizer opens **Manage event → Check in guests**: scan passes with the Google code
  scanner (no camera permission needed), type a code, or tap a name. The door list shows "12 of 30 checked in"
  and a check-in can be undone. Passes for another event are refused by name.
- **For you, worked out on the phone.** Home's "Recommended for you" now ranks nearby events from your
  interests, the categories of events you've joined or saved, and people you follow who are going, with a
  short reason on each card ("2 people you follow are going"). Nothing extra is sent to the server.

## Features added on 16 December 2026

- **Tickets.** Organizers can add up to six ticket types to an event (name, price, how many). Free tickets are
  claimed in the app: you become "going" and get the paperless pass. Every pass is listed under
  **Profile → My tickets**, cached for no-signal venues, and can be saved or shared as an image made on the phone.
  Paid ticket types are listed with their price, but **paying in the app is not built**: it needs a payment
  provider account. The Buy button says so and offers to message the organizer.
- **Friends going.** The event page lists the people you follow who are going ("Asha, Meera and 1 other are
  going", tap for the full list), and Home has a **Where friends are going** section. Settings → Privacy now has
  **Who can see the events you're going to: Everyone / People I follow / Only me**; every attendee list, count and
  table read on the server follows it (the organizer always sees their door list).
- **Online events.** Create → Where → **Online**: a join link (https only), a time zone, and no venue or map.
  The link is shown only to the organizer and people going. Attendees see the time in the event's zone and their
  own. Home has an **Online events** section; local feeds and the map leave online events out.
- **Movies & sports.** A Home section for movie and sports listings from ticketing sites (Ticketmaster through the
  provider abstraction, which needs its API key), each linking to the official ticket page.

### Tickets, friends and online events migration

`supabase/migrations/20261216000007_tickets_friends_online.sql` adds `events.is_online` / `time_zone` (and lets online
events have no location), `event_online_links` (readable by the organizer and people going), `event_ticket_types`,
`event_attendees.ticket_type_id`, ticket triggers (nobody is "going" on a ticketed event without a ticket; counts stay
right), and the RPCs `set_online_link`, `set_ticket_types`, `claim_ticket`, `my_tickets`, `friends_going`,
`friends_events`, `attendance_visible_to`. It replaces `discover_events` (new `p_online` argument, default
`exclude`), `get_event` and `event_attendees_list`, and the `attendees_read` policy. Not applied to any hosted
project (there isn't one); the app runs it in demo mode. Tests: `npm run test:tickets` (40 checks).

### Paperless check-in migration

`supabase/migrations/20261215000006_check_in.sql` adds pass codes and check-in times to `event_attendees`, hides
pass codes from table reads, and adds the `my_event_pass`, `event_guest_list`, `check_in_by_code` and
`set_checked_in` RPCs. It runs with the other migrations on `supabase db push`. On a database that hasn't had it
yet, the pass and door-list screens say "This isn't switched on yet" (the client maps PostgREST's missing-function
error to that message); demo mode works fully.

### Not built (needs an account or partner)

- **Booking movie and sports seats in the app:** needs a ticketing partner agreement. Nearby lists them and links
  out to the official ticket page.
- **Paying for tickets in the app:** needs a payment provider account (for example Razorpay or Stripe) and its keys.
  Paid ticket types are listed; `claim_ticket` refuses them with `payment_required`.
- **Google Wallet passes:** need a Google Wallet issuer account and a service-account signing key. The pass can be
  saved as an image instead.

## Tests

```bash
./gradlew :core:model:test :core:data:testDebugUnitTest :app:testDebugUnitTest
```

```bash
cd supabase/tests && npm install && npm test && npm run test:check-in && npm run test:tickets
```

| Suite | What it covers | Result |
|---|---|---|
| `core:model` (64) | Ticket rules and labels, online links and time-zone labels, online feed filter, friends-going summary and privacy, check-in codes and pass parsing, door-list order, For you ranking, RSVP / capacity / waitlist, activity limits, community roles, plan limits, time windows, radius & category filters, typo-tolerant search, validation (18+, phone, forms), privacy rounding | ✅ |
| `core:data` (37) | Free tickets, paid tickets refused, ticket types, friends going with privacy, online events and links through the demo backend, pass and door list through the demo backend, missing-RPC → "not switched on yet", rules end to end through the demo backend (duplicates, full activities, approvals, private communities, blocks, DM privacy, plan limits, deleted account), plus the Supabase client against a mock server (headers, coarsened location, error mapping, 401 sign-out, offline, token refresh, OTP) | ✅ |
| `app` (10) | Compose UI tests (Robolectric): ticket types (claim free, paid explained, your ticket), friends going, welcome, event card (sample label, join, save, external tickets), full activity, private community, offline error, report sheet | ✅ |
| `supabase/tests` (31 + 15 + 40) | `npm run test:tickets` runs the tickets/friends/online migration: online events without location, link only for organizer and people going, feed online filter, free claim, sold out, paid refused, RSVP needs a ticket, cancel releases it, organizer-only ticket types, friends going under each privacy setting (lists, counts, table reads). `npm run test:check-in` runs the check-in migration: pass only for people going, organizer-only door list, wrong code, check-in twice keeps the first time, undo, pass codes not readable from the table. Main suite: | Real Postgres + PostGIS (PGlite) running the migrations: RLS spoofing, capacity + waitlist promotion, duplicate RSVP, radius feed, typo search, approvals, private feed, DM privacy, blocking, 18+, plan limit, admin guard, private DOB, export | ✅ |

The app was also checked by hand on an Android 16 (API 36) emulator: onboarding → phone OTP → profile → Home →
RSVP → event details → all five tabs → chat send → create form validation.
