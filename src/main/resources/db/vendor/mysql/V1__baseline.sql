-- Baseline (MySQL / MariaDB): the same schema as the h2/postgresql V1, in MySQL syntax. Keep this file
-- byte-identical in db/vendor/mysql and db/vendor/mariadb (MigrationLayoutTest checks).
--   timestamp(6) with time zone -> datetime(6) holding UTC (what Hibernate maps Instant to on MySQL/MariaDB;
--                                  datetime, not timestamp, so dates after 2038 work)
--   identity                    -> auto_increment
--   boolean                     -> boolean (tinyint(1))
-- utf8mb4_bin everywhere: full Unicode, and case-/accent-sensitive comparisons like PostgreSQL and H2 (the
-- server default collations are case-insensitive, which would merge slugs or IdP subjects differing in case).
create table task (
    id               bigint        not null auto_increment,
    slug             varchar(64)   not null,
    name             varchar(80)   not null,
    description      varchar(1000) not null,
    interval_seconds bigint        not null,
    base_points      integer       not null,
    cap              float(53)     not null,
    last_done_at     datetime(6)   not null,
    created_at       datetime(6)   not null,
    created_by       varchar(255)  not null,
    archived         boolean       not null,
    uma_resource_id  varchar(64),
    version          bigint        not null,
    primary key (id),
    constraint task_slug_unique unique (slug)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_bin;

create table completion (
    id        bigint       not null auto_increment,
    task_id   bigint       not null,
    user_sub  varchar(255) not null,
    user_name varchar(255) not null,
    points    integer      not null,
    done_at   datetime(6)  not null,
    primary key (id),
    constraint completion_task_fk foreign key (task_id) references task (id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_bin;

create index completion_task_done on completion (task_id, done_at);
create index completion_user_done on completion (user_sub, done_at);
