package org.dicoogle.deid.ocr;

import java.io.IOException;
import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import org.dicoogle.sdk.PluginMetadata;
import org.dicoogle.sdk.service.ServicePlugin;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Service plugin that removes text burned into image pixels with OCR (Tesseract).
 *
 * <p>The OCR runs in a Python server that implements the "Image deidentification server"
 * specification (1.2.0). In MANAGED mode this plugin starts that server as a child process on
 * {@link #start()} and stops it on {@link #stop()}; if the process dies it is restarted on the next
 * request. In EXTERNAL mode the plugin only connects to the configured URL.
 *
 * <p>A failure to start the server does not stop Dicoogle: the plugin stays registered, reports the
 * error in {@link #status()} and the endpoints answer 503 until the server becomes available.
 */
public class DeidOcrPlugin implements ServicePlugin {

  private static final Logger LOGGER = LoggerFactory.getLogger(DeidOcrPlugin.class);
  private static final PluginMetadata METADATA =
      new PluginMetadata("deid-ocr", "OCR Pixel De-identification", "0.1.0", "service");

  private final DeidOcrProperties properties;
  private final PythonServerProcess process;
  private volatile DeidServerClient client;
  private volatile String lastError;
  private volatile Instant lastFailure = Instant.EPOCH;

  public DeidOcrPlugin(DeidOcrProperties properties) {
    this(
        properties,
        properties.getMode() == DeidOcrProperties.Mode.MANAGED
            ? new PythonServerProcess(properties)
            : null);
  }

  DeidOcrPlugin(DeidOcrProperties properties, PythonServerProcess process) {
    this.properties = properties;
    this.process = process;
  }

  @Override
  public PluginMetadata metadata() {
    return METADATA;
  }

  @Override
  public void start() {
    try {
      connect();
    } catch (IOException | RuntimeException e) {
      lastError = e.getMessage();
      lastFailure = Instant.now();
      LOGGER.error("OCR de-identification server unavailable: {}", e.getMessage());
    }
  }

  @Override
  public void stop() {
    if (process != null) {
      process.stop();
    }
    client = null;
  }

  /**
   * Client for the de-identification server; restarts the managed process if it has died. After a
   * failed start, new attempts wait 10 seconds so that a broken setup does not spawn a process per
   * request.
   *
   * @throws IOException if the server is not available
   */
  public DeidServerClient client() throws IOException {
    DeidServerClient c = client;
    if (c != null && (process == null || process.isAlive())) {
      return c;
    }
    synchronized (this) {
      if (client != null && (process == null || process.isAlive())) {
        return client;
      }
      if (Instant.now().isBefore(lastFailure.plusSeconds(10))) {
        throw new IOException(
            "OCR de-identification server unavailable"
                + (lastError == null ? "" : ": " + lastError));
      }
      LOGGER.warn("OCR de-identification server is not running; starting it");
      try {
        return connect();
      } catch (IOException | RuntimeException e) {
        lastError = e.getMessage();
        lastFailure = Instant.now();
        throw e instanceof IOException io ? io : new IOException(e.getMessage(), e);
      }
    }
  }

  private synchronized DeidServerClient connect() throws IOException {
    URI base;
    if (process != null) {
      base = process.start();
    } else {
      if (properties.getUrl() == null || properties.getUrl().isBlank()) {
        throw new IOException("app.deid.ocr.url is required in EXTERNAL mode");
      }
      base = URI.create(properties.getUrl());
    }
    DeidServerClient c = new DeidServerClient(base, properties.getRequestTimeout());
    if (process == null && !c.isHealthy()) {
      // External servers that follow the specification strictly may not have /health.
      LOGGER.warn("No /health answer from {}; will try to use it anyway", base);
    }
    client = c;
    lastError = null;
    return c;
  }

  public DeidOcrProperties properties() {
    return properties;
  }

  public Map<String, Object> status() {
    DeidServerClient c = client;
    Map<String, Object> s = new LinkedHashMap<>();
    s.put("plugin", METADATA.id());
    s.put("version", METADATA.version());
    s.put("specVersion", "1.2.0");
    s.put("mode", properties.getMode().name());
    s.put("url", c == null ? null : c.baseUri().toString());
    s.put("processAlive", process == null ? null : process.isAlive());
    s.put("healthy", c != null && c.isHealthy());
    s.put("lastError", lastError);
    return s;
  }
}
