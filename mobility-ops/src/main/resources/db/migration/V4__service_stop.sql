-- 운영자가 중지한 서비스. 서버를 다시 켜도 중지한 채로 있고, 새 시뮬레이션을 시작하면(run이 바뀌면) 모두 운행한다.
create table service_stop (
    run         int not null,
    service_id  text not null,
    stopped_at  timestamptz not null,          -- 플랫폼 시계의 시각
    primary key (run, service_id)
);
