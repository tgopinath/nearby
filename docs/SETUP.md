# Setup, build and release

## 1. Requirements
- Android Studio (its bundled JDK, JBR 21+), Android SDK platform 37, build-tools 36+
- Node 20+ (database tests and the Supabase CLI via `npx supabase`)
- A Supabase project, a Google Cloud project (Maps, Places, OAuth), a Firebase project, a Ticketmaster developer key

## 2. Database (Supabase)
```bash
npx supabase login
```
```bash
npx supabase link --project-ref YOUR-PROJECT-REF
```
```bash
npx supabase db push
```
This applies `supabase/migrations/*` in order: schema → RLS → RPCs and triggers → admin → list RPCs. Then, in the dashboard:
1. **Database → Extensions:** check that `postgis` and `pg_trgm` are on, and turn on `pg_cron` (for reminders and cleanup). Then re-run the
   `do $$ … cron.schedule …` block at the end of `20261208000003_rpc.sql`.
2. **Auth → Providers:**
   - **Phone:** add an SMS provider (Twilio, MessageBird, …). OTP length 6, rate limit 60 s.
   - **Google:** set the web client ID and secret, and allow the Android client ID. The app uses the `id_token` grant with a nonce.
3. **Database → Webhooks:** on INSERT into `public.notifications`, call the `push` Edge Function with the header `x-webhook-secret: <PUSH_WEBHOOK_SECRET>`.
4. Make yourself an admin: `insert into admin_users (user_id, role) values ('<your auth uid>', 'super_admin');`

## 3. Edge Functions and secrets
```bash
cp supabase/.env.example supabase/.env
```
```bash
npx supabase secrets set --env-file supabase/.env
```
```bash
npx supabase functions deploy events-sync places geocode unsplash push verify-purchase revenuecat-webhook delete-account
```
| Secret | Where to get it |
|---|---|
| `TICKETMASTER_API_KEY` | developer.ticketmaster.com → My Apps (Discovery API). Coverage varies by city; `provider_coverage` marks cells with no results as unsupported. |
| `GOOGLE_PLACES_SERVER_KEY` | Google Cloud → a server key restricted to **Places API (New)** |
| `UNSPLASH_ACCESS_KEY` | unsplash.com/developers (follow the attribution and hotlinking rules) |
| `NOMINATIM_USER_AGENT` | Your app name plus a contact address. Use a self-hosted Nominatim for high volume. |
| `FCM_SERVICE_ACCOUNT_JSON` | Firebase → Project settings → Service accounts → generate key (JSON on one line) |
| `PLAY_SERVICE_ACCOUNT_JSON`, `PLAY_PACKAGE_NAME` | Play Console → API access → service account with "View financial data" |
| `REVENUECAT_WEBHOOK_AUTH` | Optional. Must match the Authorization header configured in RevenueCat. |
| `CRON_SECRET` | Any random string. Schedulers call `events-sync` with header `x-cron-secret`. |

To refresh external events on a schedule for popular areas, add a pg_cron job that calls `net.http_post` to
`/functions/v1/events-sync` with `{lat, lng, radius_km}` and the `x-cron-secret` header.

## 4. Android client configuration
Copy `secrets.properties.example` to `secrets.properties` (it's git-ignored), or put the same keys in `~/.gradle/gradle.properties`:
- `nearby.supabaseUrl`, `nearby.supabaseAnonKey`: Supabase → Settings → API. The anon key is meant to be public; RLS protects the data.
- `nearby.mapsApiKey`: Maps SDK for Android key, **restricted to package `app.nearby` (and `app.nearby.debug`) plus your SHA-1**.
  Without it, Explore shows an approximate radar view instead of the map.
- `nearby.googleWebClientId`: the **web** OAuth client ID (Credential Manager uses it as the `serverClientId`).
- Firebase: put `app/google-services.json` in place. The build wires FCM, Analytics and Crashlytics only when that file exists.
- Billing: create the subscription `nearby_premium` with base plans `monthly` and `annual` (test prices ₹99 and ₹699 in `regional_pricing`).

The APK never contains service-role keys or any server secrets.

## 5. Build
```bash
./gradlew :app:assembleDebug
```
```bash
./gradlew :app:installDebug
```

## 6. Signed release
1. Create an upload key once and keep it out of the repo:
   ```bash
   keytool -genkeypair -v -keystore ~/keys/nearby-upload.jks -alias nearby -keyalg RSA -keysize 4096 -validity 10000
   ```
2. Add `release.storeFile`, `release.storePassword`, `release.keyAlias` and `release.keyPassword` to `~/.gradle/gradle.properties`.
3. Build the app bundle (R8 minification and resource shrinking are on for release):
   ```bash
   ./gradlew :app:bundleRelease
   ```
4. Play Console: enrol in Play App Signing, upload `app/build/outputs/bundle/release/app-release.aab`, and add the **app-signing** SHA-1 to the Maps key
   and the Android OAuth client.
5. Store listing checklist: Data safety form (location is approximate, foreground only and not shared; phone number; photos), content rating with an 18+
   target audience, privacy policy URL, account-deletion URL (the in-app flow plus `https://nearby.app/delete-account`), and the ads declaration (the app contains no ads).
6. Before going live, use your own domain in `Links.WEB` and the Android App Links filter, and host `/.well-known/assetlinks.json` there.

## 7. Admin dashboard
```bash
cp admin/config.example.js admin/config.js
```
```bash
cd admin && python3 -m http.server 8080
```
Host it as static files (Vercel, Netlify or Supabase Storage). Admins sign in with an email link. Every action is checked
on the server against `admin_users`.
