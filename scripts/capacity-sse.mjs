import assert from 'node:assert/strict';
import { execFile } from 'node:child_process';
import { randomUUID } from 'node:crypto';
import { writeFile } from 'node:fs/promises';
import { request as httpRequest } from 'node:http';
import { request as httpsRequest } from 'node:https';
import { setTimeout as delay } from 'node:timers/promises';
import { promisify } from 'node:util';

const exec = promisify(execFile);
const capacity = 64;
const timeout = 15_000;
const terminal = new Set(['COMPLETED', 'PARTIAL', 'FAILED', 'CANCELLED']);
const counters = ['Queries', 'Questions', 'Com_select', 'Threads_connected', 'Threads_running'];
const streamMeters = ['diagnosis.sse.connections.active', 'diagnosis.sse.connections.rejected',
  'diagnosis.sse.event.pages', 'diagnosis.sse.access.checks'];
const disconnectCount = 4;
const help = `Webhook 阶段结束后运行 node scripts/capacity-sse.mjs
必需参数：SSE_BASE_URL（回环 HTTP(S) 源）、SSE_ADMIN_PASSWORD、SSE_MYSQL_DATABASE（应用所用隔离库）、SSE_MYSQL_USER。
可选参数：SSE_ADMIN_USER（admin）、SSE_MYSQL_HOST（127.0.0.1）、SSE_MYSQL_PORT（3306）、SSE_MYSQL_PASSWORD（默认空）、
SSE_MYSQL_BIN（原生客户端，Windows 用 mysql.exe）、SSE_APP_PID（应用 JVM 的本机 PID）、SSE_IDLE_MS（空载和满载采样各 12000 毫秒）、
SSE_RESULT（新 JSON 文件路径，默认仅输出到 stdout）。固定 64 并发，另发一次超载探测。
node scripts/capacity-sse.mjs --self-test 运行离线检查。`;

function required(name) {
  assert(process.env[name], `缺少 ${name}`);
  return process.env[name];
}

function integer(name, fallback, min, max) {
  const value = process.env[name] ?? String(fallback);
  assert(/^\d+$/.test(value) && Number(value) >= min && Number(value) <= max, `${name} 超出范围`);
  return Number(value);
}

function config() {
  const base = new URL(required('SSE_BASE_URL'));
  assert(['http:', 'https:'].includes(base.protocol)
    && ['localhost', '127.0.0.1', '[::1]'].includes(base.hostname)
    && base.pathname === '/' && !base.search && !base.hash && !base.username && !base.password,
  'SSE_BASE_URL 必须是回环 HTTP(S) 源');
  const host = process.env.SSE_MYSQL_HOST ?? '127.0.0.1';
  assert(['localhost', '127.0.0.1', '::1'].includes(host), 'SSE_MYSQL_HOST 必须是回环地址');
  const database = required('SSE_MYSQL_DATABASE');
  assert(/^[\w-]+$/.test(database) && !/^(mysql|sys|performance_schema|information_schema)$/i.test(database),
    'SSE_MYSQL_DATABASE 必须指定应用隔离库');
  return {
    base, host, database, user: required('SSE_MYSQL_USER'),
    port: integer('SSE_MYSQL_PORT', 3306, 1, 65535),
    username: process.env.SSE_ADMIN_USER ?? 'admin', password: required('SSE_ADMIN_PASSWORD'),
    pid: process.env.SSE_APP_PID && integer('SSE_APP_PID', 0, 1, 2147483647),
    duration: integer('SSE_IDLE_MS', 12000, 1000, 60000),
  };
}

function mysql({ host, port, user, database }, sql) {
  return new Promise((resolve, reject) => {
    const binary = process.env.SSE_MYSQL_BIN ?? (process.platform === 'win32' ? 'mysql.exe' : 'mysql');
    const child = execFile(binary, [
      '--no-defaults', '--protocol=TCP', '--batch', '--raw', '--skip-column-names', '--connect-timeout=5',
      `--host=${host}`, `--port=${port}`, `--user=${user}`, `--database=${database}`,
    ], {
      env: { ...process.env, MYSQL_PWD: process.env.SSE_MYSQL_PASSWORD ?? '', SSE_ADMIN_PASSWORD: '' },
      timeout, windowsHide: true,
    }, (error, stdout, stderr) => {
      const code = stderr.match(/\bERROR \d+ \([A-Z0-9]+\)(?: at line \d+)?/)?.[0];
      if (error?.code === 'ENOENT') reject(new Error('找不到原生 MySQL 客户端，请设置 SSE_MYSQL_BIN'));
      else if (error) reject(new Error(`MySQL 执行失败（${code ?? error.code ?? error.signal ?? '未知'}）`));
      else resolve(stdout.trim());
    });
    child.stdin.on('error', () => {});
    child.stdin.end(sql);
  });
}

const quotedList = values => values.map(value => `'${value}'`).join(',');
const transaction = sql => `START TRANSACTION;\n${sql}\nCOMMIT;`;

function fixtures(query) {
  const postIncident = randomUUID();
  const entries = Array.from({ length: capacity + 2 }, () => ({ incident: randomUUID(), session: randomUUID() }));
  const incidents = [postIncident, ...entries.map(entry => entry.incident)];
  const incidentList = quotedList(incidents);
  const scoped = `SELECT id FROM diagnosis_session WHERE incident_id IN (${incidentList})`;
  const event = (sessions, stage) => `INSERT INTO diagnosis_event(session_id,status,stage,occurred_at)
    SELECT id,'${stage}','${stage}',UTC_TIMESTAMP(6) FROM diagnosis_session WHERE id IN (${quotedList(sessions)});`;
  const advance = (sessions, stage) => query(transaction(`
    UPDATE diagnosis_session SET status='${stage}',stage='${stage}'
      ${stage === 'CANCELLED' ? ',completed_at=UTC_TIMESTAMP(6)' : ''} WHERE id IN (${quotedList(sessions)});
    ${event(sessions, stage)}`));
  const waitForLeaseRelease = () => waitFor(async () => (await query(`SELECT COUNT(*) FROM diagnosis_dispatch_lock
    WHERE running_session_id IN (${scoped})`)) === '0', '诊断 worker 释放夹具租约', timeout, 250);
  return {
    postIncident, sessions: entries.map(entry => entry.session), advance, waitForLeaseRelease,
    prepare: () => query(transaction(`
      INSERT INTO incident(id,group_key,title,severity,status,service,environment,cluster_name,namespace_name,
        first_occurred_at,last_observed_at)
      VALUES ${incidents.map(id => `('${id}','${id}','SSE benchmark ${id}','SEV2','OPEN','sse-capacity','dev',
        'isolated','capacity',UTC_TIMESTAMP(6),UTC_TIMESTAMP(6))`).join(',\n')};`)),
    prepareSessions: () => query(transaction(`
      INSERT INTO diagnosis_session(id,incident_id,requested_by,status,stage,snapshot_json,evidence_json,
        model,provider,prompt_version,attempt,created_at)
      VALUES ${entries.map(({ session, incident }) => `('${session}','${incident}','sse-capacity','RETRIEVING',
        'RETRIEVING','{}','[]','fixture','LOCAL','capacity',1,UTC_TIMESTAMP(6))`).join(',\n')};
      ${event(entries.map(entry => entry.session), 'QUEUED')}`)),
    async cleanup() {
      await waitForLeaseRelease();
      await query(transaction(`
        SELECT id FROM diagnosis_dispatch_lock WHERE id=1 FOR UPDATE;
        DELETE FROM tool_evidence WHERE session_id IN (${scoped});
        DELETE FROM tool_call WHERE session_id IN (${scoped});
        DELETE FROM diagnosis_feedback WHERE session_id IN (${scoped});
        DELETE FROM diagnosis_request WHERE session_id IN (${scoped});
        DELETE FROM diagnosis_event WHERE session_id IN (${scoped});
        DELETE FROM diagnosis_session WHERE incident_id IN (${incidentList});
        DELETE FROM incident WHERE id IN (${incidentList});`));
    },
  };
}

function eventParser(onEvent, onHeartbeat) {
  const decoder = new TextDecoder();
  let buffered = '';
  let fields = { data: [] };
  return chunk => {
    buffered += decoder.decode(chunk, { stream: true });
    assert(buffered.length < 1024 * 1024, 'SSE 文本过长');
    for (;;) {
      const end = buffered.search(/[\r\n]/);
      if (end < 0 || (buffered[end] === '\r' && end === buffered.length - 1)) return;
      const line = buffered.slice(0, end);
      buffered = buffered.slice(end + (buffered.slice(end, end + 2) === '\r\n' ? 2 : 1));
      if (!line) {
        if (fields.data.length) onEvent({ ...JSON.parse(fields.data.join('\n')), type: fields.event, id: fields.id });
        fields = { data: [] };
      } else if (line.startsWith(':')) {
        if (line.slice(1).trim() === 'heartbeat') onHeartbeat();
      } else {
        const colon = line.indexOf(':');
        const key = colon < 0 ? line : line.slice(0, colon);
        const value = colon < 0 ? '' : line.slice(colon + 1).replace(/^ /, '');
        if (key === 'id' || key === 'event') fields[key] = value;
        if (key === 'data') fields.data.push(value);
      }
    }
  };
}

function connect(url, authorization, { cursor, pauseMs = 0 }) {
  const controller = new AbortController();
  const stats = { started: performance.now(), events: [], heartbeats: 0 };
  const headers = { Authorization: authorization, Accept: 'text/event-stream, application/json;q=0.9', 'X-OnCall-Client': 'web' };
  if (cursor !== undefined) headers['Last-Event-ID'] = cursor;
  let response;
  let pauseTimer;
  const request = url.protocol === 'https:' ? httpsRequest : httpRequest;
  const done = new Promise((resolve, reject) => {
    const req = request(url, { headers, agent: false, signal: controller.signal }, incoming => {
      response = incoming;
      stats.status = incoming.statusCode;
      stats.headerMs = performance.now() - stats.started;
      let errorBody = '';
      incoming.on('error', reject);
      incoming.on('end', () => {
        clearTimeout(pauseTimer);
        if (stats.status !== 200 && errorBody) {
          try { stats.code = JSON.parse(errorBody)?.code; } catch { stats.code = undefined; }
        }
        stats.eofMs = performance.now() - stats.started;
        resolve(stats);
      });
      if (stats.status !== 200) {
        incoming.setEncoding('utf8');
        incoming.on('data', chunk => {
          if (errorBody.length < 8192) errorBody += chunk.slice(0, 8192 - errorBody.length);
        });
        return;
      }
      if (!/^text\/event-stream(?:;|$)/i.test(incoming.headers['content-type'] ?? '')) {
        req.destroy(new Error('响应类型不是 SSE'));
        return;
      }
      const parse = eventParser(event => {
        assert(/^\d+$/.test(event.id ?? '') && BigInt(event.id) > BigInt(stats.events.at(-1)?.id ?? 0),
          'SSE 事件 ID 未严格递增');
        if (Number.isSafeInteger(event.sequence)) assert.equal(BigInt(event.id), BigInt(event.sequence));
        const receivedAt = performance.now();
        stats.events.push({ ...event, receivedAt });
        if (event.stage === 'QUEUED') stats.queuedMs ??= receivedAt - stats.started;
        else stats.usefulMs ??= receivedAt - stats.started;
      }, () => {
        stats.heartbeats++;
        stats.lastHeartbeatAt = performance.now();
      });
      incoming.on('data', chunk => {
        try {
          parse(chunk);
          if (pauseMs && stats.events.length && !stats.paused) {
            stats.paused = true;
            incoming.pause();
            pauseTimer = setTimeout(() => incoming.resume(), pauseMs);
          }
        } catch (error) {
          req.destroy(error);
        }
      });
    });
    req.on('error', reject);
    req.end();
  });
  done.catch(error => { stats.error = error; });
  return {
    stats, done,
    close() {
      clearTimeout(pauseTimer);
      controller.abort();
      response?.destroy();
    },
  };
}

async function waitFor(probe, label, limit = timeout, interval = 25) {
  const deadline = performance.now() + limit;
  do {
    const value = await probe();
    if (value) return value;
    await delay(interval);
  } while (performance.now() < deadline);
  throw new Error(`${label}超时`);
}

function eof(connection, label) {
  return waitFor(() => {
    if (connection.stats.error) throw connection.stats.error;
    return connection.stats.eofMs !== undefined && connection.stats;
  }, label);
}

function percentiles(values) {
  const sorted = values.filter(Number.isFinite).sort((left, right) => left - right);
  const at = fraction => sorted.length ? Number(sorted[Math.ceil(sorted.length * fraction) - 1].toFixed(2)) : null;
  return { count: sorted.length, p50: at(0.5), p95: at(0.95), p99: at(0.99), max: at(1) };
}

async function processSample(pid) {
  if (!pid) return { unavailable: '未提供 SSE_APP_PID' };
  if (process.platform === 'win32') {
    const { stdout } = await exec('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command',
      `$proc = Get-Process -Id ${pid} -ErrorAction Stop
[pscustomobject]@{cpuSeconds=$proc.CPU;rssBytes=$proc.WorkingSet64;threads=$proc.Threads.Count} | ConvertTo-Json -Compress`,
    ], { timeout: 5000, windowsHide: true });
    return JSON.parse(stdout);
  }
  const { stdout } = await exec('ps', ['-p', String(pid), '-o', 'time=,rss=,nlwp='], { timeout: 5000 });
  const [elapsed, rss, threads] = stdout.trim().split(/\s+/);
  const [days, clock] = elapsed.includes('-') ? elapsed.split('-') : [0, elapsed];
  const cpuSeconds = Number(days) * 86400 + clock.split(':').reduce((total, part) => total * 60 + Number(part), 0);
  return { cpuSeconds, rssBytes: Number(rss) * 1024, threads: Number(threads) };
}

function windowStats(samples) {
  const [start, , end] = samples;
  const seconds = (end.at - start.at) / 1000;
  const perSecond = (section, key) => {
    const delta = end[section][key] - start[section][key];
    return Number.isFinite(delta) && delta >= 0 ? delta / seconds : null;
  };
  const cpu = perSecond('process', 'cpuSeconds');
  return { seconds, cpuPercentOfOneCore: cpu === null ? null : 100 * cpu,
    mysqlQueriesPerSecond: perSecond('mysql', 'Queries'), mysqlQuestionsPerSecond: perSecond('mysql', 'Questions'),
    mysqlSelectsPerSecond: perSecond('mysql', 'Com_select'),
    eventPagesPerSecond: perSecond('stream', 'diagnosis.sse.event.pages'),
    accessChecksPerSecond: perSecond('stream', 'diagnosis.sse.access.checks'), samples };
}

async function run(options, report) {
  const query = sql => mysql(options, sql);
  const fixture = fixtures(query);
  const clients = [];
  const tokens = new Set();
  let prepared = false;
  let posted;
  let postFinished = false;
  let auth;
  const diagnosis = id => `/api/v1/diagnoses/${id}`;

  async function api(path, { token = auth, method = 'GET', body, headers, status = 200 } = {}) {
    const response = await fetch(new URL(path, options.base), {
      method, redirect: 'error', signal: AbortSignal.timeout(timeout),
      headers: { ...(token && { Authorization: token }), 'Content-Type': 'application/json', 'X-OnCall-Client': 'web', ...headers },
      body: body === undefined ? undefined : JSON.stringify(body),
    });
    const result = await response.json().catch(() => null);
    assert.equal(response.status, status, `${method} ${path} 返回 HTTP ${response.status}（${result?.code ?? '无业务码'}）`);
    assert(result, `${method} ${path} 缺少 JSON`);
    return path.startsWith('/actuator/') ? result : result.data;
  }

  async function login() {
    const session = await api('/api/v1/auth/login', {
      token: null, method: 'POST', body: { username: options.username, password: options.password },
    });
    assert(session?.accessToken, '登录响应缺少访问令牌');
    const token = `Bearer ${session.accessToken}`;
    tokens.add(token);
    return token;
  }

  async function logout(token) {
    await api('/api/v1/auth/logout', { token, method: 'POST' });
    tokens.delete(token);
  }

  function open(id, { token = auth, after, ...settings } = {}) {
    const url = new URL(`${diagnosis(id)}/events`, options.base);
    if (after !== undefined) url.searchParams.set('after', after);
    const client = connect(url, token, settings);
    clients.push(client);
    return client;
  }

  function ready(client, count) {
    const { stats } = client;
    if (stats.error) throw stats.error;
    if (stats.status !== undefined) assert.equal(stats.status, 200, 'SSE 连接被拒绝');
    assert.equal(stats.eofMs, undefined, 'SSE 连接提前结束');
    return stats.heartbeats > 0 && stats.events.length >= count;
  }

  let poolNames = [];
  let streamNames = [];
  async function sample() {
    const at = performance.now();
    const [processStats, database, meters] = await Promise.all([
      processSample(options.pid).catch(() => ({ unavailable: '无法读取应用进程指标' })),
      query(`SHOW GLOBAL STATUS WHERE Variable_name IN (${quotedList(counters)});`)
        .then(output => Object.fromEntries(output.split(/\r?\n/).filter(Boolean).map(line => {
          const [key, value] = line.split('\t');
          return [key, Number(value)];
        }))).catch(error => ({ unavailable: error.message })),
      Promise.all([...poolNames, ...streamNames].map(async name => {
        const metric = await api(`/actuator/metrics/${name}`).catch(() => null);
        return [name, metric?.measurements?.[0]?.value ?? null];
      })),
    ]);
    return { at, process: processStats, mysql: database,
      pool: Object.fromEntries(meters.slice(0, poolNames.length)),
      stream: Object.fromEntries(meters.slice(poolNames.length)) };
  }

  async function measure() {
    const start = await sample();
    await delay(Math.max(0, start.at + options.duration / 2 - performance.now()));
    const midpoint = await sample();
    await delay(Math.max(0, start.at + options.duration - performance.now()));
    return windowStats([start, midpoint, await sample()]);
  }

  try {
    auth = await login();
    const metrics = await api('/actuator/metrics').catch(() => null);
    streamNames = streamMeters.filter(name => metrics?.names?.includes(name));
    report.streamMetrics = streamNames;
    poolNames = ['active', 'idle', 'pending', 'max', 'timeout'].map(name => `hikaricp.connections.${name}`)
      .filter(name => metrics?.names?.includes(name));
    report.poolMetrics = poolNames.length ? poolNames : '应用未公开 Hikari 指标';
    report.fixturePostIncident = fixture.postIncident;
    prepared = true;
    await fixture.prepare();
    const started = performance.now();
    posted = await api(`/api/v1/incidents/${fixture.postIncident}/diagnoses`, {
      method: 'POST', body: { expectedVersion: 0 }, headers: { 'Idempotency-Key': randomUUID() }, status: 202,
    });
    const postMs = performance.now() - started;
    assert(/^[\da-f-]{36}$/i.test(posted?.sessionId ?? ''), '诊断 POST 缺少会话 ID');
    const postedStream = open(posted.sessionId);
    const subscribeOffsetMs = postedStream.stats.started - started;
    const postStats = await eof(postedStream, '诊断 POST 对应 SSE EOF');
    assert.equal(postStats.status, 200);
    assert.equal(postStats.events[0]?.stage, 'QUEUED');
    assert.equal(postStats.events.at(-1)?.type, 'terminal');
    postFinished = true;
    report.post = { status: 202, latencyMs: postMs, queuedMs: subscribeOffsetMs + postStats.queuedMs,
      firstUsefulMs: subscribeOffsetMs + postStats.usefulMs,
      firstUsefulStage: postStats.events.find(event => event.stage !== 'QUEUED')?.stage,
      terminalStatus: postStats.events.at(-1).status, model: 'disabled; no-knowledge diagnostic' };

    await fixture.waitForLeaseRelease();
    await fixture.prepareSessions();
    report.resources = { idle: await measure() };
    const baseline = fixture.sessions.slice(0, capacity);
    const [control, revokedSession] = fixture.sessions.slice(capacity);
    const streams = baseline.map(id => open(id));
    await waitFor(() => streams.map(client => ready(client, 1)).every(Boolean), '64 路 SSE 就绪');
    const excess = await eof(open(control), '超载响应');
    report.capacity = { connected: streams.length, overflowStatus: excess.status, overflowCode: excess.code };
    assert.equal(excess.status, 503, '第 65 路应返回 HTTP 503');
    assert.equal(excess.code, 'DIAGNOSIS_STREAM_BUSY', '第 65 路应被 SSE 容量上限拒绝');
    report.resources.loaded = await measure();
    if (streamNames.includes(streamMeters[0])) {
      for (const sample of report.resources.idle.samples) assert.equal(sample.stream[streamMeters[0]], 0);
      for (const sample of report.resources.loaded.samples) assert.equal(sample.stream[streamMeters[0]], capacity);
    }
    for (const client of streams) {
      assert(ready(client, 1));
      assert.deepEqual(client.stats.events.map(event => event.stage), ['QUEUED']);
    }
    const injection = performance.now();
    await fixture.advance(baseline, 'GENERATING');
    const fixtureWriteMs = performance.now() - injection;
    await waitFor(() => streams.map(client => ready(client, 2)).every(Boolean), '64 路收到诊断进度');
    const statistics = streams.map(client => client.stats);
    for (const stats of statistics) assert.equal(stats.events[1].stage, 'GENERATING');
    report.baseline = {
      headersMs: percentiles(statistics.map(stats => stats.headerMs)),
      queuedMs: percentiles(statistics.map(stats => stats.queuedMs)),
      firstUsefulMs: percentiles(statistics.map(stats => stats.usefulMs)),
      injectionToUsefulMs: percentiles(statistics.map(stats => stats.events[1].receivedAt - injection)),
      heartbeats: percentiles(statistics.map(stats => stats.heartbeats)), fixtureWriteMs,
    };

    const dropped = streams.slice(0, disconnectCount);
    const retained = streams.slice(disconnectCount);
    const disconnectAt = performance.now();
    for (const client of dropped) client.close();
    const recovery = await Promise.all(dropped.map(async (client, index) => {
      const [queued, progress] = client.stats.events;
      let busyResponses = 0;
      const resumed = await waitFor(async () => {
        const candidate = open(baseline[index], { after: queued.id, cursor: progress.id });
        await waitFor(() => {
          if (candidate.stats.error) throw candidate.stats.error;
          return candidate.stats.status;
        }, '重连响应');
        if (candidate.stats.status === 503) {
          const busy = await eof(candidate, '容量释放探测');
          assert.equal(busy.code, 'DIAGNOSIS_STREAM_BUSY');
          busyResponses++;
          return null;
        }
        assert.equal(candidate.stats.status, 200, '断线重连失败');
        return candidate;
      }, '断线后的容量释放', 30_000, 250);
      return { resumed, busyResponses, slotRecoveryMs: performance.now() - disconnectAt,
        lastHeartbeatAgeMs: disconnectAt - client.stats.lastHeartbeatAt };
    }));
    const resumedClients = recovery.map(entry => entry.resumed);
    report.disconnect = {
      disconnected: dropped.length, reconnectStatus: 200,
      slotRecoveryMs: Math.max(...recovery.map(entry => entry.slotRecoveryMs)),
      perConnection: recovery.map(({ slotRecoveryMs, busyResponses, lastHeartbeatAgeMs }) =>
        ({ slotRecoveryMs, busyResponses, lastHeartbeatAgeMs })),
    };
    await fixture.advance(baseline, 'CANCELLED');
    const finished = await Promise.all(retained.map(client => eof(client, '基线终态 EOF')));
    for (const stats of finished) {
      assert.deepEqual(stats.events.map(event => event.stage), ['QUEUED', 'GENERATING', 'CANCELLED']);
      assert.equal(stats.events.at(-1).type, 'terminal');
    }
    const resumedEofs = await Promise.all(resumedClients.map(client => eof(client, '重连终态 EOF')));
    for (const stats of resumedEofs) assert.deepEqual(stats.events.map(event => event.type), ['terminal']);
    const resumedStats = resumedEofs[0];
    const [queued, progress] = dropped[0].stats.events;
    const replay = await eof(open(baseline[0], { after: queued.id }), '查询游标回放 EOF');
    assert.deepEqual(replay.events.map(event => event.type), ['progress', 'terminal']);
    assert.equal(replay.events[0].id, progress.id);
    assert.equal(replay.events[1].id, resumedStats.events[0].id);
    const atEnd = await eof(open(baseline[0], { cursor: replay.events[1].id }), '终态游标 EOF');
    assert.equal(atEnd.status, 200);
    assert.equal(atEnd.events.length, 0);
    report.cursor = { queryReplayEvents: replay.events.length, mergedReplayEvents: resumedStats.events.length,
      terminalCursorEvents: atEnd.events.length };
    report.terminal = { status: 'CANCELLED', baselineEofs: finished.length + resumedEofs.length };

    const revokeToken = await login();
    const revoked = open(revokedSession, { token: revokeToken });
    await waitFor(() => ready(revoked, 1), '撤销测试 SSE 就绪');
    const revokeAt = performance.now();
    await logout(revokeToken);
    await fixture.advance([revokedSession], 'GENERATING');
    const revokedStats = await eof(revoked, '撤销后 SSE EOF');
    assert.equal(revokedStats.events.length, 1, '撤销后收到额外事件');
    const rejected = await eof(open(revokedSession, { token: revokeToken }), '撤销令牌重连');
    assert.equal(rejected.status, 401);
    report.revocation = { closeMs: revokedStats.started + revokedStats.eofMs - revokeAt, reconnectStatus: rejected.status };

    const pauseMs = 3000;
    const slow = open(control, { pauseMs });
    await waitFor(() => ready(slow, 1) && slow.stats.paused, '慢消费者开始暂停读取');
    await fixture.advance([control], 'GENERATING');
    await fixture.advance([control], 'CANCELLED');
    const slowStats = await eof(slow, '慢消费者终态 EOF');
    assert.deepEqual(slowStats.events.map(event => event.stage), ['QUEUED', 'GENERATING', 'CANCELLED']);
    assert.equal(slowStats.events.at(-1).type, 'terminal');
    report.slow = { readPauseMs: pauseMs, firstUsefulMs: slowStats.usefulMs, eofMs: slowStats.eofMs };
    if (streamNames.includes(streamMeters[0])) {
      const released = await waitFor(async () => {
        const metric = await api(`/actuator/metrics/${streamMeters[0]}`);
        return metric.measurements?.[0]?.value === 0 && metric;
      }, '诊断 SSE 槽位清空');
      report.capacity.activeAfterEof = released.measurements[0].value;
    }
  } finally {
    for (const client of clients) client.close();
    await Promise.allSettled(clients.map(client => client.done));
    const cleanup = {};
    if (posted?.sessionId && !postFinished) {
      await api(`${diagnosis(posted.sessionId)}/cancel`, { method: 'POST' })
        .catch(error => { cleanup.cancel = error.message; });
    }
    if (prepared) {
      await fixture.cleanup().then(() => { cleanup.fixtures = '完成'; }, error => { cleanup.fixtures = error.message; });
    }
    const logouts = await Promise.allSettled([...tokens].map(logout));
    cleanup.tokens = logouts.filter(result => result.status === 'rejected').map(result => result.reason.message);
    report.cleanup = cleanup;
    report.cleanupFailed = Boolean(cleanup.cancel || (prepared && cleanup.fixtures !== '完成') || cleanup.tokens.length);
  }
}

function selfTest() {
  const events = [];
  let heartbeats = 0;
  const parse = eventParser(event => events.push(event), () => { heartbeats++; });
  const encoded = Buffer.from(':heartbeat\r\nretry:1500\r\n\r\nid: 1\r\nevent: progress\r\ndata: {"stage":"QUEUED",\r\n'
    + 'data: "status":"排队"}\r\n\r\nid: 2\nevent: terminal\ndata: {"stage":"CANCELLED"}\n\n');
  for (const byte of encoded) parse(Uint8Array.of(byte));
  assert.equal(heartbeats, 1);
  assert.deepEqual(events, [{ id: '1', type: 'progress', stage: 'QUEUED', status: '排队' },
    { id: '2', type: 'terminal', stage: 'CANCELLED' }]);
  assert.deepEqual(percentiles([63, 1, 2, 3]), { count: 4, p50: 2, p95: 63, p99: 63, max: 63 });
  console.log('离线检查通过');
}

if (process.argv.includes('--help')) {
  console.log(help);
} else if (process.argv.includes('--self-test')) {
  selfTest();
} else {
  const report = { startedAt: new Date().toISOString(), concurrency: capacity, passed: false };
  try {
    const options = config();
    report.idleAndLoadedWindowMs = options.duration;
    await run(options, report);
    report.passed = !report.cleanupFailed;
  } catch (error) {
    report.error = error.message;
  }
  report.finishedAt = new Date().toISOString();
  const output = `${JSON.stringify(report, null, 2)}\n`;
  process.stdout.write(output);
  if (process.env.SSE_RESULT) {
    try {
      await writeFile(process.env.SSE_RESULT, output, { flag: 'wx' });
    } catch (error) {
      console.error(`无法创建结果文件（${error.code ?? '未知'}）`);
      process.exitCode = 1;
    }
  }
  if (!report.passed) process.exitCode = 1;
}
