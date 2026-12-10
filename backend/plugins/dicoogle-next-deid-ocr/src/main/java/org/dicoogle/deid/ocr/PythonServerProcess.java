package org.dicoogle.deid.ocr;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Launches and supervises the bundled Python de-identification server ({@code deid_server.py}) as a
 * child process of Dicoogle.
 *
 * <p>The Python scripts are packaged inside the plugin jar and extracted to {@code
 * <work-dir>/python} on start, unless {@code script-dir} points at a checkout. The interpreter is
 * taken from {@code python}, or from the virtual environment {@code <work-dir>/venv} created by
 * {@code setup_venv.sh}, falling back to {@code python3} on the PATH. The process output is
 * forwarded to this class's logger.
 */
public class PythonServerProcess {

  private static final Logger LOGGER = LoggerFactory.getLogger(PythonServerProcess.class);

  /** Files bundled under {@code deid-ocr/} in the jar. */
  static final List<String> BUNDLED_FILES =
      List.of("deid_server.py", "deid_core.py", "pngio.py", "requirements.txt", "setup_venv.sh");

  private final DeidOcrProperties properties;
  private Process process;
  private URI baseUri;

  public PythonServerProcess(DeidOcrProperties properties) {
    this.properties = properties;
  }

  /** Starts the server and waits until {@code /health} answers. Returns its base URI. */
  public synchronized URI start() throws IOException {
    if (isAlive()) {
      return baseUri;
    }
    Path workDir = Path.of(properties.getWorkDir()).toAbsolutePath().normalize();
    Path scriptDir = resolveScriptDir(workDir);
    String python = resolvePython(workDir);
    int port = properties.getPort() > 0 ? properties.getPort() : freePort(properties.getHost());

    List<String> cmd = new ArrayList<>();
    cmd.add(python);
    cmd.add("-u");
    cmd.add(scriptDir.resolve("deid_server.py").toString());
    cmd.add("--host");
    cmd.add(properties.getHost());
    cmd.add("--port");
    cmd.add(Integer.toString(port));
    cmd.add("--conf");
    cmd.add(Double.toString(properties.getConf()));
    cmd.add("--phi-conf");
    cmd.add(Double.toString(properties.getPhiConf()));
    if (properties.getWorkers() > 0) {
      cmd.add("--workers");
      cmd.add(Integer.toString(properties.getWorkers()));
    }

    LOGGER.info("Starting deidentification server: {}", String.join(" ", cmd));
    ProcessBuilder pb = new ProcessBuilder(cmd).directory(scriptDir.toFile());
    pb.redirectErrorStream(true);
    pb.environment().put("PYTHONUNBUFFERED", "1");
    pb.environment().put("PYTHONIOENCODING", "utf-8");
    try {
      process = pb.start();
    } catch (IOException e) {
      throw new IOException(
          "Could not run '"
              + python
              + "'. Create the Python environment with setup_venv.sh or set app.deid.ocr.python",
          e);
    }
    pump(process.getInputStream());

    String host = properties.getHost();
    if ("0.0.0.0".equals(host) || "::".equals(host)) {
      host = "127.0.0.1";
    }
    baseUri = URI.create("http://" + (host.contains(":") ? "[" + host + "]" : host) + ":" + port);
    waitUntilHealthy(new DeidServerClient(baseUri, Duration.ofSeconds(5)));
    LOGGER.info("Deidentification server ready at {}", baseUri);
    return baseUri;
  }

  public synchronized boolean isAlive() {
    return process != null && process.isAlive();
  }

  public synchronized URI baseUri() {
    return baseUri;
  }

  public synchronized void stop() {
    if (process == null) {
      return;
    }
    process.destroy();
    try {
      if (!process.waitFor(5, TimeUnit.SECONDS)) {
        process.destroyForcibly();
        process.waitFor(5, TimeUnit.SECONDS);
      }
    } catch (InterruptedException e) {
      process.destroyForcibly();
      Thread.currentThread().interrupt();
    }
    LOGGER.info("Deidentification server stopped");
    process = null;
  }

  private void waitUntilHealthy(DeidServerClient client) throws IOException {
    long deadline = System.nanoTime() + properties.getStartupTimeout().toNanos();
    while (System.nanoTime() < deadline) {
      if (!process.isAlive()) {
        int code = process.exitValue();
        process = null;
        throw new IOException(
            "Deidentification server exited with code "
                + code
                + " (see the log above: missing tesseract or Python packages?)");
      }
      if (client.isHealthy()) {
        return;
      }
      try {
        Thread.sleep(250);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        stop();
        throw new IOException("Interrupted while starting the deidentification server", e);
      }
    }
    stop();
    throw new IOException(
        "Deidentification server did not answer within " + properties.getStartupTimeout());
  }

  Path resolveScriptDir(Path workDir) throws IOException {
    if (properties.getScriptDir() != null && !properties.getScriptDir().isBlank()) {
      Path dir = Path.of(properties.getScriptDir()).toAbsolutePath().normalize();
      if (!Files.isRegularFile(dir.resolve("deid_server.py"))) {
        throw new IOException("deid_server.py not found in app.deid.ocr.script-dir=" + dir);
      }
      return dir;
    }
    Path dir = workDir.resolve("python");
    Files.createDirectories(dir);
    for (String name : BUNDLED_FILES) {
      try (InputStream in = PythonServerProcess.class.getResourceAsStream("/deid-ocr/" + name)) {
        if (in == null) {
          throw new IOException("Bundled script missing from the plugin jar: deid-ocr/" + name);
        }
        Files.copy(in, dir.resolve(name), StandardCopyOption.REPLACE_EXISTING);
      }
    }
    return dir;
  }

  String resolvePython(Path workDir) {
    if (properties.getPython() != null && !properties.getPython().isBlank()) {
      return properties.getPython();
    }
    boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).contains("win");
    Path venv = workDir.resolve("venv");
    Path candidate =
        windows
            ? venv.resolve("Scripts").resolve("python.exe")
            : venv.resolve("bin").resolve("python");
    if (Files.isExecutable(candidate)) {
      return candidate.toString();
    }
    LOGGER.warn(
        "No virtual environment at {}; using the system Python. Run setup_venv.sh to create it.",
        venv);
    return windows ? "python" : "python3";
  }

  private static int freePort(String host) throws IOException {
    try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName(host))) {
      s.setReuseAddress(true);
      return s.getLocalPort();
    }
  }

  private static void pump(InputStream in) {
    Thread t =
        new Thread(
            () -> {
              try (BufferedReader r =
                  new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
                String line;
                while ((line = r.readLine()) != null) {
                  LOGGER.info("[python] {}", line);
                }
              } catch (IOException ignored) {
                // process ended
              }
            },
            "deid-ocr-python-log");
    t.setDaemon(true);
    t.start();
  }
}
