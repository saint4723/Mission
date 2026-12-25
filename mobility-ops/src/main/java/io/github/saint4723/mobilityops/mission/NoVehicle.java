package io.github.saint4723.mobilityops.mission;

/** 지금 보낼 차량이 없어 받지 않는 요청. 고객이 원하면 차량이 날 때까지 기다릴 수 있다. */
public class NoVehicle extends IllegalArgumentException {
    public NoVehicle(String message) {
        super(message);
    }
}
