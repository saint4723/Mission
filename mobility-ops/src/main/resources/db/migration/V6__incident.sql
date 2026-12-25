-- 차량 한 대에 생긴 장애나 이상 상황 한 건. 관제가 개입한 과정을 data에 담는다.
create table incident (
    run         int not null,
    no          int not null,
    closed      boolean not null,
    data        jsonb not null,
    primary key (run, no)
);
