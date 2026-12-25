package io.github.saint4723.mobilityops.store;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import io.zonky.test.db.postgres.embedded.DefaultPostgresBinaryResolver;
import io.zonky.test.db.postgres.embedded.EmbeddedPostgres;
import io.zonky.test.db.postgres.embedded.PgBinaryResolver;

class EmbeddedDatabaseTest {
    @TempDir Path data;

    /** 한국어 Windows의 PostgreSQL은 데이터 폴더 경로를 CP949로 적는다 */
    @Test
    void readsTheLeftoverFileWithAKoreanPath() throws Exception {
        Path pid = data.resolve("postmaster.pid");
        Files.write(pid, "999999999\nC:/Users/홍길동/.mobility-ops/pgdata\n1798015990\n54321\n".getBytes(Charset.forName("MS949")));
        EmbeddedDatabase.stopLeftover(data);
        assertFalse(Files.exists(pid));
    }

    /** 컴퓨터가 갑자기 꺼지면 빈 파일이 남을 수 있다 */
    @Test
    void ignoresABrokenLeftoverFile() throws Exception {
        Path pid = data.resolve("postmaster.pid");
        Files.writeString(pid, "");
        EmbeddedDatabase.stopLeftover(data);
        assertFalse(Files.exists(pid));
    }

    /** 화면을 볼 때마다 새로 연결하면 많은 사람이 볼 때 모두가 느려진다 */
    @Test
    void reusesConnections() throws Exception {
        assumeFalse("root".equals(System.getProperty("user.name")), "PostgreSQL은 root로 켜지지 않는다");
        try (EmbeddedPostgres pg = start(data.resolve("pgdata")); var pool = new EmbeddedDatabase().dataSource(pg)) {
            pool.setMaximumPoolSize(1);
            assertEquals(backend(pool), backend(pool));
        }
    }

    private static int backend(javax.sql.DataSource db) throws Exception {
        try (var c = db.getConnection(); var r = c.createStatement().executeQuery("select pg_backend_pid()")) {
            r.next();
            return r.getInt(1);
        }
    }

    /**
     * 영어가 아닌 사용자 폴더에서 처음 켜고, 서버만 강제로 꺼진 뒤 다시 켠다.
     * 자동 검사를 돌리는 Windows는 한글을 PostgreSQL에 넘기지 못하므로, 똑같이 UTF-8이 아닌 한 바이트로 넘어가는 é를 쓴다.
     */
    @Test
    void startsAndRestartsUnderANonEnglishUserFolder() throws Exception {
        assumeFalse("root".equals(System.getProperty("user.name")), "PostgreSQL은 root로 켜지지 않는다");
        Path home = Files.createDirectories(data.resolve("é")), pg = home.resolve("pgdata");
        String tmp = System.setProperty("java.io.tmpdir", home.toString());
        try {
            // 정지 단추를 누른 것처럼 끄지 않고 둔다
            EmbeddedPostgres first = start(pg);
            try (var c = first.getPostgresDatabase().getConnection(); var s = c.createStatement()) {
                s.execute("set synchronous_commit = on"); // 쓰자마자 끄므로 곧바로 디스크에 남긴다
                s.execute("create table kept (name text)");
                s.execute("insert into kept values ('홍길동')");
            }
            EmbeddedDatabase.stopLeftover(pg);
            first.close(); // 이미 꺼졌지만, 서버가 꺼질 때 운영체제가 풀어 줄 폴더 잠금을 대신 푼다
            try (EmbeddedPostgres again = start(pg); var c = again.getPostgresDatabase().getConnection(); var r = c.createStatement().executeQuery("select name, current_setting('fsync') from kept")) {
                assertTrue(r.next());
                assertEquals("홍길동", r.getString(1));
                assertEquals("on", r.getString(2));
            }
        } finally {
            System.setProperty("java.io.tmpdir", tmp);
        }
    }

    private static EmbeddedPostgres start(Path data) throws Exception {
        // 실행 파일을 푼 곳은 resolver마다 기억되므로, 다른 시험이 풀어 둔 것을 쓰지 않게 새로 만든다
        PgBinaryResolver fresh = new PgBinaryResolver() {
            @Override
            public InputStream getPgBinary(String system, String machine) throws IOException {
                return DefaultPostgresBinaryResolver.INSTANCE.getPgBinary(system, machine);
            }
        };
        return EmbeddedDatabase.builder(data).setPgBinaryResolver(fresh).setRegisterShutdownHook(false).start();
    }
}
