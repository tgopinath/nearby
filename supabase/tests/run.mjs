import { PGlite } from '@electric-sql/pglite'
import { pg_trgm } from '@electric-sql/pglite/contrib/pg_trgm'
import { citext } from '@electric-sql/pglite/contrib/citext'
import { postgis } from '@electric-sql/pglite-postgis'
import fs from 'node:fs'
const dir = process.argv[2]
const db = new PGlite({ extensions: { pg_trgm, citext, postgis } })
await db.exec(`
create schema extensions; create schema auth; create schema storage;
create role anon; create role authenticated; create role service_role;
create table auth.users (id uuid primary key, phone text, email text);
create function auth.uid() returns uuid language sql stable as $$ select nullif(current_setting('request.jwt.claim.sub', true), '')::uuid $$;
grant usage on schema auth, extensions, public to authenticated, anon; grant execute on function auth.uid() to authenticated, anon;
create table storage.buckets (id text primary key, name text, public boolean, file_size_limit bigint, allowed_mime_types text[]);
create table storage.objects (id uuid default gen_random_uuid(), bucket_id text, name text);
alter table storage.objects enable row level security;
create function storage.foldername(name text) returns text[] language sql as $$ select string_to_array(name, '/') $$;
create publication supabase_realtime;
alter default privileges in schema public grant all on tables to anon, authenticated, service_role;
alter default privileges in schema public grant all on sequences to anon, authenticated, service_role;
alter default privileges in schema public grant execute on functions to anon, authenticated, service_role;
`)
for (const f of fs.readdirSync(dir).sort()) {
  try { await db.exec(fs.readFileSync(dir + '/' + f, 'utf8')); console.log('OK', f) }
  catch (e) { console.log('FAIL', f, e.message, e.position ? 'pos ' + e.position : '', e.where || ''); process.exit(1) }
}
// Optional 2nd arg: a smoke SQL file. Results rows with ok=false fail the run.
if (process.argv[3]) {
  const smoke = fs.readFileSync(process.argv[3], 'utf8')
  try {
    const r = await db.exec(smoke)
    const rows = r.at(-1).rows
    for (const x of rows) console.log(x.ok ? 'PASS' : 'FAIL', x.name, x.detail ?? '')
    const failed = rows.filter(x => !x.ok).length
    console.log(`${rows.length - failed}/${rows.length} checks passed`)
    if (failed) process.exit(1)
  }
  catch (e) { console.log('SMOKE FAIL', e.message, e.where || '') ; process.exit(1)}
}
