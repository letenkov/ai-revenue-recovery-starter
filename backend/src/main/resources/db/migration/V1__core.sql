create table import_job (
    tenant text not null,
    id uuid not null,
    actor text not null,
    status text not null check (status in ('SUCCEEDED','FAILED')),
    error_code text,
    record_number integer,
    created_at timestamptz not null default now(),
    primary key (tenant,id)
);

create table snapshot (
    tenant text not null,
    id text not null,
    period text not null,
    digest char(64) not null,
    job uuid not null,
    primary key (tenant,id),
    unique (tenant,digest),
    unique (tenant,id,period),
    foreign key (tenant,job) references import_job deferrable initially deferred
);

create table source_file (
    tenant text not null,
    snapshot_id text not null,
    name text not null,
    digest char(64) not null,
    content bytea not null,
    primary key (tenant,snapshot_id,name),
    foreign key (tenant,snapshot_id) references snapshot
);

create table term_approval (
    tenant text not null,
    snapshot_id text not null,
    contract_id text not null,
    version_id text not null,
    document text not null,
    start_offset integer not null check (start_offset >= 0),
    quote text not null check (length(trim(quote)) > 0),
    actor text not null,
    reason text not null check (length(trim(reason)) > 0),
    approved_at timestamptz not null default now(),
    primary key (tenant,snapshot_id,contract_id,version_id),
    foreign key (tenant,snapshot_id,document) references source_file
);

-- All outcomes have provenance. Only a positive gap opens a finding.
create table calculation (
    tenant text not null,
    id uuid not null,
    snapshot_id text not null,
    contract_id text not null,
    period text not null,
    rule_code text not null,
    rule_version text not null,
    input_hash char(64) not null,
    outcome text not null check (outcome in ('BLOCKED','CANDIDATE','CLEAR','OVERBILLED_OUT_OF_SCOPE')),
    reason text not null,
    accepted bigint,
    expected numeric(19,2),
    invoiced numeric(19,2),
    gap numeric(19,2),
    evidence jsonb not null,
    created_at timestamptz not null default now(),
    primary key (tenant,id),
    unique (tenant,contract_id,period,rule_code,input_hash),
    unique (tenant,contract_id,period,rule_code,id),
    foreign key (tenant,snapshot_id,period) references snapshot(tenant,id,period),
    check (case when outcome = 'BLOCKED' then num_nonnulls(expected,invoiced,gap,accepted) = 0
           else num_nonnulls(expected,invoiced,gap,accepted) = 4 and expected >= 0 and invoiced >= 0
                and gap = expected - invoiced and
                case outcome when 'CANDIDATE' then gap > 0 when 'CLEAR' then gap = 0 else gap < 0 end end)
);

create table finding (
    tenant text not null,
    id uuid not null,
    contract_id text not null,
    period text not null,
    rule_code text not null,
    current_revision uuid not null,
    row_version bigint not null default 0,
    primary key (tenant,id),
    unique (tenant,contract_id,period,rule_code),
    foreign key (tenant,contract_id,period,rule_code,current_revision)
        references calculation(tenant,contract_id,period,rule_code,id)
);

create table audit_event (
    tenant text not null,
    id bigint generated always as identity,
    actor text not null,
    action text not null,
    resource text not null,
    correlation_id uuid not null,
    created_at timestamptz not null default now(),
    primary key (tenant,id)
);

create function reject_mutation() returns trigger language plpgsql as $$
begin
    raise exception 'immutable record';
end;
$$;

do $$
declare
    relation_name text;
begin
    foreach relation_name in array array['import_job','snapshot','source_file','term_approval','calculation','audit_event']
    loop
        execute format('create trigger immutable before update or delete on %I for each row execute function reject_mutation()', relation_name);
    end loop;
end;
$$;
