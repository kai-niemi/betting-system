-- Wagering service schema. The demo races are in V2__demo_races.sql.
-- Changefeeds use the 'diff' option so that event_op() reports 'insert' and 'update' (without it,
-- both are reported as 'upsert').

create type if not exists bet_type as enum
(
    'WIN',
    'EACH_WAY'
);

create type if not exists race_outcome as enum
(
    'WIN',
    'LOSE',
    'PENDING'
);


create table if not exists race
(
    id               uuid primary key not null default gen_random_uuid(),
    event_date       date             not null default current_date(),
    track            varchar(64)      not null,
    horse            varchar(64)      not null,
    odds             float            not null,
    outcome          race_outcome     null default 'PENDING',
    inserted_at      timestamptz      not null default clock_timestamp(),
    last_modified_at timestamptz      null
);


create table if not exists bet
(
    id                uuid primary key not null default gen_random_uuid(),
    race_id           uuid             not null,
    customer_id       uuid             not null,
    customer_name     varchar(128)     null,
    jurisdiction      varchar(3)       null,
    stake             decimal(19, 2)   not null,
    stake_currency    varchar(3)       not null,
    bet_type          bet_type         not null,
    placement_status  varchar(32)      not null,
    settlement_status varchar(32)      null,
    placement_status_detail  string    null, -- why: the placement decision's reason
    settlement_status_detail string    null, -- why: latest settlement step (payout requested, re-sent, wallet reply)
    settled           bool             null     default false,
    payout            decimal(19, 2)   null,
    payout_currency   varchar(3)       null,
    inserted_at       timestamptz      not null default clock_timestamp(),
    last_modified_at  timestamptz      null
);

alter table if exists bet
    add constraint if not exists fk_bet_ref_race
    foreign key (race_id) references race (id);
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

-- Placement requests and decisions (wagering coordinates placement)
create changefeed into '${cdc-sink-url}?topic_name=${cdc-topic-prefix}placement'
with diff
         as select id           as event_id,
                   aggregate_id as aggregate_id,
                   event_op()   as event_type,
                   payload
            from outbox
            where event_op() != 'delete'
              and aggregate_type = 'placement';

-- Settlement payout requests
create changefeed into '${cdc-sink-url}?topic_name=${cdc-topic-prefix}settlement'
with diff
         as select id           as event_id,
                   aggregate_id as aggregate_id,
                   event_op()   as event_type,
                   payload
            from outbox
            where event_op() != 'delete'
              and aggregate_type = 'settlement';

-- Registration replies (jurisdiction check)
create changefeed into '${cdc-sink-url}?topic_name=${cdc-topic-prefix}wagering-registration'
with diff
         as select id           as event_id,
                   aggregate_id as aggregate_id,
                   event_op()   as event_type,
                   payload
            from outbox
            where event_op() != 'delete'
              and aggregate_type = 'registration';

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

-- Saga state of the placement and settlement journeys: one row per journey and type (a winning bet has
-- both), written in the transaction that starts it. State changes are compare-and-set, so a duplicate or
-- late input changes nothing. The reaper scans for rows past their deadline. Finished journeys are kept.
create table if not exists saga
(
    id         uuid        not null,               -- saga id: the bet id
    type       varchar(16) not null,
    state      varchar(16) not null,
    attempts   int         not null default 0,     -- settlement re-sends
    deadline   timestamptz not null,
    created_at timestamptz not null,
    updated_at timestamptz not null,

    primary key (id, type),
    constraint check_saga_type check (type in ('placement', 'settlement')),
    constraint check_saga_state check (state in
        ('AWAITING_REPLIES', 'APPROVED', 'REJECTED', 'ROLLBACK', 'AWAITING_PAYOUT', 'PAID', 'ABANDONED'))
);

-- Reaper scan: only journeys still waiting
create index if not exists idx_saga_due
    on saga (deadline)
    where state in ('AWAITING_REPLIES', 'AWAITING_PAYOUT');
