create table document_text (
    tenant text not null,
    snapshot_id text not null,
    document text not null,
    segments text[] not null,
    primary key (tenant,snapshot_id,document),
    foreign key (tenant,snapshot_id,document) references source_file
);

create table term_draft (
    tenant text not null,
    id uuid not null,
    snapshot_id text not null,
    contract_id text not null,
    version_id text not null,
    document text not null,
    start_offset integer not null check (start_offset >= 0),
    quote text not null,
    actor text not null,
    created_at timestamptz not null default now(),
    primary key (tenant,id),
    foreign key (tenant,snapshot_id,document) references source_file
);

create trigger immutable before update or delete on document_text
    for each row execute function reject_mutation();
create trigger immutable before update or delete on term_draft
    for each row execute function reject_mutation();
grant select, insert on document_text, term_draft to rr_runtime;
