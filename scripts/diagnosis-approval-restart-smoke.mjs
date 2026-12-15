import assert from "node:assert/strict";
import { spawn } from "node:child_process";
import { once } from "node:events";
import { createServer as createHttpServer } from "node:http";
import { createServer as createNetServer } from "node:net";
import { copyFile, mkdir, mkdtemp, readFile, writeFile } from "node:fs/promises";
import { randomBytes, randomUUID, createHash } from "node:crypto";
import { setTimeout as delay } from "node:timers/promises";
import { resolve, join } from "node:path";
import { fileURLToPath } from "node:url";
import { signature } from "./demo-alert.mjs";

const root = fileURLToPath(new URL("..", import.meta.url));
await mkdir(join(root, ".local"), { recursive: true });
const directory = await mkdtemp(join(root, ".local", "graph-approval-restart-"));
const jar = join(directory, "candidate.jar");
await copyFile(
  resolve(
    root,
    process.env.ONCALL_ACCEPTANCE_JAR ??
      "alert-service/target/alert-service-0.1.0-SNAPSHOT-exec.jar",
  ),
  jar,
);
const hash = createHash("sha256")
  .update(await readFile(jar))
  .digest("hex");
const adminPassword = randomBytes(24).toString("hex");
const operatorPassword = randomBytes(24).toString("hex");
const secret = randomBytes(32).toString("hex");
const authorization = (user) =>
  "Basic " +
  Buffer.from(user + ":" + (user === "admin" ? adminPassword : operatorPassword)).toString(
    "base64",
  );
const model = "restart-contract-fixture";
const report = {
  metricClaims: [],
  possibleCauses: [],
  troubleshootingSteps: [
    {
      action: "人工核对 HikariPool 等待线程",
      expectedObservation: "取得窗口内的等待线程数",
      knowledgeCitations: [],
    },
  ],
};
let modelCalls = 0;
const modelServer = createHttpServer(async (req, res) => {
  if (req.url !== "/v1/chat/completions" || req.method !== "POST") {
    res.writeHead(404).end();
    return;
  }
  try {
    let raw = "";
    for await (const chunk of req) raw += chunk;
    const prompt = JSON.parse(raw);
    assert.equal(prompt.model, model);
    assert.ok(
      prompt.messages.some(
        (message) => message.role === "user" && message.content.includes("HikariPool"),
      ),
    );
    assert.ok(prompt.response_format);
    ++modelCalls;
    res.writeHead(200, { "Content-Type": "application/json" }).end(
      JSON.stringify({
        model,
        choices: [{ finish_reason: "stop", message: { content: JSON.stringify(report) } }],
        usage: { prompt_tokens: 42, completion_tokens: 21 },
      }),
    );
  } catch (error) {
    res.writeHead(400).end();
    console.error(error.message);
  }
});
modelServer.listen(0, "127.0.0.1");
await once(modelServer, "listening");
const portProbe = createNetServer();
portProbe.listen(0, "127.0.0.1");
await once(portProbe, "listening");
const port = portProbe.address().port;
await new Promise((callback) => portProbe.close(callback));
const base = "http://127.0.0.1:" + port;
const env = {
  ...Object.fromEntries(
    Object.entries(process.env).filter(
      ([key]) =>
        !/^(ONCALL_|SPRING_|SERVER_|JAVA_TOOL_OPTIONS$|JDK_JAVA_OPTIONS$|_JAVA_OPTIONS$)/i.test(
          key,
        ),
    ),
  ),
  SERVER_PORT: String(port),
  SERVER_ADDRESS: "127.0.0.1",
  SPRING_PROFILES_ACTIVE: "local",
  SPRING_DATASOURCE_URL:
    "jdbc:h2:file:" +
    join(directory, "database").replaceAll("\\", "/") +
    ";MODE=MySQL;DB_CLOSE_ON_EXIT=FALSE;WRITE_DELAY=0",
  SPRING_DATASOURCE_USERNAME: "sa",
  SPRING_DATASOURCE_PASSWORD: "",
  ONCALL_NOTIFICATION_ENABLED: "false",
  ONCALL_MESSAGING_MODE: "local",
  ONCALL_VECTOR_ENABLED: "false",
  ONCALL_TOOLS_ENABLED: "false",
  ONCALL_ADMIN_PASSWORD: adminPassword,
  ONCALL_OPERATOR_PASSWORD: operatorPassword,
  ONCALL_WEBHOOK_SECRET: secret,
  ONCALL_SCOPE_SERVICES: "order-service",
  ONCALL_SCOPE_ENVIRONMENTS: "dev",
  ONCALL_LLM_ENABLED: "true",
  ONCALL_LLM_PROVIDER: "LOCAL",
  ONCALL_LOCAL_LLM_MODEL: model,
  ONCALL_COST_MODEL: model,
  ONCALL_COST_PROVIDER: "LOCAL",
  ONCALL_COST_CURRENCY: "USD",
  ONCALL_COST_INPUT_PER_MILLION: "1",
  ONCALL_COST_OUTPUT_PER_MILLION: "2",
  ONCALL_LOCAL_LLM_ENDPOINT:
    "http://127.0.0.1:" + modelServer.address().port + "/v1/chat/completions",
};
let child;
let childLog = "";
async function poll(read, check, label) {
  for (let attempt = 0; attempt < 180; attempt++) {
    const value = await read();
    if (check(value)) return value;
    await delay(350);
  }
  throw new Error("等待超时：" + label);
}
async function start() {
  childLog = "";
  child = spawn(join(process.env.JAVA_HOME, "bin", "java.exe"), ["-jar", jar], {
    cwd: root,
    env,
    windowsHide: true,
    stdio: ["ignore", "pipe", "pipe"],
  });
  for (const stream of [child.stdout, child.stderr])
    stream.on("data", (value) => {
      childLog = (childLog + value).slice(-20000);
    });
  child.on("error", (error) => {
    childLog += error.message;
  });
  await poll(
    async () => {
      assert.equal(child.exitCode, null, "JAR 启动失败");
      return fetch(base + "/actuator/health", { signal: AbortSignal.timeout(2000) })
        .then((value) => value.ok)
        .catch(() => false);
    },
    Boolean,
    "应用启动",
  );
  return child.pid;
}
async function stop() {
  if (child?.pid && child.exitCode === null && child.signalCode === null) {
    const exited = once(child, "exit", { signal: AbortSignal.timeout(12000) });
    child.kill();
    await exited;
  }
}
async function api(path, { method = "GET", body, user = "admin", expected = 200, key } = {}) {
  const response = await fetch(base + "/api/v1" + path, {
    method,
    signal: AbortSignal.timeout(10000),
    headers: {
      Authorization: authorization(user),
      "Content-Type": "application/json",
      "X-OnCall-Client": "web",
      ...(key ? { "Idempotency-Key": key } : {}),
    },
    body: body === undefined ? undefined : JSON.stringify(body),
  });
  const value = await response.json();
  assert.equal(
    response.status,
    expected,
    method + " " + path + " -> " + JSON.stringify(value).slice(0, 500),
  );
  return value.data;
}
try {
  const beforePid = await start();
  const deliveryDate = new Date().toISOString();
  const body = JSON.stringify({
    sourceEventId: randomUUID(),
    status: "FIRING",
    severity: "P1",
    title: "HikariPool 连接池等待线程异常",
    alertName: "HIKARIPOOL_WAITING",
    service: "order-service",
    environment: "dev",
    cluster: "restart-smoke",
    namespace: "isolated",
    instance: "pod-1",
    startsAt: deliveryDate,
    occurredAt: deliveryDate,
  });
  const nonce = randomUUID();
  const delivery = await fetch(base + "/api/v1/alerts/webhook/generic-demo", {
    method: "POST",
    body,
    headers: {
      "Content-Type": "application/json",
      "X-OnCall-Timestamp": deliveryDate,
      "X-OnCall-Nonce": nonce,
      "X-OnCall-Signature": signature(secret, deliveryDate, nonce, body),
    },
  });
  assert.equal(delivery.status, 202);
  const incident = await poll(
    async () => (await api("/incidents?service=order-service")).items[0],
    Boolean,
    "Incident 聚合",
  );
  const uploaded = await api("/knowledge/documents", {
    method: "POST",
    expected: 202,
    body: {
      title: "HikariPool 连接池等待线程异常",
      docType: "RUNBOOK",
      service: "order-service",
      environment: "dev",
      visibility: "SCOPE",
      filename: "pool.md",
      content: "# HikariPool 连接池等待线程异常\n人工核对 HikariPool 等待线程与超时日志。",
    },
  });
  const documentPath = "/knowledge/documents/" + uploaded.docId;
  const published = await poll(
    () => api(documentPath),
    (value) => value.versions[0].status === "CHUNKED",
    "知识切片",
  );
  await api(documentPath + "/publish", {
    method: "POST",
    body: { versionId: uploaded.versionId, expectedVersion: published.version },
  });
  const started = await api("/incidents/" + incident.incidentId + "/diagnoses", {
    method: "POST",
    user: "operator",
    expected: 202,
    key: randomUUID(),
    body: { expectedVersion: incident.version, approvalAssigneeId: "operator" },
  });
  const diagnosisPath = "/diagnoses/" + started.sessionId;
  const paused = await poll(
    () => api(diagnosisPath),
    (value) => ["WAITING_APPROVAL", "FAILED", "PARTIAL", "COMPLETED"].includes(value.status),
    "诊断审批暂停",
  );
  assert.equal(paused.status, "WAITING_APPROVAL", paused.errorCode);
  assert.equal(modelCalls, 1);
  const checkpoint = await api(diagnosisPath + "/steps");
  assert.equal(checkpoint.node, "APPROVAL_GATE");
  assert.equal(checkpoint.status, "WAITING_APPROVAL");
  const approvalsPath = "/incidents/" + incident.incidentId + "/approvals";
  const ordersPath = "/incidents/" + incident.incidentId + "/work-orders";
  const pending = await api(approvalsPath);
  assert.equal(pending.length, 1);
  const approval = pending[0];
  assert.equal(approval.status, "PENDING");
  assert.equal(approval.sessionId, started.sessionId);
  assert.match(approval.originalPayload.solutionProposal, /人工核对 HikariPool/);
  assert.equal((await api(ordersPath)).length, 0);
  await api("/work-orders", {
    method: "POST",
    user: "operator",
    key: randomUUID(),
    expected: 409,
    body: { approvalId: approval.approvalId, approvedVersion: 1 },
  });
  const streamResponse = await fetch(base + "/api/v1" + diagnosisPath + "/events?after=0", {
    signal: AbortSignal.timeout(15000),
    headers: { Authorization: authorization("admin") },
  });
  assert.equal(streamResponse.status, 200);
  const reader = streamResponse.body.getReader();
  const decoder = new TextDecoder();
  let progress = "";
  let metricSamples;
  try {
    while (!progress.includes('"status":"WAITING_APPROVAL"')) {
      const chunk = await reader.read();
      assert.equal(chunk.done, false, "SSE ended while waiting for approval");
      progress += decoder.decode(chunk.value, { stream: true });
    }
    const scrape = await fetch(base + "/actuator/prometheus", {
      signal: AbortSignal.timeout(5000),
      headers: { Authorization: authorization("admin") },
    });
    assert.equal(scrape.status, 200);
    const lines = (await scrape.text()).split("\n");
    function sample(name, labels = []) {
      const entry = lines.find((line) => {
        const [metric] = line.split(/\s+/, 1);
        return (
          (metric === name || metric.startsWith(name + "{")) &&
          labels.every((label) => metric.includes(label))
        );
      });
      assert.ok(entry, "Missing metric sample: " + name + " " + labels.join(","));
      return Number(entry.trim().split(/\s+/)[1]);
    }
    metricSamples = {
      activeSse: sample("diagnosis_sse_connections_active"),
      rejectedSse: sample("diagnosis_sse_connections_rejected_total"),
      firstEventCount: sample("oncall_diagnosis_first_event_latency_seconds_count"),
      hybridRetrievalCount: sample("oncall_rag_retrieval_latency_seconds_count", [
        'strategy="HYBRID"',
      ]),
      inputTokens: sample("oncall_llm_tokens_total", ['kind="input"']),
      outputTokens: sample("oncall_llm_tokens_total", ['kind="output"']),
      estimatedUsd: sample("oncall_llm_cost_total", ['kind="estimate"', 'currency="USD"']),
    };
    assert.deepEqual(metricSamples, {
      activeSse: 1,
      rejectedSse: 0,
      firstEventCount: 1,
      hybridRetrievalCount: 1,
      inputTokens: 42,
      outputTokens: 21,
      estimatedUsd: 0.000084,
    });
  } finally {
    await reader.cancel();
  }
  await stop();
  const afterPid = await start();
  assert.notEqual(afterPid, beforePid);
  assert.equal((await api(diagnosisPath)).status, "WAITING_APPROVAL");
  assert.deepEqual(await api(diagnosisPath + "/steps"), checkpoint);
  assert.equal((await api(approvalsPath))[0].approvalId, approval.approvalId);
  const decision = {
    method: "POST",
    key: randomUUID(),
    body: { action: "APPROVE", expectedVersion: approval.version, reason: "隔离重启批准测试" },
  };
  const decisionPath = "/approvals/" + approval.approvalId + "/decisions";
  await api(decisionPath, { ...decision, user: "operator", expected: 403 });
  const approved = await api(decisionPath, decision);
  assert.equal((await api(decisionPath, decision)).approvedVersion, approved.approvedVersion);
  const resumed = await api(diagnosisPath);
  assert.ok(["PARTIAL", "COMPLETED"].includes(resumed.status), resumed.status);
  assert.equal(modelCalls, 1);
  const events = await fetch(base + "/api/v1" + diagnosisPath + "/events?after=0", {
    signal: AbortSignal.timeout(15000),
    headers: { Authorization: authorization("admin") },
  }).then((response) => response.text());
  assert.match(
    events,
    /"status":"WAITING_APPROVAL"[\s\S]+"status":"RUNNING"[\s\S]+"status":"(?:PARTIAL|COMPLETED)"/,
  );
  const execute = {
    method: "POST",
    user: "operator",
    key: randomUUID(),
    body: { approvalId: approval.approvalId, approvedVersion: approved.approvedVersion },
  };
  const first = await api("/work-orders", execute);
  const repeated = await api("/work-orders", { ...execute, key: randomUUID() });
  assert.equal(first.workOrderId, repeated.workOrderId);
  assert.equal((await api(ordersPath)).length, 1);
  const evidence = {
    jarSha256: hash,
    database: "isolated persistent H2",
    model: "loopback structured response fixture",
    modelCalls,
    metricSamples,
    beforePid,
    afterPid,
    paused: paused.status,
    resumed: resumed.status,
    sessionId: started.sessionId,
    approvalId: approval.approvalId,
    workOrderId: first.workOrderId,
    checked: [
      "无批准不创建工单",
      "独立人工批准",
      "跨 JVM 保留检查点与审批 ID",
      "SSE 回放 WAITING_APPROVAL → RUNNING → 终态",
      "重复批准及两个工单幂等键仅创建一单",
    ],
  };
  await writeFile(join(directory, "evidence.json"), JSON.stringify(evidence, null, 2) + "\n");
  console.log(
    JSON.stringify({ ...evidence, evidencePath: join(directory, "evidence.json") }, null, 2),
  );
} catch (error) {
  console.error(
    childLog
      .replaceAll(adminPassword, "[REDACTED]")
      .replaceAll(operatorPassword, "[REDACTED]")
      .replaceAll(secret, "[REDACTED]"),
  );
  throw error;
} finally {
  try {
    await stop();
  } finally {
    modelServer.closeAllConnections();
    modelServer.close();
  }
}
