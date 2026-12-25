-- 노선 좌석 예약. 한 건에 운행편이 여럿 들어갈 수 있다(왕복, 정기). last_at은 그 가운데 마지막 운행편의 하차 시각이다.
create table reservation (
    run         int  not null,
    no          int  not null,
    last_at     timestamptz not null,
    data        jsonb not null,
    primary key (run, no)
);
create index reservation_last on reservation (run, last_at);
