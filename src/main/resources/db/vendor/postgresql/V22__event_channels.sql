-- Events: Spring Integration's channel message table (JdbcChannelMessageStore), from its schema-postgresql.sql.
-- It holds the transactional outbox (group events.delivery, then one group per sink) and, with the jdbc/postgres
-- broadcast transports, the short-lived live-update log. Rows are grouped by REGION + GROUP_KEY. See README "Events".
-- Differs from the h2 copy (sequence default, bytea, NOTIFY trigger): MigrationLayoutTest exempts V22.
create sequence INT_MESSAGE_SEQ start with 1 increment by 1 no cycle;

create table INT_CHANNEL_MESSAGE (
    MESSAGE_ID       char(36)     not null,
    GROUP_KEY        char(36)     not null,
    CREATED_DATE     bigint       not null,
    MESSAGE_PRIORITY bigint,
    MESSAGE_SEQUENCE bigint       not null default nextval('INT_MESSAGE_SEQ'),
    MESSAGE_BYTES    bytea,
    REGION           varchar(100) not null,
    constraint INT_CHANNEL_MESSAGE_PK primary key (REGION, GROUP_KEY, CREATED_DATE, MESSAGE_SEQUENCE)
);

create index INT_CHANNEL_MSG_DELETE_IDX on INT_CHANNEL_MESSAGE (REGION, GROUP_KEY, MESSAGE_ID);

-- "postgres" broadcast transport: every insert NOTIFYs 'REGION GROUP_KEY' on commit; the instances LISTEN
-- (PostgresChannelMessageTableSubscriber) and read the new live-update rows at once instead of waiting for a poll.
create function INT_CHANNEL_MESSAGE_NOTIFY_FCT()
returns trigger as
$BODY$
begin
    perform pg_notify('int_channel_message_notify', NEW.REGION || ' ' || NEW.GROUP_KEY);
    return NEW;
end;
$BODY$
language plpgsql;

create trigger INT_CHANNEL_MESSAGE_NOTIFY_TRG
after insert on INT_CHANNEL_MESSAGE
for each row
execute procedure INT_CHANNEL_MESSAGE_NOTIFY_FCT();
