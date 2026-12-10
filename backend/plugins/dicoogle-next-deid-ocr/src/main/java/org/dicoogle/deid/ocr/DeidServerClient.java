package org.dicoogle.deid.ocr;

import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.stream.Collectors;

/**
 * Client for an image de-identification server (specification "Image deidentification server",
 * version 1.2.0). Uses only the JDK HTTP client.
 *
 * <p>Image endpoints return {@link Optional#empty()} on {@code 204 No Content}, which the
 * specification defines as "no PHI found, the image needs no changes".
 */
public class DeidServerClient {

  /** The endpoints defined by the specification. */
  public enum Endpoint {
    DEIDENTIFY("/deidentify"),
    OVERLAY("/overlay"),
    MASK("/mask"),
    REGIONS("/regions");

    private final String path;

    Endpoint(String path) {
      this.path = path;
    }

    public String path() {
      return path;
    }

    public static Endpoint parse(String name) {
      for (Endpoint e : values()) {
        if (e.name().equalsIgnoreCase(name)) {
          return e;
        }
      }
      throw new IllegalArgumentException("Unknown endpoint: " + name);
    }
  }

  /** Failure reported by, or while talking to, the de-identification server. */
  public static class DeidServerException extends IOException {
    private final int status;

    public DeidServerException(int status, String message) {
      super(message);
      this.status = status;
    }

    public DeidServerException(String message, Throwable cause) {
      super(message, cause);
      this.status = -1;
    }

    /** HTTP status from the server, or -1 if there was no response. */
    public int status() {
      return status;
    }
  }

  private final URI baseUri;
  private final HttpClient http;
  private final Duration requestTimeout;

  public DeidServerClient(URI baseUri, Duration requestTimeout) {
    String s = baseUri.toString();
    this.baseUri = URI.create(s.endsWith("/") ? s.substring(0, s.length() - 1) : s);
    this.requestTimeout = requestTimeout;
    this.http =
        HttpClient.newBuilder()
            .connectTimeout(Duration.ofSeconds(5))
            .version(HttpClient.Version.HTTP_1_1)
            .proxy(HttpClient.Builder.NO_PROXY)
            .build();
  }

  public URI baseUri() {
    return baseUri;
  }

  /** {@code POST /deidentify}: the image without PHI, or empty if no PHI was found. */
  public Optional<byte[]> deidentify(byte[] png, List<String> phi) throws IOException {
    return image(Endpoint.DEIDENTIFY, png, phi);
  }

  /** {@code POST /overlay}: transparent overlay, opaque over PHI, or empty if none was found. */
  public Optional<byte[]> overlay(byte[] png, List<String> phi) throws IOException {
    return image(Endpoint.OVERLAY, png, phi);
  }

  /** {@code POST /mask}: binary mask (0 = hide), or empty if no PHI was found. */
  public Optional<byte[]> mask(byte[] png, List<String> phi) throws IOException {
    return image(Endpoint.MASK, png, phi);
  }

  /** {@code POST /regions}: rectangles to hide; empty list if no PHI was found. */
  public List<PhiRegion> regions(byte[] png, List<String> phi) throws IOException {
    HttpResponse<byte[]> r = post(Endpoint.REGIONS, png, phi);
    if (r.statusCode() == 204) {
      return List.of();
    }
    if (r.statusCode() != 200) {
      throw failure(r);
    }
    try {
      return PhiRegion.parseArray(new String(r.body(), StandardCharsets.UTF_8));
    } catch (IllegalArgumentException e) {
      throw new DeidServerException(502, "Invalid /regions response: " + e.getMessage());
    }
  }

  /** Calls an image endpoint ({@code deidentify}, {@code overlay} or {@code mask}). */
  public Optional<byte[]> image(Endpoint endpoint, byte[] png, List<String> phi)
      throws IOException {
    if (endpoint == Endpoint.REGIONS) {
      throw new IllegalArgumentException("/regions does not return an image");
    }
    HttpResponse<byte[]> r = post(endpoint, png, phi);
    if (r.statusCode() == 204) {
      return Optional.empty();
    }
    if (r.statusCode() != 200) {
      throw failure(r);
    }
    return Optional.of(r.body());
  }

  /** {@code GET /health} (not part of the specification; answered by the bundled server). */
  public boolean isHealthy() {
    try {
      HttpRequest req =
          HttpRequest.newBuilder(URI.create(baseUri + "/health"))
              .timeout(Duration.ofSeconds(3))
              .GET()
              .build();
      return http.send(req, HttpResponse.BodyHandlers.discarding()).statusCode() == 200;
    } catch (IOException e) {
      return false;
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      return false;
    }
  }

  private HttpResponse<byte[]> post(Endpoint endpoint, byte[] png, List<String> phi)
      throws IOException {
    if (png == null || png.length == 0) {
      throw new DeidServerException(400, "Empty image");
    }
    HttpRequest req =
        HttpRequest.newBuilder(URI.create(baseUri + endpoint.path() + query(phi)))
            .timeout(requestTimeout)
            .header("Content-Type", "image/png")
            .POST(HttpRequest.BodyPublishers.ofByteArray(png))
            .build();
    try {
      return http.send(req, HttpResponse.BodyHandlers.ofByteArray());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new DeidServerException("Interrupted while waiting for the deidentification server", e);
    } catch (IOException e) {
      throw new DeidServerException(
          "Deidentification server unreachable at " + baseUri + ": " + e.getMessage(), e);
    }
  }

  static String query(List<String> phi) {
    if (phi == null || phi.isEmpty()) {
      return "";
    }
    String q =
        phi.stream()
            .filter(t -> t != null && !t.isBlank())
            .distinct()
            .map(t -> "phi=" + URLEncoder.encode(t.strip(), StandardCharsets.UTF_8))
            .collect(Collectors.joining("&"));
    return q.isEmpty() ? "" : "?" + q;
  }

  private static DeidServerException failure(HttpResponse<byte[]> r) {
    String body = new String(r.body(), StandardCharsets.UTF_8);
    if (body.length() > 300) {
      body = body.substring(0, 300) + "...";
    }
    return new DeidServerException(
        r.statusCode(), "Deidentification server answered " + r.statusCode() + ": " + body);
  }
}
