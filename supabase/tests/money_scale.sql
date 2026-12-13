do $$
begin
  if public.push_money(100100, 'JPY') is distinct from '¥1,001'
      or public.push_money(23367, 'JPY') is distinct from '¥233.67'
      or public.push_money(1, 'USD') is distinct from '$0.01' then
    raise exception 'Wrong money scale: % / % / %',
      public.push_money(100100, 'JPY'), public.push_money(23367, 'JPY'), public.push_money(1, 'USD');
  end if;
end $$;
