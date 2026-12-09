# Nearby — Architecture

> Your city. Your people. Your moments.

Nearby is an Android-first local discovery app (events, activities, communities, places, people).
The backend is Supabase (Postgres + PostGIS, Auth, Storage, Realtime, Edge Functions), so iOS and
web clients can reuse every API, policy and function later.

## 1. System architecture

```mermaid
flowchart LR
  subgraph Android["Android app (Kotlin, Compose, MVVM + Clean)"]
    UI["Feature UI<br/>Compose screens"] --> VM["ViewModels<br/>StateFlow"]
    VM --> REPO["Repositories<br/>(core:data)"]
    REPO --> ROOM[("Room cache")]
    REPO --> DS[("DataStore prefs")]
    REPO --> REMOTE["RemoteDataSource<br/>interface"]
    REMOTE --> SB["SupabaseRemote<br/>OkHttp + Retrofit"]
    REMOTE --> DEMO["DemoRemote<br/>labelled sample data"]
    WM["WorkManager<br/>sync + token upload"] --> REPO
    FCMS["FCM service"] --> REPO
    BILL["Play Billing"] --> REPO
  end

  subgraph Supabase
    AUTH["Auth<br/>phone OTP, Google id_token"]
    REST["PostgREST + RPC<br/>RLS on every table"]
    RT["Realtime<br/>postgres_changes"]
    ST["Storage<br/>avatars, covers, chat-media"]
    EF["Edge Functions"]
    PG[("Postgres 15<br/>PostGIS, pg_trgm")]
    REST --> PG
    RT --> PG
    EF --> PG
  end

  SB --> AUTH & REST & RT & ST & EF
  EF -->|server keys only| TM["Ticketmaster<br/>Discovery v2"]
  EF --> GP["Google Places API (New)"]
  EF --> FCM["FCM HTTP v1"]
  EF --> GPLAY["Play Developer API<br/>/ RevenueCat webhook"]
  EF --> UNS["Unsplash API"]
  ADMIN["Admin web app<br/>(admin/)"] --> AUTH & REST
  Android -. analytics/crash .-> FB["Firebase Analytics<br/>+ Crashlytics"]
```

### Layers

| Layer | Module | Responsibility |
|---|---|---|
| Domain | `core:model` (pure Kotlin) | Models, enums, rules: RSVP/capacity, distance, filters, fuzzy search, plan limits. No Android imports → portable to KMP later. |
| Design system | `core:designsystem` | Tokens (color, type, spacing, radius), theme (dark + light), components (buttons, inputs, cards, chips, sheets, skeletons, empty/error states). |
| Data | `core:data` | Supabase client (auth, PostgREST, RPC, storage, realtime), Room cache, DataStore, repositories, external-provider abstraction, demo source. |
| App | `app` | Feature packages (onboarding, auth, home, explore, events, activities, communities, social, messaging, create, notifications, search, premium, settings), navigation, Hilt graph, FCM, billing, analytics. |
| Backend | `supabase/` | SQL migrations, RLS, RPCs, triggers, Edge Functions. |
| Admin | `admin/` | Static web dashboard (supabase-js), backed by admin-only RPCs. |

### Key decisions

* **One `RemoteDataSource` interface, two implementations.** `SupabaseRemote` is production. `DemoRemote`
  runs only when no Supabase URL is configured, and every item it returns carries `isSample = true`; the UI
  shows a "Sample" chip on each card and a persistent "Demo mode" banner, so sample content is never
  presented as live.
* **Authorization is server-side.** The client never sends a user id that the server trusts:
  every insert uses `auth.uid()` defaults, and every privileged mutation (join with capacity, approve
  member, follow, DM creation) is a `security definer` RPC that re-checks the caller.
* **No secrets in the APK.** The app holds only the Supabase *anon* key and an Android-restricted Maps
  key. Ticketmaster, Places (server), Unsplash, FCM service account, Play Developer API keys live in
  Edge Function secrets.
* **Privacy by construction.** User coordinates are never stored on `profiles`. Event/activity locations
  are public venues chosen by organizers. Distances shown to others are rounded (0.5 km steps, min "< 1 km").
* **Geospatial at the database.** `geography(Point)` columns + GiST indexes; feeds use `ST_DWithin` with
  keyset pagination, never "load everything".
* **Offline first for reads.** Feeds, saved items, conversations and messages are cached in Room; the
  UI renders cache immediately, then refreshes.

## 2. Screen flow

```mermaid
flowchart TD
  S[Splash] -->|first run| W[Welcome]
  S -->|session| H
  W --> I[Intro carousel] --> L[Location permission]
  L -->|allow| INT[Interests]
  L -->|not now| CITY[Manual city/area] --> INT
  INT --> SU[Sign up]
  SU -->|Phone| OTP[Phone OTP] --> PC
  SU -->|Google| PC[Profile creation 18+]
  SU --> LOGIN[Login] --> OTP
  PC --> H

  subgraph Tabs[Bottom navigation]
    H[Home] ; E[Explore map/list] ; C((Create)) ; CM[Communities] ; P[Profile]
  end

  H --> SEARCH[Global search] & NOTIF[Notifications] & SEEALL[See all section]
  H & E & SEARCH & SEEALL --> ED[Event details]
  H & E --> AD[Activity details]
  H & CM --> CD[Community details]
  ED --> ORG[User profile] & CHAT[Chat]
  ED -->|external| TIX[Official ticket page]
  AD --> REQ[Join requests mgmt] & CHAT
  CD --> FEED[Community feed / post / poll] & MEM[Members & roles] & CHAT
  C --> CE[Create event] & CA[Create activity] & CC[Create community]
  P --> EDIT[Edit profile] & SAVED[Saved] & MY[My events/activities] & SET[Settings]
  P --> INBOX[Messages] --> CHAT
  SET --> PRIV[Privacy] & NPREF[Notification prefs] & BLK[Blocked users] & PREM[Premium] & DEL[Delete account / export]
```

## 3. Database relationships

```mermaid
erDiagram
  profiles ||--o{ events : organizes
  profiles ||--o{ activities : creates
  profiles ||--o{ communities : owns
  events ||--o{ event_attendees : has
  profiles ||--o{ event_attendees : rsvps
  activities ||--o{ activity_participants : has
  profiles ||--o{ activity_participants : joins
  communities ||--o{ community_members : has
  profiles ||--o{ community_members : member
  communities ||--o{ community_posts : feed
  community_posts ||--o{ poll_options : has
  poll_options ||--o{ poll_votes : has
  communities ||--o{ events : hosts
  communities ||--o{ activities : hosts
  profiles ||--o{ follows : follower
  conversations ||--o{ conversation_members : has
  conversations ||--o{ messages : has
  profiles ||--o{ messages : sends
  events |o--o| conversations : group_chat
  activities |o--o| conversations : group_chat
  communities |o--o| conversations : group_chat
  profiles ||--o{ saved_items : saves
  profiles ||--o{ notifications : receives
  profiles ||--o{ reports : files
  profiles ||--o{ user_blocks : blocks
  profiles ||--o{ device_tokens : registers
  profiles ||--|| user_preferences : has
  profiles ||--|| profile_private : private
  profiles ||--o{ subscriptions : pays
  profiles ||--o{ referrals : refers
  categories ||--o{ events : classifies
  external_providers ||--o{ events : sources
  places ||--o{ events : venue
```

Private fields (date of birth, phone) live in `profile_private`, readable only by the owner.

## 4. Module & package map

```
nearby/
├─ core/model          domain models + rules (JVM)
├─ core/designsystem   theme, tokens, components
├─ core/data           network (supabase/*), db (Room), prefs, repository/*, demo/*
├─ app/src/main/java/app/nearby/
│   ├─ navigation/     routes, NavHost, bottom bar
│   ├─ feature/onboarding, auth, home, explore, event, activity, community,
│   │         profile, messages, create, notifications, search, premium, settings
│   ├─ platform/       location, billing, analytics, push, share/deeplinks
│   └─ di/
├─ supabase/migrations, functions/
├─ admin/              web dashboard
└─ docs/
```
