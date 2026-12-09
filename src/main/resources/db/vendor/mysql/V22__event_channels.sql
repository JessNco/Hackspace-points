-- Events (MySQL / MariaDB version of the h2/postgresql V22; keep mysql and mariadb copies identical).
-- Spring Integration's channel message table (JdbcChannelMessageStore), from its schema-mysql.sql: the transactional
-- outbox and the jdbc broadcast log. The table name must stay upper case (Spring Integration's queries use it so,
-- and MySQL table names are case-sensitive on Linux). CREATED_DATE is epoch milliseconds (bigint), not a datetime.
create table INT_CHANNEL_MESSAGE (
    MESSAGE_ID       char(36)     not null,
    GROUP_KEY        char(36)     not null,
    CREATED_DATE     bigint       not null,
    MESSAGE_PRIORITY bigint,
    MESSAGE_SEQUENCE bigint       not null auto_increment unique,
    MESSAGE_BYTES    mediumblob,
    REGION           varchar(100) not null,
    constraint INT_CHANNEL_MESSAGE_PK primary key (REGION, GROUP_KEY, CREATED_DATE, MESSAGE_SEQUENCE)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_bin;

create index INT_CHANNEL_MSG_DELETE_IDX on INT_CHANNEL_MESSAGE (REGION, GROUP_KEY, MESSAGE_ID);
