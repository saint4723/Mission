package io.github.saint4723.mobilityops;

import java.time.InstantSource;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
public class MobilityOpsApplication {
    /** 서비스 관제의 시계. 시뮬레이션 화면은 자기 것을 따로 둔다(TrialDatabase) */
    @Bean
    TimeMode timeMode(PlatformProperties props) {
        return props.clock() == PlatformProperties.Clock.REAL ? new TimeMode(true, InstantSource.system()) : TimeMode.VIRTUAL;
    }

    public static void main(String[] args) {
        SpringApplication.run(MobilityOpsApplication.class, args);
    }
}
