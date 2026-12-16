create or replace function public.push_money(p_subunits bigint, p_currency text)
returns text language sql immutable set search_path = public as $$
  select case
    when upper(p_currency) in ('JPY','KRW','VND','CLP','ISK','UGX','PYG','RWF','XAF','XOF') then
      coalesce(case upper(p_currency) when 'JPY' then '¥' when 'KRW' then '₩' end, upper(p_currency) || ' ')
        || to_char(p_subunits / 100.0,
             case when p_subunits % 100 = 0 then 'FM999,999,999,990' else 'FM999,999,999,990.00' end)
    else
      coalesce(case upper(p_currency)
                 when 'USD' then '$' when 'EUR' then '€' when 'GBP' then '£' when 'INR' then '₹'
                 when 'CAD' then 'CA$' when 'AUD' then 'A$' when 'KES' then 'KSh ' end,
               upper(p_currency) || ' ')
        || to_char(p_subunits / 100.0, 'FM999,999,999,990.00')
  end
$$;
