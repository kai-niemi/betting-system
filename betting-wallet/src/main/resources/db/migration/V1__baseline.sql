-- Wallet service schema: a double-entry ledger.
-- Changefeeds use the 'diff' option so that event_op() reports 'insert' and 'update' (without it,
-- both are reported as 'upsert').

-- Account plan: operators have EXPENSE ('E') accounts, customers LIABILITY ('L') accounts
create type if not exists account_type as enum ('A', 'L', 'E', 'R');
create type if not exists account_class as enum ('OPERATOR', 'CUSTOMER');

-- Using inheritance structure in ORM with account_class as discriminator
create table if not exists account
(
    id               uuid           not null default gen_random_uuid(),
    account_class    account_class  not null,
    jurisdiction     varchar(3)     not null,
    foreign_id       uuid           null,
    operator_id      uuid           null,
    balance          decimal(19, 2) not null,
    currency         varchar(3)     not null,
    balance_unit     string as (concat(balance::string, ' ', currency)) virtual,
    name             varchar(512)   not null,
    description      varchar(1024)  null,
    account_type     account_type   not null,
    closed           boolean        not null default false,
    allow_negative   integer        not null default 0,
    inserted_at      timestamptz    not null default clock_timestamp(),
    last_modified_at timestamptz    null,

    primary key (id)
);

comment on column account.foreign_id is 'Foreign entity ID relevant only for customer accounts';
comment on column account.operator_id is 'Foreign entity ID relevant only for customer accounts';

create index on account (foreign_id);

create index on account (jurisdiction, account_class)
    storing (balance, currency, name, description, account_type, closed, allow_negative, inserted_at, last_modified_at);

create table if not exists transaction
(
    id               uuid        not null default gen_random_uuid(),
    booking_date     date        not null default current_date(),
    transfer_date    date        not null default current_date(),
    transaction_type varchar(32) not null,
    jurisdiction     varchar(3)  not null,

    primary key (id)
);

create table if not exists transaction_item
(
    transaction_id       uuid           not null,
    account_id           uuid           not null,
    amount               decimal(19, 2) not null,
    currency             varchar(3)     not null,
    note                 varchar(512),
    running_balance      decimal(19, 2) not null,
    amount_unit          string as (concat(amount::string, ' ', currency)) virtual,
    running_balance_unit string as (concat(running_balance::string, ' ', currency)) virtual,
    jurisdiction         varchar(3)     not null,

    primary key (transaction_id, account_id)
);

------------------------------------------------
-- Constraints on account
------------------------------------------------

alter table if exists account
    add constraint if not exists check_account_allow_negative check (allow_negative between 0 and 1);
alter table if exists account
    add constraint if not exists check_account_positive_balance check (balance * abs(allow_negative - 1) >= 0);

alter table if exists account
    add constraint if not exists fk_account_ref_account
    foreign key (operator_id) references account (id);

------------------------------------------------
-- Constraints on transaction_item
------------------------------------------------

alter table if exists transaction_item
    add constraint if not exists fk_region_ref_transaction
    foreign key (transaction_id) references transaction (id);

alter table if exists transaction_item
    add constraint if not exists fk_region_ref_account
    foreign key (account_id) references account (id);

-- Transactional outbox: every saga event is written here in the same transaction as the state
-- change and published to Kafka by a changefeed per aggregate type. id and aggregate_id are
-- computed from the payload; rows expire after an hour (row-level TTL).
create table if not exists outbox
(
    id             uuid as ((payload ->> 'eventId')::UUID) stored,
    aggregate_id   uuid as ((payload ->> 'entityId')::UUID) stored,
    aggregate_type varchar(32) not null,
    payload        jsonb       not null,

    primary key (id)
);

alter table outbox set (ttl_expire_after = '1 hour');

-- Registration replies (accounts and welcome bonus)
create changefeed into '${cdc-sink-url}?topic_name=${cdc-topic-prefix}wallet-registration'
with diff
         as select id           as event_id,
                   aggregate_id as aggregate_id,
                   event_op()   as event_type,
                   payload
            from outbox
            where event_op() != 'delete'
              and aggregate_type = 'registration';

-- Placement replies (wager)
create changefeed into '${cdc-sink-url}?topic_name=${cdc-topic-prefix}wallet-placement'
with diff
         as select id           as event_id,
                   aggregate_id as aggregate_id,
                   event_op()   as event_type,
                   payload
            from outbox
            where event_op() != 'delete'
              and aggregate_type = 'placement';

-- Settlement replies (payout)
create changefeed into '${cdc-sink-url}?topic_name=${cdc-topic-prefix}wallet-settlement'
with diff
         as select id           as event_id,
                   aggregate_id as aggregate_id,
                   event_op()   as event_type,
                   payload
            from outbox
            where event_op() != 'delete'
              and aggregate_type = 'settlement';

-- HTTP idempotency keys, per (scope, idempotency_key), where scope is the authenticated principal or
-- tenant. Fingerprint is the raw 32 byte SHA-256 of the canonical request. Rows are deleted by
-- row-level TTL at expires_at; a row that has expired but is not yet deleted is claimed again in place.
create table if not exists idempotency_record
(
    scope             varchar(255) not null,
    idempotency_key   varchar(255) not null,
    fingerprint       bytea        not null,
    resource_id       uuid         not null,
    created_at        timestamptz  not null default now(),
    expires_at        timestamptz  not null,

    primary key (scope, idempotency_key)
);

alter table idempotency_record set (ttl_expiration_expression = 'expires_at');

-- The wallet's own record of each saga step (per saga and step), written in the same transaction as
-- the step's effect and its outbox reply. A redelivered request gets the recorded outcome without its
-- funds being checked again; a request arriving after its compensation is ignored; a compensation
-- arriving before its request is recorded so that the request is ignored when it comes.
-- Steps: registration.accounts, placement.wager. Payouts are keyed by their transaction id alone.
create table if not exists saga_step
(
    saga_id    uuid        not null,
    step       varchar(32) not null,
    state      varchar(16) not null,
    outcome    varchar(16) null,      -- APPROVED | REJECTED from the forward step; null if compensated first
    updated_at timestamptz not null default now(),

    primary key (saga_id, step),
    constraint check_saga_step_state check (state in ('DONE', 'COMPENSATED')),
    constraint check_saga_step_outcome check (outcome is null or outcome in ('APPROVED', 'REJECTED'))
);

-- Only an approved, never-compensated step expires: the booked transaction (which never expires)
-- records the same thing, and a fresh claim finds it. A REJECTED or COMPENSATED row is the only record
-- that the step must not book, so it is kept (a NULL expiration never expires).
alter table saga_step set (ttl_expiration_expression =
    'CASE WHEN state = ''DONE'' AND outcome = ''APPROVED'' THEN updated_at + INTERVAL ''8 days'' ELSE NULL END');
