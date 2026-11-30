-- Part 2: run after vault secret welcome_email_function_url exists.
create or replace function public.welcome_email_on_signup()
returns trigger language plpgsql security definer set search_path = public as $$
declare
  v_key text;
  v_url text;
begin
  select decrypted_secret into v_key from vault.decrypted_secrets where name = 'welcome_email_service_key';
  select decrypted_secret into v_url from vault.decrypted_secrets where name = 'welcome_email_function_url';
  if v_key is null or v_url is null then
    return new;
  end if;
  perform net.http_post(
    url                  := v_url,
    body                 := jsonb_build_object('email', new.email, 'name',
                              coalesce(nullif(new.raw_user_meta_data->>'full_name', ''),
                                       nullif(new.raw_user_meta_data->>'name', ''))),
    headers              := jsonb_build_object('Authorization', 'Bearer ' || v_key,
                                               'Content-Type', 'application/json'),
    timeout_milliseconds := 5000
  );
  return new;
exception when others then
  raise warning 'welcome_email_on_signup: %', sqlerrm;
  return new;
end $$;
