-- Run on an isolated schema with the auth, vault, and net stubs used by the SQL test harness.
begin;
create temp table welcome_calls (url text, body jsonb, headers jsonb);
create schema if not exists net;
create or replace function net.http_post(url text, body jsonb, headers jsonb, timeout_milliseconds integer)
returns bigint language plpgsql as $$
begin
  insert into pg_temp.welcome_calls values (url, body, headers);
  return 1;
end $$;
do $$
begin
  insert into auth.users (id, email, raw_user_meta_data)
  values ('00000000-0000-0000-0000-000000000001', 'no-route@example.test', '{}'::jsonb);
  if exists (select 1 from pg_temp.welcome_calls) then
    raise exception 'welcome email called an unconfigured destination';
  end if;

  insert into vault.decrypted_secrets (name, decrypted_secret) values
    ('welcome_email_service_key', 'fixture-key'),
    ('welcome_email_function_url', 'https://isolated.example.test/functions/v1/send-welcome-email');
  insert into auth.users (id, email, raw_user_meta_data)
  values ('00000000-0000-0000-0000-000000000002', 'guest@example.test',
    '{"full_name":"Guest Name","extra_private_data":"must not leave"}'::jsonb);
  if (select count(*) from pg_temp.welcome_calls) <> 1 or
     (select url from pg_temp.welcome_calls) <> 'https://isolated.example.test/functions/v1/send-welcome-email' or
     (select body from pg_temp.welcome_calls) <> '{"email":"guest@example.test","name":"Guest Name"}'::jsonb then
    raise exception 'welcome email destination or payload was wrong';
  end if;
  raise exception 'WELCOME EMAIL ISOLATION: ALL PASSED';
end $$;
rollback;
