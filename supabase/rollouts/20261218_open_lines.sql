-- Group page: per-bill count of itemized lines with servings nobody holds (openLines), so the web's
-- "Needs your pick" stops prompting on a fully claimed bill. Additive: one new key in the snapshot.
-- Body extracted from schema.sql; grants unchanged by create or replace.

create or replace function public.web_group_snapshot(p_group_id text, p_user_id text)
returns jsonb
language sql
stable
security definer
set search_path = public
as $$
  with ex as (
    select * from public.expenses
     where group_id = p_group_id and deleted_at is null and status = 'ACTIVE'
     order by expense_date desc, created_at desc, id
  ), ledger as (
    select * from public._group_ledger(p_group_id)
  )
  select jsonb_build_object(
    'members', coalesce((
      select jsonb_agg(jsonb_build_object('userId', u.id, 'name', coalesce(nullif(btrim(u.display_name), ''), 'Someone'),
               'isPlaceholder', u.is_placeholder) order by m.joined_at)
        from public.members m join public.users u on u.id = m.user_id
       where m.group_id = p_group_id and m.status = 'ACTIVE'), '[]'::jsonb),
    'expenses', coalesce((
      select jsonb_agg(jsonb_build_object(
        'id', e.id, 'title', e.title, 'date', e.expense_date, 'createdAt', e.created_at,
        'amountSubunits', e.amount_subunits, 'currency', e.currency, 'payerUserId', e.payer_user_id,
        'payerOutsideName', e.payer_outside_name, 'splitMode', e.split_mode, 'categoryId', e.category_id,
        'splitVersion', e.split_version, 'createdBy', e.created_by,
        'taxSubunits', e.tax_subunits, 'tipSubunits', e.tip_subunits,
        'shares', coalesce((
          select jsonb_agg(jsonb_build_object('userId', s.user_id, 'owedSubunits', s.share_owed_subunits,
                   'exactSubunits', s.share_exact_subunits, 'percent', s.share_percentage,
                   'remainingSubunits', case when s.user_id = e.payer_user_id then 0
                                             else coalesce(l.remaining, s.share_owed_subunits) end,
                   'coveredSubunits', coalesce(l.covered, 0)))
            from public.shares s left join ledger l on l.share_id = s.id
           where s.expense_id = e.id and s.deleted_at is null), '[]'::jsonb),
        'participantIds', coalesce((
          select jsonb_agg(bp.user_id) from public.bill_participants bp
           where bp.expense_id = e.id and bp.deleted_at is null), '[]'::jsonb),
        'lineCount', (select count(*) from public.expense_items i where i.expense_id = e.id and i.deleted_at is null),
        'iClaimed', exists (select 1 from public.item_claims c where c.expense_id = e.id and c.user_id = p_user_id and c.deleted_at is null)
                 or exists (select 1 from public.item_shares c where c.expense_id = e.id and c.user_id = p_user_id and c.deleted_at is null),
        'iAmDone', exists (select 1 from public.bill_participants bp where bp.expense_id = e.id and bp.user_id = p_user_id
                             and bp.deleted_at is null and bp.done_at is not null),
        -- Lines with servings nobody holds yet, counted like web/src/lib/lines.ts `buildLines`: explicit
        -- portions define a line's sharing, else a legacy null-portion set takes all of it, else solo claims.
        -- The group page stops asking anyone to pick on a bill once this is 0.
        'openLines', (
          select count(*) from public.expense_items i
           where i.expense_id = e.id and i.deleted_at is null
             and i.quantity > case
               when exists (select 1 from public.item_shares s where s.item_id = i.id and s.expense_id = e.id
                              and s.deleted_at is null and s.portion_id is not null)
                 then coalesce((select sum(c.quantity) from public.item_claims c where c.item_id = i.id
                                  and c.expense_id = e.id and c.deleted_at is null and c.quantity > 0), 0)
                    + coalesce((select sum(p.quantity) from (
                        select distinct on (s.portion_id) s.quantity from public.item_shares s
                         where s.item_id = i.id and s.expense_id = e.id and s.deleted_at is null
                           and s.portion_id is not null order by s.portion_id) p), 0)
               when exists (select 1 from public.item_shares s where s.item_id = i.id and s.expense_id = e.id
                              and s.deleted_at is null and s.portion_id is null)
                 then i.quantity
               else coalesce((select sum(c.quantity) from public.item_claims c where c.item_id = i.id
                                and c.expense_id = e.id and c.deleted_at is null and c.quantity > 0), 0)
             end),
        'receipts', coalesce((
          select jsonb_agg(jsonb_build_object('id', r.id, 'url', r.url, 'mimeType', r.mime_type) order by r.created_at)
            from public.receipts r where r.expense_id = e.id and r.deleted_at is null), '[]'::jsonb),
        'comments', coalesce((
          select jsonb_agg(jsonb_build_object('id', c.id, 'userId', c.user_id, 'body', c.body, 'createdAt', c.created_at)
                   order by c.created_at)
            from public.comments c where c.expense_id = e.id and c.deleted_at is null), '[]'::jsonb)
      ) order by e.expense_date desc, e.created_at desc) from ex e), '[]'::jsonb),
    -- Paid beyond what was owed and not used by a bill yet: [toUserId] owes it back to [fromUserId].
    'extras', coalesce((
      select jsonb_agg(jsonb_build_object('fromUserId', l.creditor_user_id, 'toUserId', l.debtor_user_id,
               'currency', l.currency, 'leftSubunits', l.remaining))
        from ledger l where l.share_id is null), '[]'::jsonb),
    'payments', coalesce((
      select jsonb_agg(jsonb_build_object('id', st.id, 'fromUserId', st.from_user_id, 'toUserId', st.to_user_id,
               'amountSubunits', st.payment_amount_subunits, 'currency', st.payment_currency, 'settledAt', st.settled_at,
               'paymentApp', st.payment_app, 'createdBy', st.created_by,
               'chainId', coalesce(st.original_settlement_id, st.id), 'linkId', st.link_id,
               -- What this payment put on each bill, for a bill's per-person payment history.
               'applied', coalesce((
                 select jsonb_agg(jsonb_build_object('expenseId', sh.expense_id, 'subunits', sa.applied_amount_subunits))
                   from public.settlement_allocations sa join public.shares sh on sh.id = sa.share_id
                  where sa.settlement_id = st.id), '[]'::jsonb),
               'proof', (
                 select jsonb_build_object('id', pp.id, 'url', pp.url, 'uploadedBy', pp.uploaded_by)
                   from public.payment_proofs pp
                  where pp.settlement_id = coalesce(st.original_settlement_id, st.id) and pp.deleted_at is null
                  order by pp.created_at desc limit 1))
               order by st.settled_at desc)
        from (select * from public.settlements where group_id = p_group_id and deleted_at is null
               order by settled_at desc, id) st), '[]'::jsonb),
    'edits', coalesce((
      select jsonb_agg(jsonb_build_object('id', w.id, 'expenseId', w.expense_id, 'actorUserId', w.actor_user_id,
               'before', w.before, 'after', w.after, 'createdAt', w.created_at, 'undone', w.undone_at is not null)
               order by w.created_at desc)
        from (select * from public.web_expense_edits where group_id = p_group_id
               order by created_at desc limit 50) w), '[]'::jsonb)
  );
$$;
