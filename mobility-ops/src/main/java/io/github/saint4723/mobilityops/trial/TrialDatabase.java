package io.github.saint4723.mobilityops.trial;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.SQLException;

import javax.sql.DataSource;

import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DelegatingDataSource;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.support.TransactionTemplate;

import io.github.saint4723.mobilityops.TimeMode;

/** TrialWorld의 DB 연결과 시계. @Configuration을 붙이면 관제의 운행도 찾아 쓰게 되므로 붙이지 않는다. */
@EnableScheduling
class TrialDatabase {
    /** 관제의 timeMode를 가리도록 이름을 같게 둔다 */
    @Bean
    TimeMode timeMode() {
        return TimeMode.VIRTUAL;
    }

    @Bean
    JdbcTemplate jdbcTemplate(DataSource db) {
        return new JdbcTemplate(trial(db));
    }

    @Bean
    TransactionTemplate transactionTemplate(JdbcTemplate jdbcTemplate) {
        return new TransactionTemplate(new DataSourceTransactionManager(jdbcTemplate.getDataSource()));
    }

    /** 이 DB의 trial 스키마만 쓰는 연결. 관제와 같은 연결 풀에서 빌리므로 돌려줄 때 스키마를 되돌린다. 풀은 스스로 되돌려 주지 않는다. */
    private static DataSource trial(DataSource db) {
        return new DelegatingDataSource(db) {
            @Override
            public Connection getConnection() throws SQLException {
                Connection c = super.getConnection();
                String before = c.getSchema();
                c.setSchema(TrialWorld.SCHEMA);
                return (Connection) Proxy.newProxyInstance(TrialDatabase.class.getClassLoader(), new Class<?>[] {Connection.class}, (self, method, args) -> {
                    try {
                        if (method.getName().equals("close") && !c.isClosed()) {
                            try {
                                c.setSchema(before);
                            } catch (SQLException e) {
                                c.abort(Runnable::run); // 되돌리지 못한 연결을 관제가 다시 쓰면 안 된다
                            }
                        }
                        return method.invoke(c, args);
                    } catch (InvocationTargetException e) {
                        throw e.getCause();
                    }
                });
            }
        };
    }
}
