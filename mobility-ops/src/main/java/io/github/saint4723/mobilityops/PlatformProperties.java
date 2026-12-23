package io.github.saint4723.mobilityops;

import java.time.LocalDateTime;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("mobility")
public record PlatformProperties(String repo, @DefaultValue Db db, @DefaultValue Sim sim) {
    public record Db(@DefaultValue("embedded") String mode, String dir) {}

    /** loop=false면 시계가 저절로 가지 않는다 (시험용). */
    public record Sim(@DefaultValue("2027-03-02T06:00") LocalDateTime start, @DefaultValue("30") double speed,
                      @DefaultValue("0.6") double cruiseFactor, @DefaultValue("0.5") double batteryPctPerKm,
                      @DefaultValue("20") double chargePctPerHour, @DefaultValue("true") boolean loop) {}
}
