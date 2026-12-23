-- 배송 요청은 한 서비스에 같은 시각에 여러 건이 들어올 수 있다. 노선 임무가 겹치지 않는 것은 id(실행 번호, 서비스, 첫 출발 시각)가 보장한다.
alter table mission drop constraint mission_run_service_id_start_at_key;
