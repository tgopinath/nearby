# Development checklist

✅ done and verified · 🟡 done, needs your credentials or a device to verify fully · ⬜ not started

## Phase 1 — Foundation
- ✅ Multi-module Gradle project (convention plugins, version catalog), debug APK builds
- ✅ Design system: color, type (Inter), spacing and radius tokens; dark + light theme; buttons, inputs, chips, badges, event/activity/community/place/profile cards, sheets, dialogs, skeletons, empty and error states
- ✅ Type-safe navigation, 5-tab bottom bar with floating Create, back stack and tab state kept
- ✅ Onboarding: splash, welcome, intro, location permission (optional) or manual city/area, interests
- ✅ Phone OTP (verified on emulator in demo mode) · 🟡 against real Supabase SMS
- 🟡 Google sign-in through Credential Manager → Supabase `id_token` (needs the web client ID)
- ✅ Profile creation (18+ enforced on client and server, private DOB, username availability)

## Phase 2 — Discovery
- ✅ Home: header, location selector, search, categories, 8 sections, each with See all; carousels plus a vertical feed; offline cache
- ✅ Explore: radar fallback verified · 🟡 Google Map + clustering (needs Maps key) · radius 1–50 km, filters, search-this-area, marker preview, filters kept across map/list
- ✅ Event details: RSVP states, capacity, waitlist, map preview, share/save/report, organizer tools
- ✅ Global search with typo tolerance, recent and popular searches, type/category/date filters, distance sort, no-results state
- 🟡 Ticketmaster via the provider abstraction (needs a key; coverage is checked per area)
- 🟡 Google Places venues (needs a server key)

## Phase 3 — Social
- ✅ Create event / activity / community (edit, cancel, delete), venue picker, cover upload, plan limits
- ✅ Activities: limits, required count, approvals, remove participants, full-state lock
- ✅ Communities: roles (owner/admin/moderator/member), private = approval or invite, feed, polls, announcements, members management
- ✅ Profiles: follow/unfollow, mutuals, visibility, block, report, share, saved, my events/activities

## Phase 4 — Communication
- ✅ Direct and group chats (event/activity/community), images, read ticks, offline send queue + retry, report, block, mute, leave
- ✅ DM privacy setting, rate limits, first-contact spam guard, repeated-link guard (server)
- 🟡 Supabase Realtime (client written, needs a live project)
- ✅ In-app notifications, preferences, daily push cap · 🟡 FCM delivery (needs Firebase)
- ✅ Invites (followers, WhatsApp, share sheet), branded share-card image, deep links (`https://nearby.app/...`, `nearby://`)

## Phase 5 — Monetization
- 🟡 Play Billing subscription with server-side verification (needs a published product)
- ✅ Referral attribution on sign-up; qualifies on first paid month (server)

## Phase 6 — Admin & quality
- ✅ Admin dashboard: metrics, DAU/MAU/retention, moderation, bans, verification, featured/sponsored, categories, provider health, revenue, regional pricing
- ✅ RLS on every table; definer RPCs for counters and cross-user writes; no client-trusted user IDs (tested)
- ✅ 115 automated checks (51 model, 26 data, 7 UI, 31 database)
- ⬜ Instrumented tests on a device farm, performance profiling on a low-end phone, penetration test
- ⬜ Store listing assets, privacy policy and terms pages, asset links for the production domain
