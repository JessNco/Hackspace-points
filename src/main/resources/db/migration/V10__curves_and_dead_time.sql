-- Stream A1: curve shapes and dead time. Existing tasks keep today's behaviour: LINEAR, no dead time.
-- (New tasks get LOGISTIC + ~12% dead time from the application, not from these column defaults.)
alter table task add column curve varchar(16) default 'LINEAR' not null;
alter table task add column dead_time_seconds bigint default 0 not null;
alter table task add column steepness float(53) default 6 not null;
alter table task add column start_multiplier float(53) default 1 not null;
