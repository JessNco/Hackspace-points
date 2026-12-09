-- Stream A5 (MySQL / MariaDB version of the h2/postgresql V13; keep mysql and mariadb copies identical).
alter table task add column extra_fields varchar(4000) default '[]' not null;
alter table task add column due_override_at datetime(6);
alter table completion add column data varchar(4000) default '{}' not null;
