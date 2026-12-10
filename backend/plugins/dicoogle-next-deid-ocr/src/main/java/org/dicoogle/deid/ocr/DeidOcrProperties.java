package org.dicoogle.deid.ocr;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Configuration of the OCR pixel de-identification plugin ({@code app.deid.ocr.*}).
 *
 * <p>In {@link Mode#MANAGED} mode (default) the plugin launches the bundled Python server itself,
 * bound to {@link #getHost()} on a free port (or {@link #getPort()} if set), using the Python
 * interpreter of a virtual environment. In {@link Mode#EXTERNAL} mode it talks to an already
 * running server implementing the same specification, at {@link #getUrl()}.
 */
@ConfigurationProperties(prefix = "app.deid.ocr")
public class DeidOcrProperties {

  public enum Mode {
    MANAGED,
    EXTERNAL
  }

  private boolean enabled = false;
  private Mode mode = Mode.MANAGED;

  /** Base URL of an external de-identification server (EXTERNAL mode), e.g. http://org:3080. */
  private String url = "";

  /**
   * Python interpreter. Empty: {@code <work-dir>/venv/bin/python} (or {@code
   * venv\Scripts\python.exe}) if it exists, otherwise {@code python3}.
   */
  private String python = "";

  /** Working directory: holds the virtual environment and the extracted Python scripts. */
  private String workDir = "./data/deid-ocr";

  /** Folder with deid_server.py. Empty: extract the scripts bundled in the jar to work-dir. */
  private String scriptDir = "";

  private String host = "127.0.0.1";

  /** Port for the managed server; 0 picks a free port. */
  private int port = 0;

  private Duration startupTimeout = Duration.ofSeconds(60);
  private Duration requestTimeout = Duration.ofSeconds(180);

  /** Minimum OCR confidence (0 to 100). */
  private double conf = 50;

  /** Minimum OCR confidence for words that look like one of the given PHI terms. */
  private double phiConf = 20;

  /** Maximum number of images in OCR at the same time (0: half of the CPUs). */
  private int workers = 0;

  /** Multi-frame instances: number of frames sampled to find the text (applied to all). */
  private int sampleFrames = 5;

  /** Multi-frame instances: run OCR on every frame instead of sampling. */
  private boolean perFrame = false;

  /** Add PatientName, PatientID, AccessionNumber, ... from the header as PHI terms. */
  private boolean phiFromHeader = true;

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public Mode getMode() {
    return mode;
  }

  public void setMode(Mode mode) {
    this.mode = mode;
  }

  public String getUrl() {
    return url;
  }

  public void setUrl(String url) {
    this.url = url;
  }

  public String getPython() {
    return python;
  }

  public void setPython(String python) {
    this.python = python;
  }

  public String getWorkDir() {
    return workDir;
  }

  public void setWorkDir(String workDir) {
    this.workDir = workDir;
  }

  public String getScriptDir() {
    return scriptDir;
  }

  public void setScriptDir(String scriptDir) {
    this.scriptDir = scriptDir;
  }

  public String getHost() {
    return host;
  }

  public void setHost(String host) {
    this.host = host;
  }

  public int getPort() {
    return port;
  }

  public void setPort(int port) {
    this.port = port;
  }

  public Duration getStartupTimeout() {
    return startupTimeout;
  }

  public void setStartupTimeout(Duration startupTimeout) {
    this.startupTimeout = startupTimeout;
  }

  public Duration getRequestTimeout() {
    return requestTimeout;
  }

  public void setRequestTimeout(Duration requestTimeout) {
    this.requestTimeout = requestTimeout;
  }

  public double getConf() {
    return conf;
  }

  public void setConf(double conf) {
    this.conf = conf;
  }

  public double getPhiConf() {
    return phiConf;
  }

  public void setPhiConf(double phiConf) {
    this.phiConf = phiConf;
  }

  public int getWorkers() {
    return workers;
  }

  public void setWorkers(int workers) {
    this.workers = workers;
  }

  public int getSampleFrames() {
    return sampleFrames;
  }

  public void setSampleFrames(int sampleFrames) {
    this.sampleFrames = sampleFrames;
  }

  public boolean isPerFrame() {
    return perFrame;
  }

  public void setPerFrame(boolean perFrame) {
    this.perFrame = perFrame;
  }

  public boolean isPhiFromHeader() {
    return phiFromHeader;
  }

  public void setPhiFromHeader(boolean phiFromHeader) {
    this.phiFromHeader = phiFromHeader;
  }
}
