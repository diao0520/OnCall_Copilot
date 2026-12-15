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

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.flyway.FlywayConnectionDetails;
import org.springframework.boot.autoconfigure.flyway.FlywayDataSource;
import org.springframework.boot.autoconfigure.flyway.FlywayProperties;
import org.springframework.boot.autoconfigure.jdbc.DataSourceProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.context.properties.bind.Bindable;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.core.env.Environment;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.lookup.AbstractRoutingDataSource;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "oncall.datasource.worker.enabled", havingValue = "true")
@EnableConfigurationProperties({DataSourceProperties.class, DataSourcePoolProperties.class})
public class WorkerDataSourceConfiguration {
  private static final String WEB = "oncallWebDataSource";
  private static final String WORKER = "oncallWorkerDataSource";

  @Bean(name = WEB, destroyMethod = "close")
  HikariDataSource webDataSource(
      DataSourceProperties connection, Environment environment, DataSourcePoolProperties pool) {
    return pool(
        connection,
        environment,
        "oncall-web",
        pool.web().maximumPoolSize(),
        pool.web().minimumIdle());
  }

  @Bean(name = WORKER, destroyMethod = "close")
  HikariDataSource workerDataSource(
      DataSourceProperties connection, Environment environment, DataSourcePoolProperties pool) {
    return pool(
        connection,
        environment,
        "oncall-worker",
        pool.worker().maximumPoolSize(),
        pool.worker().minimumIdle());
  }

  @Bean(defaultCandidate = false, destroyMethod = "")
  @FlywayDataSource
  @ConditionalOnProperty(name = "spring.flyway.enabled", matchIfMissing = true)
  DataSource oncallFlywayDataSource(
      @Qualifier(WEB) HikariDataSource web,
      FlywayConnectionDetails migration,
      FlywayProperties flyway) {
    String url = migration.getJdbcUrl();
    String username = migration.getUsername();
    String password = migration.getPassword();
    if (url == null && username == null && password == null && flyway.getInitSqls().isEmpty())
      return web;

    var dedicated =
        new DriverManagerDataSource(
            url == null ? web.getJdbcUrl() : url,
            username == null ? web.getUsername() : username,
            password == null ? web.getPassword() : password);
    String driver = migration.getDriverClassName();
    if (driver != null && !driver.isBlank()) dedicated.setDriverClassName(driver);
    return dedicated;
  }

  @Bean
  @Primary
  AbstractRoutingDataSource dataSource(
      @Qualifier(WEB) HikariDataSource web, @Qualifier(WORKER) HikariDataSource worker) {
    var routing =
        new AbstractRoutingDataSource() {
          @Override
          protected Object determineCurrentLookupKey() {
            return WorkerConnectionScope.isWorker() ? WORKER : WEB;
          }
        };
    routing.setTargetDataSources(Map.of(WEB, web, WORKER, worker));
    routing.setDefaultTargetDataSource(web);
    routing.setLenientFallback(false);
    return routing;
  }

  private HikariDataSource pool(
      DataSourceProperties connection,
      Environment environment,
      String name,
      int maximum,
      int minimum) {
    if (maximum < 1 || minimum < 0 || minimum > maximum)
      throw new IllegalArgumentException("Invalid connection limits for " + name);
    var settings = new HikariConfig();
    settings.setJdbcUrl(connection.determineUrl());
    settings.setUsername(connection.determineUsername());
    settings.setPassword(connection.determinePassword());
    // Bind configuration only. Binding a DataSource can discover runtime getters and start its
    // pool.
    Binder.get(environment).bind("spring.datasource.hikari", Bindable.ofInstance(settings));
    if (settings.getDriverClassName() == null && settings.getDataSourceClassName() == null)
      settings.setDriverClassName(connection.determineDriverClassName());
    settings.setPoolName(name);
    settings.setMaximumPoolSize(maximum);
    settings.setMinimumIdle(minimum);
    settings.setConnectionTimeout(
        environment.getProperty("spring.datasource.hikari.connection-timeout", Long.class, 3000L));
    var pool = new HikariDataSource();
    settings.copyStateTo(pool);
    return pool;
  }
}
