package io.github.saint4723.mobilityops.store;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.charset.Charset;
import java.nio.file.Files;
import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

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
}
