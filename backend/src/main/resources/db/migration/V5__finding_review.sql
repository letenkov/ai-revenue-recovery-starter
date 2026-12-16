-- The immutable calculation owns the evidence and the original potential.
create table finding_review (
    tenant text not null,
    finding_id uuid not null,
    revision_id uuid not null,
    expected_version bigint not null check (expected_version >= 0),
    decision text not null check (decision in ('CONFIRM','REJECT')),
    confirmed_amount numeric(19,2) not null check (confirmed_amount >= 0),
    reason text not null check (length(trim(reason)) > 0),
    actor text not null,
    reviewed_at timestamptz not null default now(),
    correlation_id uuid not null,
    check ((decision='CONFIRM' and confirmed_amount > 0) or (decision='REJECT' and confirmed_amount=0)),
    primary key (tenant,revision_id),
    unique (tenant,finding_id,expected_version),
    foreign key (tenant,finding_id) references finding,
    foreign key (tenant,revision_id) references calculation
);

create trigger immutable before update or delete on finding_review
    for each row execute function reject_mutation();
grant select, insert on finding_review to rr_runtime;
