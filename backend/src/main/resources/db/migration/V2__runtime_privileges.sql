-- rr_runtime is a NOLOGIN group provisioned by the cluster administrator.
revoke create on schema public from public;
grant usage on schema public to rr_runtime;
grant select, insert on snapshot, source_file, import_job, term_approval,
    calculation, finding, audit_event to rr_runtime;
-- SELECT FOR UPDATE needs UPDATE on at least one column. V1 still rejects row changes.
grant update (id) on snapshot to rr_runtime;
grant update (current_revision, row_version) on finding to rr_runtime;
