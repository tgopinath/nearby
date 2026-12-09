# Analytics

**Client events** (Firebase Analytics, allow-listed in `app/.../platform/Analytics.kt`):
`app_opened`, `onboarding_completed`, `registration_completed`, `location_permission_granted`, `interest_selected`, `event_viewed`,
`event_created`, `event_saved`, `event_joined`, `event_shared`, `activity_created`, `activity_joined`, `community_created`, `community_joined`,
`message_sent`, `subscription_started`, `subscription_cancelled`, `referral_shared`, `search_performed`.

Parameters are limited to `item_id`, `category`, `source`, `status`, `method`, `count`, `plan`, `type` and `radius_km`.
Message text, coordinates and other personal data are never logged. Anything not on the allow-list is dropped.

**Server metrics** (shown on the admin dashboard via `admin_metrics()`): DAU and MAU (from `daily_activity`), Day 1/7/30 retention, registrations,
referral conversion, premium conversion and an MRR estimate.

**Dashboards to build in Firebase / Looker Studio:**
- Funnels: `event_viewed → event_joined` (event conversion) and `registration_completed → subscription_started` (premium conversion)
- Activities joined per week and community engagement (posts, joins)
- `subscription_cancelled` is sent by the RevenueCat or Play real-time developer notifications pipeline
