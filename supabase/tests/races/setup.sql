-- Committed fixture for races.sh. Load into a THROWAWAY database only: unlike the other fixtures it does not roll back.
insert into public.users (id, display_name, created_at, updated_at) values ('aaaaaaaa-0000-0000-0000-000000000001','Andrew',1,1),('aaaaaaaa-0000-0000-0000-000000000002','Tom',1,1),('aaaaaaaa-0000-0000-0000-000000000003','Joe',1,1);
insert into public.users (id, display_name, is_placeholder, placeholder_group_id, created_at, updated_at) values ('aaaaaaaa-0000-0000-0000-000000000004','Bob',true,'q1',1,1),('aaaaaaaa-0000-0000-0000-000000000005','Alice',true,'w',1,1);
insert into public.groups (id, name, invite_token, created_at, created_by, updated_at, kind) values ('q1','Quick split','q1',1,'aaaaaaaa-0000-0000-0000-000000000001',1,'quick'),
 ('q2','Quick split','q2',1,'aaaaaaaa-0000-0000-0000-000000000001',1,'quick');
insert into public.groups (id, name, invite_token, created_at, created_by, updated_at) values ('w','Tulum','inv-w',1,'aaaaaaaa-0000-0000-0000-000000000003',1);
insert into public.members (id, group_id, user_id, joined_at, created_at, updated_at, is_admin) values
 ('m1','q1','aaaaaaaa-0000-0000-0000-000000000001',1,1,1,true),('m2','q1','aaaaaaaa-0000-0000-0000-000000000002',1,1,1,false),('m3','q1','aaaaaaaa-0000-0000-0000-000000000004',1,1,1,false),
 ('m6','q2','aaaaaaaa-0000-0000-0000-000000000001',1,1,1,true),('m7','q2','aaaaaaaa-0000-0000-0000-000000000002',1,1,1,false),
 ('m4','w','aaaaaaaa-0000-0000-0000-000000000005',1,1,1,false),('m5','w','aaaaaaaa-0000-0000-0000-000000000003',1,1,1,true);
insert into public.expenses (id, group_id, title, amount_subunits, currency, expense_date, split_mode, payer_user_id, created_by, created_at, updated_at)
 values ('e1','q1','Dinner',9000,'USD','2026-11-12','EXACT','aaaaaaaa-0000-0000-0000-000000000001','aaaaaaaa-0000-0000-0000-000000000001',1,1),
 ('e2','q2','Lunch',2000,'USD','2026-11-13','EXACT','aaaaaaaa-0000-0000-0000-000000000001','aaaaaaaa-0000-0000-0000-000000000001',1,1);
insert into public.shares (id, expense_id, user_id, share_owed_subunits, created_at, updated_at) values
 ('s-a','e1','aaaaaaaa-0000-0000-0000-000000000001',3000,1,1),('s-t','e1','aaaaaaaa-0000-0000-0000-000000000002',3000,1,1),('s-b','e1','aaaaaaaa-0000-0000-0000-000000000004',3000,1,1),
 ('s2-a','e2','aaaaaaaa-0000-0000-0000-000000000001',1000,1,1),('s2-t','e2','aaaaaaaa-0000-0000-0000-000000000002',1000,1,1);
select set_config('request.jwt.claims', '{"sub":"aaaaaaaa-0000-0000-0000-000000000001","role":"authenticated"}', false);
select public.make_group_from_quick_splits('g','Trip','🏔️','USD',array['q1'],'[]'::jsonb,10)->>'ok' as moved;
select public.make_group_from_quick_splits('g2','Lunch club','🥪','USD',array['q2'],'[]'::jsonb,11)->>'ok' as moved2;
select public.create_web_expense('w','aaaaaaaa-0000-0000-0000-000000000005','we1','Groceries',1000,'USD','2026-11-01','aaaaaaaa-0000-0000-0000-000000000003','EVEN',
  '[{"user_id":"aaaaaaaa-0000-0000-0000-000000000005"},{"user_id":"aaaaaaaa-0000-0000-0000-000000000003"}]'::jsonb,null,null,100)->>'ok' as web_expense;
