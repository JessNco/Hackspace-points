-- Stream C (MySQL / MariaDB version of the h2/postgresql V21; keep mysql and mariadb copies identical).
create table task_alert (
    task_id     bigint      not null,
    cycle_start datetime(6) not null,
    level       integer     not null,
    primary key (task_id),
    constraint task_alert_task_fk foreign key (task_id) references task (id)
) engine=InnoDB default charset=utf8mb4 collate=utf8mb4_bin;
