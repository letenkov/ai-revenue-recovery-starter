-- Each allocation belongs to the stable case and pins both immutable sources.
alter table finding_review add unique (tenant, finding_id, revision_id);

create table recovery_allocation (
    tenant text not null,
    allocation_id text not null check (length(trim(allocation_id)) > 0),
    finding_id uuid not null,
    revision_id uuid not null,
    payment_id text not null,
    snapshot_id text not null,
    payment_row integer not null check (payment_row > 1),
    invoice_id text not null,
    amount numeric(19,2) not null check (amount > 0),
    reason text not null check (length(trim(reason)) > 0),
    actor text not null,
    created_at timestamptz not null default now(),
    correlation_id uuid not null,
    key_hash char(64) not null,
    request_hash char(64) not null,
    result_version bigint not null check (result_version > 0),
    result_status text not null check (result_status in ('PARTIALLY_RECOVERED','RECOVERED')),
    primary key (tenant,allocation_id),
    unique (tenant,key_hash),
    unique (tenant,finding_id,result_version),
    foreign key (tenant,finding_id,revision_id) references finding_review(tenant,finding_id,revision_id),
    foreign key (tenant,snapshot_id) references snapshot
);
create index allocation_payment on recovery_allocation (tenant,payment_id);
create trigger immutable before update or delete on recovery_allocation
    for each row execute function reject_mutation();
grant select, insert on recovery_allocation to rr_runtime;
