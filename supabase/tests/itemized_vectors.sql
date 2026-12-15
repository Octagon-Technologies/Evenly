-- psql -Xv ON_ERROR_STOP=1 -f supabase/tests/itemized_vectors.sql from the repository root.
-- Read the actual Kotlin fixtures on the client. No server file access.
\set vectors `cat test-vectors/bill-split.json`
begin;
create temp table inputs as select value as v from jsonb_array_elements(:'vectors'::jsonb->'splitBill');
do $$
declare
  c jsonb;
  e text;
  x jsonb;
  got jsonb;
  count_cases integer := 0;
begin
  for c in select v from inputs loop
    e := gen_random_uuid()::text;
    x := c->'extras';
    insert into public.expenses(id,group_id,title,amount_subunits,currency,expense_date,split_mode,created_by,created_at,updated_at,
      tax_subunits,gratuity_subunits,other_charges_subunits,tip_subunits,tip_split_mode,discount_subunits)
      values(e,e,c->>'name',1,'USD','2026-12-13','ITEMIZED','host',1,1,
      coalesce((x->>'taxSubunits')::bigint,0),coalesce((x->>'gratuitySubunits')::bigint,0),
      coalesce((x->>'otherChargesSubunits')::bigint,0),coalesce((x->>'tipSubunits')::bigint,0),
      coalesce(x->>'tipSplitMode','EVEN'),coalesce((x->>'discountSubunits')::bigint,0));
    insert into public.expense_items(id,expense_id,group_id,label,quantity,unit_price_subunits,line_total_subunits,sort_order,created_at,updated_at)
      select e||(v->>'itemId'),e,e,'Food',(v->>'quantity')::int,0,(v->>'lineTotalSubunits')::bigint,0,1,1 from jsonb_array_elements(c->'items') v;
    insert into public.bill_participants(id,expense_id,group_id,user_id,created_at,updated_at)
      select gen_random_uuid(),e,e,u,1,1 from jsonb_array_elements_text(c->'participants') u;
    insert into public.item_claims(id,item_id,expense_id,group_id,user_id,quantity,created_at,updated_at)
      select gen_random_uuid(),e||(v->>'itemId'),e,e,v->>'userId',(v->>'units')::int,1,1 from jsonb_array_elements(c->'individualClaims') v;
    insert into public.item_shares(id,item_id,expense_id,group_id,user_id,portion_id,quantity,added_by,created_at,updated_at)
      select gen_random_uuid(),e||(v->>'itemId'),e,e,v->>'userId',null,1,'host',1,1 from jsonb_array_elements(c->'sharedMembers') v;
    insert into public.item_shares(id,item_id,expense_id,group_id,user_id,portion_id,quantity,added_by,created_at,updated_at)
      select gen_random_uuid(),e||(v->>'itemId'),e,e,u,v->>'portionId',(v->>'quantity')::int,'host',1,1
      from jsonb_array_elements(c->'sharedPortions') v cross join lateral jsonb_array_elements_text(v->'members') u;
    got := private.itemized_split(e);
    if got->'owed' is distinct from c->'expect'->'owedByUser' then
      raise exception '% got %, wanted %',c->>'name',got,c->'expect'->'owedByUser'; end if;
    count_cases := count_cases+1;
  end loop;
  if count_cases=0 then raise exception 'Missing money fixtures'; end if;
  raise notice '% bill split vectors passed',count_cases;
end $$;
rollback;
