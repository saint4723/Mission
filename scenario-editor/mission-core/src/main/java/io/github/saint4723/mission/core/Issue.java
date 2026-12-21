package io.github.saint4723.mission.core;

/** 검증에서 찾은 문제 하나. path는 문서 안 위치(예: params/tripCount), 없으면 빈 문자열. */
public record Issue(String path, String message) {
    @Override
    public String toString() {
        return path.isEmpty() ? message : path + ": " + message;
    }
}
