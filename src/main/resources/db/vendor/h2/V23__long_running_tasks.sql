-- Long-running tasks: someone picks the task up (locking in its points), then marks it done later. hold_seconds is
-- how long a pick-up lasts before it is released automatically; 0 = an ordinary one-step task. The held_* columns
-- describe the current pick-up; it has expired once held_at + hold_seconds has passed.
alter table task add column hold_seconds bigint default 0 not null;
alter table task add column held_by_sub varchar(255);
alter table task add column held_by_name varchar(255);
alter table task add column held_at timestamp(6) with time zone;
alter table task add column held_points integer;
