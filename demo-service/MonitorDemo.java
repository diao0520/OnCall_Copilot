import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

/** A loopback-only demo service exposing genuine JVM measurements. No repair command execution. */
public final class MonitorDemo implements AutoCloseable {
  private static final int PRESSURE_THREADS = 8;
  private final HttpServer server;
  private final ThreadPoolExecutor requests;
  private final byte[] token;
  private final List<Thread> pressure = new ArrayList<>();
  private CountDownLatch release;
  private static final double[] BUCKETS = {0.001, 0.005, 0.01, 0.025, 0.05, 0.1, 0.25, 0.5, 1, 2.5, 5, 10};
  private final long[][] requestBuckets = new long[2][BUCKETS.length];
  private final long[] requestCounts = new long[2];
  private final double[] requestSeconds = new double[2];

  MonitorDemo(int port, String suppliedToken) throws IOException {
    if (suppliedToken == null || !suppliedToken.matches("[a-f0-9]{64}"))
      throw new IllegalArgumentException("DEMO_CONTROL_TOKEN must be a 32-byte hexadecimal token");
    token = suppliedToken.getBytes(StandardCharsets.UTF_8);
    server = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), port), 32);
    requests = new ThreadPoolExecutor(4, 4, 0, TimeUnit.MILLISECONDS,
        new ArrayBlockingQueue<>(32), r -> { Thread t = new Thread(r, "demo-http"); t.setDaemon(true); return t; },
        new ThreadPoolExecutor.AbortPolicy());
    requests.prestartAllCoreThreads();
    server.setExecutor(requests);
    server.createContext("/", this::handle);
  }

  void start() { server.start(); }

  private void handle(HttpExchange exchange) throws IOException {
    long started = System.nanoTime();
    int businessStatus = 0;
    try {
      String path = exchange.getRequestURI().getPath();
      if (exchange.getRequestURI().getRawQuery() != null) { respond(exchange, 400, "{\"error\":\"QUERY_REJECTED\"}"); return; }
      if (path.equals("/metrics") && exchange.getRequestMethod().equals("GET")) {
        byte[] data = metrics().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "text/plain; version=0.0.4; charset=utf-8");
        exchange.sendResponseHeaders(200, data.length); exchange.getResponseBody().write(data); return;
      }
      if (path.equals("/health") && exchange.getRequestMethod().equals("GET")) {
        respond(exchange, faulted() ? 503 : 200, "{\"status\":\"" + (faulted() ? "DOWN" : "UP") + "\"}"); return;
      }
      if (path.equals("/api/orders") && exchange.getRequestMethod().equals("GET")) {
        boolean failed = faulted();
        businessStatus = failed ? 503 : 200;
        respond(exchange, businessStatus, failed ? "{\"error\":\"DEMO_THREAD_PRESSURE\"}" : "{\"orders\":[],\"service\":\"oncall-demo-service\"}"); return;
      }
      if (path.equals("/control/status") && exchange.getRequestMethod().equals("GET")) {
        if (!authorized(exchange)) { respond(exchange, 403, "{\"error\":\"CONTROL_DENIED\"}"); return; }
        respond(exchange, 200, status()); return;
      }
      if ((path.equals("/control/fault") || path.equals("/control/recover")) && exchange.getRequestMethod().equals("POST")) {
        if (!authorized(exchange)) { respond(exchange, 403, "{\"error\":\"CONTROL_DENIED\"}"); return; }
        String body = new String(exchange.getRequestBody().readNBytes(1025), StandardCharsets.UTF_8);
        if (body.length() > 1024 || !(body.isBlank() || body.matches("\\s*\\{\\s*\\}\\s*")
            || (path.equals("/control/fault") && body.matches("\\s*\\{\\s*\"mode\"\\s*:\\s*\"thread-pressure\"\\s*\\}\\s*")))) {
          respond(exchange, 400, "{\"error\":\"CONTROL_INPUT_REJECTED\"}"); return;
        }
        if (path.endsWith("/fault")) fault(); else recover();
        respond(exchange, 200, status()); return;
      }
      respond(exchange, 404, "{\"error\":\"NOT_FOUND\"}");
    } finally {
      if (businessStatus != 0) recordRequest(businessStatus, (System.nanoTime() - started) / 1_000_000_000.0);
      exchange.close();
    }
  }

  private static void respond(HttpExchange exchange, int status, String json) throws IOException {
    byte[] body = json.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
    exchange.getResponseHeaders().set("Cache-Control", "no-store");
    exchange.sendResponseHeaders(status, body.length);
    exchange.getResponseBody().write(body);
  }

  private boolean authorized(HttpExchange exchange) {
    String value = exchange.getRequestHeaders().getFirst("X-Demo-Token");
    return value != null && value.length() == 64
        && MessageDigest.isEqual(token, value.getBytes(StandardCharsets.UTF_8));
  }

  private synchronized boolean faulted() { return release != null; }
  private synchronized String status() {
    return "{\"faulted\":" + (release != null) + ",\"pressureThreadCount\":"
        + pressure.stream().filter(Thread::isAlive).count() + "}";
  }

  private synchronized void fault() throws IOException {
    if (release != null) return;
    release = new CountDownLatch(1);
    CountDownLatch ready = new CountDownLatch(PRESSURE_THREADS);
    CountDownLatch signal = release;
    for (int i = 0; i < PRESSURE_THREADS; i++) {
      Thread worker = new Thread(() -> {
        ready.countDown();
        try { signal.await(); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
      }, "demo-pressure-" + i);
      worker.setDaemon(true); pressure.add(worker); worker.start();
    }
    try { if (!ready.await(2, TimeUnit.SECONDS)) throw new IOException("Pressure threads did not start"); }
    catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); throw new IOException("Interrupted"); }
  }

  private synchronized void recover() {
    if (release == null) return;
    release.countDown();
    for (Thread worker : pressure) {
      try { worker.join(1000); } catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
    }
    pressure.clear(); release = null;
  }

  private synchronized void recordRequest(int status, double seconds) {
    int index = status >= 500 ? 1 : 0;
    requestCounts[index]++;
    requestSeconds[index] += seconds;
    for (int i = 0; i < BUCKETS.length; i++) if (seconds <= BUCKETS[i]) requestBuckets[index][i]++;
  }

  private synchronized String businessMetrics() {
    StringBuilder result = new StringBuilder("# TYPE http_server_requests_seconds histogram\n");
    for (int index = 0; index < 2; index++) {
      String labels = "application=\"oncall-demo-service\",environment=\"dev\",method=\"GET\",uri=\"/api/orders\",status=\"" + (index == 0 ? "200" : "503") + "\"";
      result.append("http_server_requests_seconds_count{").append(labels).append("} ").append(requestCounts[index]).append("\n");
      result.append("http_server_requests_seconds_sum{").append(labels).append("} ").append(requestSeconds[index]).append("\n");
      for (int i = 0; i < BUCKETS.length; i++)
        result.append("http_server_requests_seconds_bucket{").append(labels).append(",le=\"").append(BUCKETS[i]).append("\"} ").append(requestBuckets[index][i]).append("\n");
      result.append("http_server_requests_seconds_bucket{").append(labels).append(",le=\"+Inf\"} ").append(requestCounts[index]).append("\n");
    }
    return result.toString();
  }

  String metrics() {
    var memory = ManagementFactory.getMemoryMXBean().getHeapMemoryUsage();
    var threads = ManagementFactory.getThreadMXBean();
    String labels = "{application=\"oncall-demo-service\",environment=\"dev\"}";
    StringBuilder result = new StringBuilder();
    result.append("# TYPE jvm_memory_used_bytes gauge\n")
        .append("jvm_memory_used_bytes{application=\"oncall-demo-service\",environment=\"dev\",area=\"heap\"} ").append(memory.getUsed()).append("\n")
        .append("# TYPE jvm_threads_live_threads gauge\n")
        .append("jvm_threads_live_threads").append(labels).append(" ").append(threads.getThreadCount()).append("\n");
    if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
      double cpu = os.getProcessCpuLoad();
      if (Double.isFinite(cpu) && cpu >= 0 && cpu <= 1)
        result.append("# TYPE process_cpu_usage gauge\n").append("process_cpu_usage").append(labels).append(" ").append(cpu).append("\n");
    }
    return result.append(businessMetrics()).toString();
  }

  @Override public void close() { recover(); server.stop(0); requests.shutdownNow(); }

  public static void main(String[] args) throws Exception {
    int port = args.length == 0 ? 18081 : Integer.parseInt(args[0]);
    if (port < 1024 || port > 65535) throw new IllegalArgumentException("Invalid loopback port");
    MonitorDemo service = new MonitorDemo(port, System.getenv("DEMO_CONTROL_TOKEN"));
    Runtime.getRuntime().addShutdownHook(new Thread(service::close, "demo-shutdown"));
    service.start();
    System.out.println("演示服务已在127.0.0.1:" + port + "启动；指标来自真实JVM，控制接口仅供人工演示。");
  }
}
