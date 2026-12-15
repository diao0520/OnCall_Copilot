/*
 * Copyright 2026 mumu
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package io.oncall.alert.platform;

import static org.assertj.core.api.Assertions.assertThat;

import com.zaxxer.hikari.HikariDataSource;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.autoconfigure.flyway.FlywayAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.DataSourceAutoConfiguration;
import org.springframework.boot.autoconfigure.jdbc.JdbcTemplateAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;

class FlywayDataSourceIsolationTest {
  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void explicitFlywayConnectionOptionsRemainSeparateFromApplicationPools(boolean split) {
    String app = "jdbc:h2:mem:web-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
    String migration = "jdbc:h2:mem:flyway-" + UUID.randomUUID() + ";MODE=MySQL;DB_CLOSE_DELAY=-1";
    new ApplicationContextRunner()
        .withConfiguration(
            AutoConfigurations.of(
                DataSourceAutoConfiguration.class,
                JdbcTemplateAutoConfiguration.class,
                FlywayAutoConfiguration.class))
        .withUserConfiguration(WorkerDataSourceConfiguration.class)
        .withPropertyValues(
            "oncall.datasource.worker.enabled=" + split,
            "spring.datasource.url=" + app,
            "spring.datasource.hikari.connection-init-sql=SET @app_marker = 17",
            "spring.flyway.url=" + migration,
            "spring.flyway.user=flyway_user",
            "spring.flyway.password=flyway-test",
            "spring.flyway.init-sqls[0]=SET @migration_marker = 75",
            "spring.flyway.locations=classpath:db/migration/common")
        .run(
            context -> {
              assertThat(context).hasNotFailed();
              var flyway = context.getBean(Flyway.class);
              var application = context.getBean(JdbcTemplate.class);
              var migrationDatabase = new JdbcTemplate(flyway.getConfiguration().getDataSource());
              assertThat(migrationDatabase.queryForObject("SELECT CURRENT_USER", String.class))
                  .isEqualTo("FLYWAY_USER");
              assertThat(
                      migrationDatabase.queryForObject(
                          "SELECT COUNT(*) FROM incident", Integer.class))
                  .isZero();
              assertThat(application.queryForObject("SELECT @app_marker", Integer.class))
                  .isEqualTo(17);
              assertThat(application.queryForObject("SELECT @migration_marker", Integer.class))
                  .isNull();
              assertThat(
                      application.queryForObject(
                          "SELECT COUNT(*) FROM information_schema.tables WHERE lower(table_name)='incident'",
                          Integer.class))
                  .isZero();
              if (split) {
                assertThat(
                        context
                            .getBean("oncallWorkerDataSource", HikariDataSource.class)
                            .getConnectionInitSql())
                    .isEqualTo("SET @app_marker = 17");
              }
            });
  }
}
