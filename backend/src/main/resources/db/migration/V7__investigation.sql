alter table api_job drop constraint api_job_kind_check;
alter table api_job add constraint api_job_kind_check check (kind in ('IMPORT','RUN','INVESTIGATE'));

create table investigation_target (
    tenant text not null,
    job_id uuid not null,
    finding_id uuid not null,
    revision_id uuid not null,
    primary key (tenant,job_id),
    foreign key (tenant,job_id) references api_job,
    foreign key (tenant,finding_id) references finding,
    foreign key (tenant,revision_id) references calculation
);
create table investigation_result (
    tenant text not null,
    job_id uuid not null,
    conclusion jsonb not null,
    outcome text not null,
    model text not null,
    prompt_version text not null,
    prompt_hash char(64) not null,
    turns integer not null check (turns between 0 and 6),
    tokens integer not null check (tokens between 0 and 12000),
    elapsed_ns bigint not null check (elapsed_ns >= 0),
    created_at timestamptz not null default now(),
    primary key (tenant,job_id),
    foreign key (tenant,job_id) references investigation_target
);
create trigger immutable before update or delete on investigation_target
    for each row execute function reject_mutation();
create trigger immutable before update or delete on investigation_result
    for each row execute function reject_mutation();
grant select,insert on investigation_target,investigation_result to rr_runtime;
