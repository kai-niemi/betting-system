-- Customer service schema.
-- Changefeeds use the 'diff' option so that event_op() reports 'insert' and 'update' (without it,
-- both are reported as 'upsert').

create table if not exists customer
(
    id                       uuid                not null default gen_random_uuid(),
    operator_id              uuid                null,
    email                    varchar(256) unique not null,
    name                     varchar(128)        not null,
    jurisdiction             varchar(3)          not null,
    status                   varchar(32)         not null,
    status_detail            string              null, -- why: the decision's reason (rejecting participant on rollback)
    spending_budget_amount   decimal(19, 2)      not null,
    spending_budget_currency varchar(3)          not null,

    primary key (id)
);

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

-- Registration requests and decisions (the customer service coordinates registration)
create changefeed into '${cdc-sink-url}?topic_name=${cdc-topic-prefix}registration'
with diff
         as select id           as event_id,
                   aggregate_id as aggregate_id,
                   event_op()   as event_type,
                   payload
            from outbox
            where event_op() != 'delete'
              and aggregate_type = 'registration';

-- Placement replies (spending limit)
create changefeed into '${cdc-sink-url}?topic_name=${cdc-topic-prefix}customer-placement'
with diff
         as select id           as event_id,
                   aggregate_id as aggregate_id,
                   event_op()   as event_type,
                   payload
            from outbox
            where event_op() != 'delete'
              and aggregate_type = 'placement';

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

-- The customer service's own record of each placement step (per saga and step), written in the same
-- transaction as the step's effect and its outbox reply. A redelivered request replays the recorded
-- outcome; a request arriving after its compensation is ignored; a compensation arriving before its
-- request is recorded so that the request is ignored when it comes.
-- Rows are kept (no TTL): unlike the wallet, this service has no ledger to fall back on, so an expired
-- row would let a redelivered or late request take spending credits again. At demo scale the table is
-- kept forever; a production system would archive old rows, not expire them.
create table if not exists saga_step
(
    saga_id      uuid           not null,
    step         varchar(32)    not null,
    state        varchar(16)    not null,
    outcome      varchar(16)    null,      -- APPROVED | REJECTED from the forward step; null if compensated first
    amount       decimal(19, 2) null,      -- credits taken (APPROVED only)
    currency     varchar(3)     null,
    period_start timestamptz    null,      -- spending period the credits were taken in
    updated_at   timestamptz    not null default now(),

    primary key (saga_id, step),
    constraint check_saga_step_state check (state in ('DONE', 'COMPENSATED')),
    constraint check_saga_step_outcome check (outcome is null or outcome in ('APPROVED', 'REJECTED'))
);

-- Spending per customer and period: one row per aligned period bucket (computed in Java from the
-- service clock), created by the first placement in the period. A placement adds its stake with a
-- conditional upsert, in the same transaction as its saga_step claim and outbox reply; a compensation
-- subtracts it from the period recorded in saga_step. The check makes overspending impossible whatever
-- the number of service instances. Rows expire a day after their last change (row-level TTL); a period
-- that old can no longer be spent in or released into. SpendingBudgetService.MAX_PERIOD must match
-- the TTL: a longer spending period would lose its row while still current.
create table if not exists spending_period
(
    customer_id  uuid           not null,
    period_start timestamptz    not null,
    spent        decimal(19, 2) not null,
    budget       decimal(19, 2) not null,
    currency     varchar(3)     not null,

    primary key (customer_id, period_start),
    constraint check_spending_period_spent check (spent >= 0 and spent <= budget)
);
alter table spending_period set (ttl_expire_after = '1 day');

-- Saga state of the registration journey: one row per journey, written in the transaction that starts
-- it. State changes are compare-and-set, so a duplicate or late input changes nothing. The reaper scans
-- for rows past their deadline. Finished journeys are kept.
create table if not exists saga
(
    id         uuid        not null,               -- saga id: the customer id
    type       varchar(16) not null,
    state      varchar(16) not null,
    attempts   int         not null default 0,
    deadline   timestamptz not null,
    created_at timestamptz not null,
    updated_at timestamptz not null,

    primary key (id, type),
    constraint check_saga_type check (type in ('registration')),
    constraint check_saga_state check (state in ('AWAITING_REPLIES', 'APPROVED', 'REJECTED', 'ROLLBACK'))
);

-- Reaper scan: only journeys still waiting
create index if not exists idx_saga_due
    on saga (deadline)
    where state = 'AWAITING_REPLIES';
