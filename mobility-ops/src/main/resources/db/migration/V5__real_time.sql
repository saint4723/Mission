-- 실제 시각으로 관제한 기록인지. false면 가상 시각으로 돌리던 것이라 서버를 켤 때 이어 가지 않는다.
alter table platform_clock add column real_time boolean not null default false;
-- 실제 시각 관제에서 시작한 서비스. 서버를 다시 켜면 모두 멈춰 두고, 무엇을 멈췄는지 알릴 때 쓴다.
alter table platform_clock add column started text[] not null default '{}';
