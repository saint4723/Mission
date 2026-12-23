-- 임무: 진행 중인 상태 전체를 data(JSON)에 담는다. 시작할 때의 설정이 함께 들어 있어 설정이 바뀌어도 끝까지 그대로 간다.
create table mission (
    id          text primary key,
    run         int  not null,
    service_id  text not null,
    state       text not null,
    start_at    timestamptz not null,
    data        jsonb not null,
    updated_at  timestamptz not null default now(),
    unique (run, service_id, start_at)
);
create index mission_run_state on mission (run, state);

-- 이벤트: 추가만 한다. 고치거나 지울 수 없다.
create table event (
    seq         bigint primary key,
    run         int  not null,
    at          timestamptz not null,          -- 플랫폼 시계의 시각
    recorded_at timestamptz not null default now(),
    type        text not null,
    level       text not null,                 -- INFO, WARN, ALERT(운영자 확인 필요)
    mission_id  text,
    task_id     text,
    agent_id    text,
    message     text not null
);
create index event_mission on event (mission_id, seq);

create function event_append_only() returns trigger language plpgsql as $$
begin
    raise exception 'event 테이블은 추가만 할 수 있습니다';
end $$;
create trigger event_append_only before update or delete on event
    for each row execute function event_append_only();

-- 운영자가 확인한 경고
create table alert_ack (
    event_seq   bigint primary key references event (seq),
    acked_at    timestamptz not null default now()
);

-- 차량의 마지막 상태
create table vehicle_state (
    agent_id    text primary key,
    data        jsonb not null
);

-- 플랫폼 시계 (한 줄)
create table platform_clock (
    id          int primary key check (id = 1),
    run         int not null,
    now_at      timestamptz not null,
    speed       double precision not null,
    paused      boolean not null
);
