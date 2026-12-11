-- One-off tasks: worth a fixed number of points (no ramping) and gone once claimed (spent) until a task manager
-- renews them. Existing tasks are recurring.
alter table task add column one_off boolean default false not null;
alter table task add column spent boolean default false not null;
