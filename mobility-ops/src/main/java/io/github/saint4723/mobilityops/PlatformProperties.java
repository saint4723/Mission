package io.github.saint4723.mobilityops;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("mobility")
public record PlatformProperties(String repo, @DefaultValue Db db, @DefaultValue Sim sim, @DefaultValue Alert alert, @DefaultValue Security security, @DefaultValue Request request, @DefaultValue Editor editor,
                                 @DefaultValue("REAL") Clock clock, @DefaultValue("none") List<String> virtualVehicles, @DefaultValue Waiting waiting) {
    /** 접점에서 정한 시간이 다 됐을 때, 가고 있다고 답한 사람을 몇 분씩 몇 번까지 더 기다릴지 */
    public record Waiting(@DefaultValue("5") int extendMin, @DefaultValue("1") int extendTimes) {}

    /** 서비스 관제의 시계. VIRTUAL은 시험할 때만 쓴다 */
    public enum Clock { REAL, VIRTUAL }

    /** 서비스 관제에서 실차 대신 가상 차량으로 움직일 차량인지. virtualVehicles는 all, none, 또는 차량 id들 */
    public boolean virtual(String agentId) {
        return virtualVehicles.contains("all") || virtualVehicles.contains(agentId);
    }

    /** url: 이 컴퓨터에서 도는 서비스 에디터의 주소 */
    public record Editor(@DefaultValue("http://localhost:8765") String url) {}

    /** open: 고객 요청 화면에서 로그인 없이 요청을 받을지. false면 운영자로 로그인해야 한다. maxOpen: 끝나지 않은 요청(예약 포함)이 이만큼 있으면 새로 받지 않는다 */
    public record Request(@DefaultValue("true") boolean open, @DefaultValue("500") int maxOpen) {}

    /** allowHttp: 다른 컴퓨터에서 암호화하지 않은 http로 들어오는 것도 받을지 */
    public record Security(@DefaultValue("false") boolean allowHttp) {}

    /** webhook: 운영자 알림을 보낼 메신저 웹훅 주소. 비우면 보내지 않는다. gap: 잇따른 알림을 한 글로 묶는 시간 */
    public record Alert(String webhook, @DefaultValue("5s") Duration gap) {}

    public record Db(@DefaultValue("embedded") String mode, String dir) {}

    /** loop=false면 시계가 저절로 가지 않는다 (시험용). */
    public record Sim(@DefaultValue("2027-03-02T06:00") LocalDateTime start, @DefaultValue("30") double speed,
                      @DefaultValue("0.6") double cruiseFactor, @DefaultValue("0.5") double batteryPctPerKm,
                      @DefaultValue("20") double chargePctPerHour, @DefaultValue("true") boolean loop) {}
}
