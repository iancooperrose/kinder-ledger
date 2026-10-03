-- Kinder Ledger 1.0.0-M1 schema (plan §3).
-- Only ledger_transaction is reloaded from kinder-ledger.csv at startup (D-28); every other table persists (D-39).

create table child (
    id            text primary key,           -- slug, e.g. connor-bouchard
    owner_name    text not null unique,       -- as written in the CSV owner column
    nickname      text not null,
    date_of_birth date not null,
    sort_order    int  not null unique        -- same-day tie-break (D-26)
);

insert into child (id, owner_name, nickname, date_of_birth, sort_order) values
    ('connor-bouchard',   'Connor Bouchard',   'Connor', date '2011-04-02', 1),
    ('kathleen-bouchard', 'Kathleen Bouchard', 'Kate',   date '2013-10-09', 2),
    ('elizabeth-rose',    'Elizabeth Rose',    'Coop',   date '2015-09-01', 3);  -- D-14

-- Mirror of the CSV v2 columns (D-40) plus seq, the row's position in the file.
-- No uniqueness on (owner, type, date, kind): the seed has same-day duplicates (R-28).
create table ledger_transaction (
    id          uuid primary key,
    seq         int  not null unique,
    date        date not null,
    description text not null,
    amount      numeric(12, 2) not null,
    balance     numeric(12, 2) not null,
    owner_id    text not null references child (id),
    type        text not null check (type in ('spending', 'savings')),
    kind        text not null check (kind in ('opening', 'allowance', 'interest', 'deposit', 'withdrawal', 'adjustment', 'transfer')),
    rate        numeric(6, 4),
    status      text not null check (status in ('posted', 'void'))
);

create index ledger_transaction_account_date on ledger_transaction (owner_id, type, date);
create index ledger_transaction_kind on ledger_transaction (kind);
create index ledger_transaction_status on ledger_transaction (status);

-- Users and roles (D-30). Passwords are set later: ian from ADMIN_INITIAL_PASSWORD, others by ian (D-37).
create table app_user (
    username             text primary key,
    password_hash        text,
    role                 text not null check (role in ('ADMIN', 'READ_ALL', 'READ_OWN')),
    owner_id             text references child (id),
    must_change_password boolean not null default true,
    enabled              boolean not null default true,
    created_at           timestamptz not null default now(),
    updated_at           timestamptz not null default now(),
    constraint app_user_owner_scope check ((role = 'READ_OWN') = (owner_id is not null))
);

insert into app_user (username, role, owner_id) values
    ('ian',      'ADMIN',    null),
    ('aimee',    'READ_ALL', null),
    ('matt',     'READ_ALL', null),
    ('michelle', 'READ_ALL', null),
    ('kristin',  'READ_ALL', null),
    ('laurel',   'READ_ALL', null),
    ('connor',   'READ_OWN', 'connor-bouchard'),
    ('kate',     'READ_OWN', 'kathleen-bouchard'),
    ('coop',     'READ_OWN', 'elizabeth-rose');

-- Withholding for a 13+ child's Sunday (D-22, D-46). No row means full rate.
create table allowance_override (
    owner_id   text not null references child (id),
    sunday     date not null check (extract(isodow from sunday) = 7),
    mode       text not null check (mode in ('half', 'none')),
    reason     text not null check (length(trim(reason)) > 0),
    created_by text not null references app_user (username),
    created_at timestamptz not null default now(),
    primary key (owner_id, sunday)
);

-- Monthly savings tiers (requirements). min inclusive, max exclusive; null rate = market rate (D-23).
create table interest_tier (
    min_balance  numeric(12, 2) primary key,
    max_balance  numeric(12, 2),
    monthly_rate numeric(6, 4),
    label        text not null
);

insert into interest_tier (min_balance, max_balance, monthly_rate, label) values
    (0.00,     1000.00,  0.0200, 'Interest (26.82% APR)'),
    (1000.00,  2000.00,  0.0150, 'Interest (18.56% APR)'),
    (2000.00,  3000.00,  0.0100, 'Interest (12.68% APR)'),
    (3000.00,  5000.00,  0.0050, 'Interest (6.17% APR)'),
    (5000.00,  10000.00, 0.0025, 'Interest (3.04% APR)'),
    (10000.00, null,     null,   'Interest (Market APR)');

create table setting (
    key        text primary key,
    value      text,
    updated_by text,
    updated_at timestamptz not null default now()
);

insert into setting (key, value) values
    ('market_monthly_rate', null),               -- entered manually (D-23)
    ('allowance_catch_up_after', '2026-09-27');  -- last allowance in the seed (D-44)

-- Edit history (recommendation 14). txn_id has no FK because ledger_transaction is reloaded.
create table audit_event (
    id          bigserial primary key,
    at          timestamptz not null default now(),
    username    text not null,
    action      text not null,
    txn_id      uuid,
    owner_id    text references child (id),
    before      jsonb,
    after       jsonb,
    data_commit text
);

create index audit_event_txn on audit_event (txn_id);
create index audit_event_owner_at on audit_event (owner_id, at);

-- Load, commit, push, backup and job outcomes for the status page.
create table system_event (
    id      bigserial primary key,
    at      timestamptz not null default now(),
    kind    text not null,
    outcome text not null check (outcome in ('ok', 'warning', 'failed')),
    message text not null,
    details jsonb
);

create index system_event_kind_at on system_event (kind, at desc);
