-- Phase 3 of docs/features/membership-and-storage-hardening.md: a self-join with no join grant now lands as
-- LEFT. Apply only after the owner confirms every tester runs the build that resolves on the server before
-- joining (§9). Same text as schema.sql.
create or replace function private.join_grants_enforced() returns boolean
language sql stable set search_path = '' as $$ select true $$;

-- Rollback (phase 3 only):
-- create or replace function private.join_grants_enforced() returns boolean
-- language sql stable set search_path = '' as $$ select false $$;
