package io.github.saint4723.mobilityops;

import java.time.InstantSource;

/**
 * 이 운행의 시계가 가는 방식. 서비스 관제는 실제 시각을 따르고, 시뮬레이션 화면(trial 모듈)은 배속을 바꾸는 가상 시각으로 돈다.
 *
 * @param source 실제 시각을 알려 주는 것
 */
public record TimeMode(boolean real, InstantSource source) {
    public static final TimeMode VIRTUAL = new TimeMode(false, InstantSource.system());
}
