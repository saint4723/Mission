package io.github.saint4723.mobilityops.store;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Stream;

import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;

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
        return builder(data).start();
    }

    static EmbeddedPostgres.Builder builder(Path data) {
        return EmbeddedPostgres.builder()
                .setDataDirectory(data)
                .setOverrideWorkingDirectory(programs().toFile())
                .setCleanDataDirectory(false)
                .setLocaleConfig("locale", "C") // 한국어 Windows의 기본 로캘(949)은 UTF-8 DB와 맞지 않는다
                .setLocaleConfig("encoding", "UTF8")
                .setServerConfig("fsync", "on") // 라이브러리는 시험용이라 끄고 띄운다. 끄면 정전 때 데이터가 깨질 수 있다
                .setPGStartupWait(Duration.ofSeconds(60)); // 강제로 꺼진 뒤에는 복구하느라 오래 걸릴 수 있다
    }

    /**
     * PostgreSQL 실행 파일을 푸는 곳. 보통은 임시 폴더다. Windows에서는 이 경로에 한글이 있으면 데이터베이스를 처음 만들 때
     * 경로가 UTF-8이 아니라며 실패하므로, 임시 폴더가 한글 이름의 사용자 폴더 안이면 공용 폴더에 푼다. 데이터 폴더의 한글은 괜찮다.
     */
    private static Path programs() {
        Path temp = Path.of(System.getProperty("java.io.tmpdir"), "embedded-pg").toAbsolutePath();
        String shared = System.getenv("ProgramData");
        boolean windows = System.getProperty("os.name").startsWith("Windows");
        if (!windows || shared == null || temp.toString().chars().allMatch(c -> c < 128)) return temp;
        return Path.of(shared, "mobility-ops", "embedded-pg");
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
    static void stopLeftover(Path data) throws IOException {
        Path pidFile = data.resolve("postmaster.pid");
        if (!Files.exists(pidFile)) return;
        // 둘째 줄의 폴더 경로는 한국어 Windows에서 UTF-8이 아니므로, 어떤 바이트든 읽히는 문자 집합으로 읽고 첫 줄만 쓴다
        String first = new String(Files.readAllBytes(pidFile), StandardCharsets.ISO_8859_1).lines().findFirst().orElse("").trim();
        long pid = first.matches("\\d{1,10}") ? Long.parseLong(first) : -1;
        ProcessHandle old = (pid < 0 ? Optional.<ProcessHandle>empty() : ProcessHandle.of(pid)).filter(ProcessHandle::isAlive).orElse(null);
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

    /** 연결을 열어 두고 돌려 쓴다. 라이브러리가 주는 것은 부를 때마다 새로 연결해, 화면을 보는 사람이 많으면 그 시간만큼 모두가 기다린다. */
    @Bean(destroyMethod = "close")
    HikariDataSource dataSource(EmbeddedPostgres pg) {
        HikariConfig c = new HikariConfig();
        c.setPoolName("embedded");
        c.setDataSource(pg.getPostgresDatabase());
        return new HikariDataSource(c);
    }
}
