-- Long-running tasks (MySQL / MariaDB version of the h2/postgresql V23; keep mysql and mariadb copies identical).
alter table task add column hold_seconds bigint default 0 not null;
alter table task add column held_by_sub varchar(255);
alter table task add column held_by_name varchar(255);
alter table task add column held_at datetime(6);
alter table task add column held_points integer;
