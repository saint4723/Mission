-- 이동형 인프라 한 대에 생긴 장애 한 건. 처리한 과정을 data에 담는다.
create table infra_fault (
    run         int not null,
    no          int not null,
    closed      boolean not null,
    data        jsonb not null,
    primary key (run, no)
);
