package io.github.saint4723.mobilityops.store;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import javax.sql.DataSource;

import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import io.github.saint4723.mobilityops.PlatformProperties;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;

/** 내장 PostgreSQL. 데이터는 사용자 폴더에 남아 서버를 껐다 켜도 이어진다. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "mobility.db.mode", havingValue = "embedded", matchIfMissing = true)
class EmbeddedDatabase {
    private FileChannel lock;

    @Bean(destroyMethod = "close")
    EmbeddedPostgres embeddedPostgres(PlatformProperties props) throws IOException {
        String dir = props.db().dir();
        Path data = dir == null || dir.isBlank() ? Path.of(System.getProperty("user.home"), ".mobility-ops", "pgdata") : Path.of(dir);
        data = data.toAbsolutePath().normalize();
        Files.createDirectories(data.getParent());
        lockFolder(data);
        stopLeftover(data);
        LoggerFactory.getLogger(EmbeddedDatabase.class).info("내장 PostgreSQL을 시작합니다. 데이터 폴더: {}", data);
        return EmbeddedPostgres.builder()
                .setDataDirectory(data)
                .setCleanDataDirectory(false)
                .setLocaleConfig("locale", "C") // 한국어 Windows의 기본 로캘(949)은 UTF-8 DB와 맞지 않는다
                .setLocaleConfig("encoding", "UTF8")
                .start();
    }

    /** 같은 데이터 폴더로 서버를 두 번 띄우지 못하게 한다. 서버가 강제로 꺼져도 운영체제가 잠금을 푼다. */
    private void lockFolder(Path data) throws IOException {
        lock = FileChannel.open(data.resolveSibling(data.getFileName() + ".lock"), StandardOpenOption.CREATE, StandardOpenOption.WRITE);
        FileLock l;
        try {
            l = lock.tryLock();
        } catch (OverlappingFileLockException e) {
            l = null;
        }
        if (l == null) throw new IllegalStateException("플랫폼 서버가 이미 실행 중입니다. 먼저 켠 서버를 끄고 다시 실행하세요. (데이터 폴더: " + data + ")");
    }

    /** Eclipse의 정지 단추처럼 서버만 강제로 꺼지면 내장 PostgreSQL이 남아 다음 실행을 막는다. 남은 것을 끈다. */
    private static void stopLeftover(Path data) throws IOException {
        Path pidFile = data.resolve("postmaster.pid");
        if (!Files.exists(pidFile)) return;
        long pid = Long.parseLong(Files.readAllLines(pidFile).getFirst().trim());
        ProcessHandle old = ProcessHandle.of(pid).filter(ProcessHandle::isAlive).orElse(null);
        // 번호가 다른 프로그램에 다시 쓰였을 수 있으므로 postgres인지 확인한다
        if (old != null && old.info().command().map(c -> Path.of(c).getFileName().toString().startsWith("postgres")).orElse(false)) {
            LoggerFactory.getLogger(EmbeddedDatabase.class).info("지난번에 남은 내장 PostgreSQL(pid {})을 끕니다", pid);
            List<ProcessHandle> all = Stream.concat(old.descendants(), Stream.of(old)).toList();
            old.destroyForcibly();
            for (ProcessHandle p : all) {
                try {
                    p.onExit().get(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (ExecutionException | TimeoutException e) {
                    p.destroyForcibly();
                }
            }
        }
        Files.deleteIfExists(pidFile);
    }

    @Bean
    DataSource dataSource(EmbeddedPostgres pg) {
        return pg.getPostgresDatabase();
    }
}
