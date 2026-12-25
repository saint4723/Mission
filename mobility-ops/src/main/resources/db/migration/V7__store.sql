-- 가맹점 화면의 주소에 넣는 열쇠. 가맹점마다 하나이고 실행을 새로 시작해도 그대로 둔다.
create table store_key (
    service_id  text not null,
    store_id    text not null,
    token       text not null unique,
    primary key (service_id, store_id)
);
