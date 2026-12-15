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
package io.oncall.alert;

import io.oncall.alert.policy.NotificationPolicy;
import io.oncall.alert.policy.NotificationStatus;
import io.oncall.alert.incident.IncidentAggregator;
import io.oncall.alert.incident.IncidentRepository;
import io.oncall.alert.incident.IncidentTransitions;
import io.oncall.alert.incident.OwnerRouting;
import static org.assertj.core.api.Assertions.assertThat;

import com.sun.source.tree.BinaryTree;
import com.sun.source.tree.ExpressionTree;
import com.sun.source.tree.LiteralTree;
import com.sun.source.tree.MethodTree;
import com.sun.source.tree.ParameterizedTypeTree;
import com.sun.source.tree.ParenthesizedTree;
import com.sun.source.tree.Tree;
import com.sun.source.util.JavacTask;
import com.sun.source.util.TreeScanner;
import io.oncall.alert.diagnosis.DiagnosisGraphStatus;
import io.oncall.alert.diagnosis.DiagnosisStatus;
import io.oncall.alert.incident.IncidentStatus;
import io.oncall.alert.knowledge.DocumentStatus;
import io.oncall.alert.knowledge.IngestionTaskStatus;
import io.oncall.alert.knowledge.KnowledgeReviewStatus;
import io.oncall.alert.knowledge.vector.VectorIndexStatus;
import io.oncall.alert.messaging.OutboxStatus;
import io.oncall.alert.platform.AlertEventStatus;
import io.oncall.alert.postmortem.PostmortemIndexStatus;
import io.oncall.alert.postmortem.PostmortemStatus;
import io.oncall.alert.recovery.RecoveryCheckStatus;
import io.oncall.alert.tickets.ApprovalStatus;
import io.oncall.alert.tickets.WorkOrderStatus;
import io.oncall.alert.tools.ToolCallStatus;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import javax.tools.ToolProvider;
import org.junit.jupiter.api.Test;

class SqlOwnershipTest {
  private static final Path SRC = Path.of("src/main/java/io/oncall/alert");
  private static final Path MIGRATIONS = Path.of("src/main/resources/db/migration");
  private static final String TABLE = "\\x60?([a-z][a-z0-9_]*)\\x60?";
  private static final Pattern DDL =
      Pattern.compile("(?im)^\\s*CREATE\\s+TABLE\\s+(?:IF\\s+NOT\\s+EXISTS\\s+)?" + TABLE);
  private static final Pattern WRITE_START =
      Pattern.compile("(?i)^(INSERT|UPDATE|DELETE|REPLACE|MERGE|TRUNCATE)\\b(?=\\s|$)");
  private static final Pattern WRITE_TARGET =
      Pattern.compile(
          "(?i)^(?:(?:INSERT\\s+(?:IGNORE\\s+)?|REPLACE\\s+|MERGE\\s+)INTO|"
              + "UPDATE(?:\\s+IGNORE)?|DELETE\\s+FROM|TRUNCATE(?:\\s+TABLE)?)\\s+"
              + TABLE
              + "(?=\\s|\\(|;|$)");
  private static final Pattern LEADING_COMMENTS =
      Pattern.compile("(?s)\\A(?:\\s|--[^\\r\\n]*|/\\*.*?\\*/)*");
  private static final Pattern CTE_WRITE =
      Pattern.compile(
          "(?is)^WITH\\b.*\\b(?:UPDATE\\s+[a-z\\x60]|INSERT\\s+INTO|DELETE\\s+FROM|REPLACE\\s+INTO|MERGE\\s+INTO)");

  private static final Pattern DIALECT_SQL =
      Pattern.compile(
          "(?i)\\b(?:TIMESTAMPDIFF\\s*\\(|CURRENT_TIMESTAMP\\b|LIMIT\\s+\\?\\s+OFFSET\\s+\\?|CONNECTION_ID\\s*\\("
              + "|FOR\\s+SHARE\\b|SKIP\\s+LOCKED\\b|ON\\s+DUPLICATE\\s+KEY\\b"
              + "|FORCE\\s+INDEX\\b|innodb_lock_wait_timeout\\b)");
  private static final Pattern DYNAMIC_RELATION =
      Pattern.compile("(?i)\\b(?:FROM|JOIN|INTO|UPDATE)\\s+__dynamic_sql__");

  private static final Map<String, Pattern> STATE_WRITE_LITERALS =
      Map.ofEntries(
          Map.entry("diagnosis_session", stateLiteral(DiagnosisStatus.values())),
          Map.entry(
              "diagnosis_graph_checkpoint", stateLiteral(DiagnosisGraphStatus.Checkpoint.values())),
          Map.entry("diagnosis_graph_step", stateLiteral(DiagnosisGraphStatus.StepState.values())),
          Map.entry("tool_call", stateLiteral(ToolCallStatus.values())),
          Map.entry("recovery_check", stateLiteral(RecoveryCheckStatus.values())),
          Map.entry("incident", stateLiteral(IncidentStatus.values())),
          Map.entry("alert_event", stateLiteral(AlertEventStatus.values())),
          Map.entry("alert_signal", stateLiteral(AlertEventStatus.values())),
          Map.entry("notification_task", stateLiteral(NotificationStatus.values())),
          Map.entry("outbox_event", stateLiteral(OutboxStatus.values())),
          Map.entry("ticket_outbox", stateLiteral(OutboxStatus.values())),
          Map.entry("approval_request", stateLiteral(ApprovalStatus.values())),
          Map.entry("work_order", stateLiteral(WorkOrderStatus.values())),
          Map.entry(
              "kb_document_version",
              stateLiteral(DocumentStatus.values(), KnowledgeReviewStatus.values())),
          Map.entry("kb_ingestion_task", stateLiteral(IngestionTaskStatus.values())),
          Map.entry("kb_vector_index", stateLiteral(VectorIndexStatus.values())),
          Map.entry("postmortem", stateLiteral(PostmortemStatus.values())),
          Map.entry(
              "postmortem_revision",
              stateLiteral(PostmortemStatus.values(), PostmortemIndexStatus.values())));

  private static Pattern stateLiteral(Enum<?>[]... groups) {
    var values = Arrays.stream(groups).flatMap(Arrays::stream).map(Enum::name).distinct().toList();
    return Pattern.compile("'(?:" + String.join("|", values) + ")'");
  }

  private static final Set<String> TYPED_STATE_CLASSES =
      Set.of(
          "IncidentRepository",
          "IncidentTransitions",
          "OwnerRouting",
          "IncidentAggregator",
          "recovery.RecoveryService",
          "recovery.RecoveryWorker",
          "recovery.RecoveryClosureService",
          "recovery.RecoveryOverrideService",
          "diagnosis.DiagnosisEventStream",
          "messaging.AlertOutbox",
          "tickets.TicketOutbox",
          "notification.NotificationTasks",
          "notification.NotificationPolicy");
  private static final Set<String> STATE_LITERALS =
      Set.of(
          "OPEN",
          "ACKNOWLEDGED",
          "INVESTIGATING",
          "MITIGATED",
          "RESOLVED",
          "CLOSED",
          "FIRING",
          "QUEUED",
          "RETRIEVING",
          "GENERATING",
          "RUNNING",
          "COMPLETED",
          "FAILED",
          "PARTIAL",
          "CANCELLED",
          "CREATED",
          "ASSIGNED",
          "IN_PROGRESS",
          "WAITING_VERIFY",
          "PENDING",
          "APPROVED",
          "REJECTED",
          "EXPIRED",
          "NEW",
          "PUBLISHING",
          "PUBLISHED",
          "DLQ",
          "CLAIMED",
          "SENT",
          "DELIVERY_UNCERTAIN",
          "SUPPRESSED");

  @Test
  void assignsEveryMigratedTableAndFreezesExistingCrossModuleWrites() throws IOException {
    var owners = ArchitectureBaseline.mapping("table-ownership.txt");
    var migrated = new HashSet<String>();
    try (var files = Files.walk(MIGRATIONS)) {
      for (Path file : files.filter(p -> p.toString().endsWith(".sql")).toList()) {
        DDL.matcher(Files.readString(file))
            .results()
            .forEach(match -> migrated.add(match.group(1).toLowerCase(Locale.ROOT)));
      }
    }
    assertThat(migrated)
        .as("Table ownership must match Flyway declarations")
        .containsExactlyInAnyOrderElementsOf(owners.keySet());

    var violations = new ArrayList<String>();
    var compiler = ToolProvider.getSystemJavaCompiler();
    try (var files = Files.walk(SRC);
        var manager = compiler.getStandardFileManager(null, Locale.ROOT, StandardCharsets.UTF_8)) {
      var javaSources = files.filter(path -> path.toString().endsWith(".java")).toList();
      assertThat(javaSources).isNotEmpty();
      var task =
          (JavacTask)
              compiler.getTask(
                  null,
                  manager,
                  null,
                  null,
                  null,
                  manager.getJavaFileObjectsFromPaths(javaSources));
      for (var unit : task.parse()) {
        String filename = Path.of(unit.getSourceFile().toUri()).getFileName().toString();
        String className =
            unit.getPackageName() + "." + filename.substring(0, filename.length() - 5);
        new TreeScanner<Void, String>() {
          @Override
          public Void visitMethod(MethodTree node, String ignored) {
            return super.visitMethod(node, node.getName().toString());
          }

          @Override
          public Void visitBinary(BinaryTree node, String method) {
            if (node.getKind() == Tree.Kind.PLUS) {
              String fragment = sqlFragment(node);
              assertThat(DYNAMIC_RELATION.matcher(fragment).find())
                  .as("Use a fixed table name in %s#%s: %s", className, method, fragment)
                  .isFalse();
              if (checkWrite(fragment, method, false)) return null;
            }
            return super.visitBinary(node, method);
          }

          @Override
          public Void visitParameterizedType(ParameterizedTypeTree node, String method) {
            boolean apiBoundary =
                className.endsWith("Controller")
                    || className.endsWith("Service")
                    || className.contains(".api.")
                    || className.contains(".web.");
            if (apiBoundary) {
              assertThat(node.toString().replaceAll("\\s+", ""))
                  .as("Use a typed DTO at the API boundary in %s#%s", className, method)
                  .doesNotMatch(
                      "(?:java\\.util\\.)?Map<(?:java\\.lang\\.)?String,(?:java\\.lang\\.)?Object>");
            }
            return super.visitParameterizedType(node, method);
          }

          @Override
          public Void visitLiteral(LiteralTree node, String method) {
            if (node.getValue() instanceof String sql) {
              checkWrite(sql, method, true);
              if (TYPED_STATE_CLASSES.contains(
                  className.substring(ArchitectureBaseline.ROOT.length() + 1))) {
                assertThat(STATE_LITERALS)
                    .as("Use a typed state value in %s#%s", className, method)
                    .doesNotContain(sql);
              }
              if (!className.equals("io.oncall.alert.platform.SqlDialect")) {
                assertThat(DIALECT_SQL.matcher(sql).find())
                    .as("Use SqlDialect for database-specific SQL in %s#%s", className, method)
                    .isFalse();
              }
            }
            return null;
          }

          private boolean checkWrite(String sql, String method, boolean plainLiteral) {
            sql = LEADING_COMMENTS.matcher(sql).replaceFirst("");
            var operation = WRITE_START.matcher(sql);
            if (!operation.find()) {
              assertThat(CTE_WRITE.matcher(sql).find())
                  .as("Declare a directly named write in %s#%s", className, method)
                  .isFalse();
              return false;
            }
            String kind = operation.group(1).toUpperCase(Locale.ROOT);
            if (plainLiteral && kind.equalsIgnoreCase(sql)) return false;
            var target = WRITE_TARGET.matcher(sql);
            assertThat(target.find())
                .as("Write target must be a static table in %s#%s: %s", className, method, sql)
                .isTrue();
            String table = target.group(1).toLowerCase(Locale.ROOT);
            var stateLiteral = STATE_WRITE_LITERALS.get(table);
            if (stateLiteral != null && (kind.equals("UPDATE") || kind.equals("INSERT"))) {
              assertThat(stateLiteral.matcher(sql).find())
                  .as("Bind %s states from the enum in %s#%s", table, className, method)
                  .isFalse();
            }
            String owner = owners.get(table);
            assertThat(owner).as("Unknown table %s in %s#%s", table, className, method).isNotNull();
            if (!owner.equals(ArchitectureBaseline.moduleOf(className))) {
              violations.add(
                  className
                      + "#"
                      + (method == null ? "<initializer>" : method)
                      + " "
                      + kind
                      + " "
                      + table);
            }
            return true;
          }
        }.scan(unit, null);
      }
    }
    ArchitectureBaseline.assertMatches("sql-ownership-baseline.txt", violations);
  }

  private static String sqlFragment(ExpressionTree expression) {
    return switch (expression) {
      case LiteralTree literal when literal.getValue() instanceof String value -> value;
      case ParenthesizedTree parenthesized -> sqlFragment(parenthesized.getExpression());
      case BinaryTree binary when binary.getKind() == Tree.Kind.PLUS ->
          sqlFragment(binary.getLeftOperand()) + sqlFragment(binary.getRightOperand());
      default -> "__dynamic_sql__";
    };
  }
}
