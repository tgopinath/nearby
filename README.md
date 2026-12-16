# Nearby

**Your city. Your people. Your moments.**

Android app for finding local events, casual activities, communities, places and people. Built with Kotlin and
Jetpack Compose, with a Supabase backend (Postgres + PostGIS, Auth, Storage, Realtime, Edge Functions). The same
backend can serve iOS and web clients later.

| | |
|---|---|
| Android | Kotlin 2.4 · Compose (Material 3) · MVVM + Clean · Hilt · Coroutines/Flow · Navigation (type-safe) · Retrofit/OkHttp · kotlinx.serialization · Coil 3 · Room · DataStore · WorkManager · Maps Compose (+ clustering) · Fused Location · Credential Manager (Google) · Play Billing · Firebase (FCM, Analytics, Crashlytics) |
| Backend | `supabase/` — 5 SQL migrations (tables, PostGIS, trigram search, RLS, RPCs, triggers, pg_cron), 8 Edge Functions, 1 pending migration (`supabase/pending/`, not applied) |
| Admin | `admin/` — static, phone-friendly web dashboard (supabase-js), admin-only RPCs |
| Docs | [Architecture, screen flow, ERD](docs/ARCHITECTURE.md) · [API integration plan](docs/API_INTEGRATION.md) · [Setup & release](docs/SETUP.md) · [Checklist](docs/CHECKLIST.md) |

## Project layout

```
core/model          domain models + business rules (pure Kotlin, KMP-ready)
core/designsystem   tokens, dark/light theme, Inter, components (cards, chips, sheets, skeletons, states)
core/data           Supabase client (auth/REST/RPC/storage/functions/realtime), Room cache, repositories, demo source
app                 feature screens, navigation, Hilt, FCM, billing, analytics, deep links, WorkManager
supabase/           migrations/, pending/ (written, not yet applied), functions/, tests/ (database behavior tests on PGlite)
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

### Backend change still to apply

`supabase/pending/20261215000006_check_in.sql` adds pass codes and check-in times to `event_attendees`, hides
pass codes from table reads, and adds the `my_event_pass`, `event_guest_list`, `check_in_by_code` and
`set_checked_in` RPCs. It sits outside `supabase/migrations/` on purpose. To switch it on, move it into
`supabase/migrations/` and run `supabase db push`. Until then the pass and door-list screens say "This isn't
switched on yet" (the client maps PostgREST's missing-function error to that message); demo mode works fully.

### Not built

- **Movie and sports booking:** needs a ticketing partner. Nearby still links out to the official ticket page.
- **Paid tickets and wallet passes:** paid events still sell on the organizer's page; the in-app pass covers free RSVP events.
- **Online events:** needs new event columns and changes to every feed RPC; not done in this round.

## Tests

```bash
./gradlew :core:model:test :core:data:testDebugUnitTest :app:testDebugUnitTest
```

```bash
cd supabase/tests && npm install && npm test && npm run test:pending
```

| Suite | What it covers | Result |
|---|---|---|
| `core:model` (55) | Check-in codes and pass parsing, door-list order, For you ranking, RSVP / capacity / waitlist, activity limits, community roles, plan limits, time windows, radius & category filters, typo-tolerant search, validation (18+, phone, forms), privacy rounding | ✅ |
| `core:data` (31) | Pass and door list through the demo backend, missing-RPC → "not switched on yet", rules end to end through the demo backend (duplicates, full activities, approvals, private communities, blocks, DM privacy, plan limits, deleted account), plus the Supabase client against a mock server (headers, coarsened location, error mapping, 401 sign-out, offline, token refresh, OTP) | ✅ |
| `app` (7) | Compose UI tests (Robolectric): welcome, event card (sample label, join, save, external tickets), full activity, private community, offline error, report sheet | ✅ |
| `supabase/tests` (31 + 15) | `npm run test:pending` runs the pending check-in migration: pass only for people going, organizer-only door list, wrong code, check-in twice keeps the first time, undo, pass codes not readable from the table. Main suite: | Real Postgres + PostGIS (PGlite) running the migrations: RLS spoofing, capacity + waitlist promotion, duplicate RSVP, radius feed, typo search, approvals, private feed, DM privacy, blocking, 18+, plan limit, admin guard, private DOB, export | ✅ |

The app was also checked by hand on an Android 16 (API 36) emulator: onboarding → phone OTP → profile → Home →
RSVP → event details → all five tabs → chat send → create form validation.
