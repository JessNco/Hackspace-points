-- Stream A2: members (everyone who has logged in or used the API). Preferences are a small JSON object.
create table app_member (
    sub          varchar(255)  not null,
    display_name varchar(255)  not null,
    first_seen   timestamp(6) with time zone not null,
    last_seen    timestamp(6) with time zone not null,
    preferences  varchar(4000) default '{}' not null,
    primary key (sub)
);

-- Everyone who already claimed something is a known member.
insert into app_member (sub, display_name, first_seen, last_seen, preferences)
select user_sub, max(user_name), min(done_at), max(done_at), '{}' from completion group by user_sub;
