-- Disable the new endpoint and retain its replay records for safe reapplication.
revoke execute on function public.add_web_dish_once(text, text, text, uuid, text, integer, bigint, bigint) from service_role;
