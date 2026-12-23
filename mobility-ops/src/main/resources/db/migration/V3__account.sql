-- 로그인 계정. password는 bcrypt로 바꾼 값이다
create table account (
    username    text primary key,
    password    text not null,
    role        text not null check (role in ('VIEWER', 'OPERATOR', 'ADMIN')),
    created_at  timestamptz not null default now()
);

-- 사람이 한 일이면 그 사람의 계정. 플랫폼이 스스로 한 일이면 비어 있다
alter table event add column actor text;
alter table alert_ack add column actor text;
