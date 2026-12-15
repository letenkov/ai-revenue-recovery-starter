-- Run with psql as the application role after Flyway. Read-only checks.
\set ON_ERROR_STOP on
begin read only;

select current_database() as db, current_user as runtime_role,
       rolsuper, rolcreatedb, rolcreaterole, rolbypassrls,
       pg_get_userbyid(d.datdba) as database_owner,
       has_schema_privilege('public', 'CREATE') as can_create_in_public
from pg_roles r join pg_database d on d.datname = current_database()
where r.rolname = current_user;

select relname, pg_get_userbyid(relowner) as owner, relrowsecurity as rls,
       has_table_privilege(oid, 'SELECT') as can_read,
       has_table_privilege(oid, 'INSERT') as can_insert,
       has_table_privilege(oid, 'UPDATE') as can_update,
       has_table_privilege(oid, 'DELETE') as can_delete,
       has_table_privilege(oid, 'TRUNCATE') as can_truncate
from pg_class
where relnamespace = 'public'::regnamespace and relkind = 'r'
order by relname;

select tgname, tgenabled, pg_get_triggerdef(oid) as definition
from pg_trigger
where tgrelid = 'public.audit_event'::regclass and not tgisinternal;

-- Table privileges are independent of whether a trigger rejects a particular operation.
do $$
begin
    if exists (
        select 1 from pg_class where oid = 'public.audit_event'::regclass
          and (not has_table_privilege(oid, 'INSERT')
               or has_table_privilege(oid, 'UPDATE,DELETE,TRUNCATE,TRIGGER')
               or has_any_column_privilege(oid, 'UPDATE')
               or pg_has_role(relowner, 'MEMBER'))
    ) then
        raise exception 'Check audit_event ownership and write privileges. Runtime needs INSERT only for writes.';
    end if;
end;
$$;
rollback;
