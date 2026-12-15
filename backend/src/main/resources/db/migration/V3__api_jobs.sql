-- Durable HTTP requests. CLI import_job stays immutable and remains readable.
create table api_job (
    tenant text not null,
    id uuid not null,
    kind text not null check (kind in ('IMPORT','RUN')),
    actor text not null,
    key_hash char(64) not null,
    digest char(64) not null,
    payload bytea,
    status text not null default 'PENDING' check (status in ('PENDING','RUNNING','SUCCEEDED','FAILED')),
    attempts integer not null default 0 check (attempts between 0 and 3),
    ready_at timestamptz not null default now(),
    lease_until timestamptz,
    deadline timestamptz,
    error_code text,
    primary key(tenant,id),
    unique(tenant,kind,key_hash),
    check ((status in ('PENDING','RUNNING')) = (payload is not null)),
    check ((status='RUNNING') = (lease_until is not null and deadline is not null))
);
create index api_job_ready on api_job (ready_at, id) where status in ('PENDING','RUNNING');
grant select, insert on api_job to rr_runtime;
grant update (status, attempts, ready_at, lease_until, deadline, error_code, payload)
    on api_job to rr_runtime;
