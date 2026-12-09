-- Stream A4: joint claims. One completion row per participant, sharing claim_group_id; claimer_sub is who
-- pressed the button (equal to user_sub for the claimer's own row). Existing rows were all solo claims.
alter table completion add column claim_group_id varchar(36);
alter table completion add column claimer_sub varchar(255) default '' not null;
update completion set claimer_sub = user_sub;
create index completion_claim_group on completion (claim_group_id);
