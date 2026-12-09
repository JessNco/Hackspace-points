-- Stream A2: members (MySQL / MariaDB version of the h2/postgresql V11; keep mysql and mariadb copies identical).
create table app_member (
    sub          varchar(255)  not null,
    display_name varchar(255)  not null,
    first_seen   datetime(6)   not null,
    last_seen    datetime(6)   not null,
    preferences  varchar(4000) default '{}' not null,
    primary key (sub)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_bin;

-- Everyone who already claimed something is a known member.
insert into app_member (sub, display_name, first_seen, last_seen, preferences)
select user_sub, max(user_name), min(done_at), max(done_at), '{}' from completion group by user_sub;
