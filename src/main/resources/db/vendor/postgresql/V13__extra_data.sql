-- Stream A5: optional extra fields per task (JSON list of definitions), filled in at claim time and stored as a
-- JSON object on the claimer's completion row. due_override_at: next due time set by a "drives due" date field.
alter table task add column extra_fields varchar(4000) default '[]' not null;
alter table task add column due_override_at timestamp(6) with time zone;
alter table completion add column data varchar(4000) default '{}' not null;
