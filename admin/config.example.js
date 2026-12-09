// Copy to config.js (git-ignored). Only the public anon key belongs here — admin rights come from
// public.admin_users and are enforced inside every admin_* RPC on the server.
window.NEARBY_ADMIN_CONFIG = {
  supabaseUrl: 'https://YOUR-PROJECT-REF.supabase.co',
  supabaseAnonKey: 'YOUR-ANON-KEY',
}
