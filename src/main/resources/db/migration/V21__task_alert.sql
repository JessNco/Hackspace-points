-- Stream C: per-task state of the time-based events (claimable / due / maxed). One row per task.
-- cycle_start = the task's last_done_at the level refers to; a claim starts a new cycle.
-- Instances claim each transition with a compare-and-set UPDATE, so exactly one of them emits the event.
create table task_alert (
    task_id     bigint  not null,
    cycle_start timestamp(6) with time zone not null,
    level       integer not null,
    primary key (task_id),
    constraint task_alert_task_fk foreign key (task_id) references task (id)
);
