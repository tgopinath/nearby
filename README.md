# Nearby

**Your city. Your people. Your moments.**

Android app for finding local events, casual activities, communities, places and people. Built with Kotlin and
Jetpack Compose, with a Supabase backend (Postgres + PostGIS, Auth, Storage, Realtime, Edge Functions). The same
backend can serve iOS and web clients later.

| | |
|---|---|
| Android | Kotlin 2.4 · Compose (Material 3) · MVVM + Clean · Hilt · Coroutines/Flow · Navigation (type-safe) · Retrofit/OkHttp · kotlinx.serialization · Coil 3 · Room · DataStore · WorkManager · Maps Compose (+ clustering) · Fused Location · Credential Manager (Google) · Play Billing · Firebase (FCM, Analytics, Crashlytics) |
| Backend | `supabase/` — 5 SQL migrations (tables, PostGIS, trigram search, RLS, RPCs, triggers, pg_cron), 8 Edge Functions |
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

## Tests

```bash
./gradlew :core:model:test :core:data:testDebugUnitTest :app:testDebugUnitTest
```

```bash
cd supabase/tests && npm install && npm test
```

| Suite | What it covers | Result |
|---|---|---|
| `core:model` (51) | RSVP / capacity / waitlist, activity limits, community roles, plan limits, time windows, radius & category filters, typo-tolerant search, validation (18+, phone, forms), privacy rounding | ✅ |
| `core:data` (26) | Rules end to end through the demo backend (duplicates, full activities, approvals, private communities, blocks, DM privacy, plan limits, deleted account), plus the Supabase client against a mock server (headers, coarsened location, error mapping, 401 sign-out, offline, token refresh, OTP) | ✅ |
| `app` (7) | Compose UI tests (Robolectric): welcome, event card (sample label, join, save, external tickets), full activity, private community, offline error, report sheet | ✅ |
| `supabase/tests` (31) | Real Postgres + PostGIS (PGlite) running the migrations: RLS spoofing, capacity + waitlist promotion, duplicate RSVP, radius feed, typo search, approvals, private feed, DM privacy, blocking, 18+, plan limit, admin guard, private DOB, export | ✅ |

The app was also checked by hand on an Android 16 (API 36) emulator: onboarding → phone OTP → profile → Home →
RSVP → event details → all five tabs → chat send → create form validation.
