package org.dicoogle.deid.ocr;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Tests the client against a fake server that follows the specification. */
class DeidServerClientTest {

  private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 1, 2, 3};

  private HttpServer server;
  private DeidServerClient client;
  private final AtomicReference<String> lastQuery = new AtomicReference<>();
  private volatile int status = 200;

  @BeforeEach
  void setUp() throws IOException {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        ex -> {
          lastQuery.set(ex.getRequestURI().getRawQuery());
          byte[] in = ex.getRequestBody().readAllBytes();
          String path = ex.getRequestURI().getPath();
          byte[] out;
          if (path.equals("/health")) {
            out = "{\"status\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(200, out.length);
          } else if (status == 204) {
            ex.sendResponseHeaders(204, -1);
            ex.close();
            return;
          } else if (status != 200) {
            out = "{\"error\":\"bad\"}".getBytes(StandardCharsets.UTF_8);
            ex.sendResponseHeaders(status, out.length);
          } else if (path.equals("/regions")) {
            out =
                "[{\"type\": \"rect\", \"x\": 10, \"y\": 4, \"width\": 200, \"height\": 50}]"
                    .getBytes(StandardCharsets.UTF_8);
            ex.getResponseHeaders().add("Content-Type", "application/json");
            ex.sendResponseHeaders(200, out.length);
          } else {
            out = in; // echo
            ex.sendResponseHeaders(200, out.length);
          }
          ex.getResponseBody().write(out);
          ex.close();
        });
    server.start();
    client =
        new DeidServerClient(
            URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/"),
            Duration.ofSeconds(5));
  }

  @AfterEach
  void tearDown() {
    server.stop(0);
  }

  @Test
  void imageEndpointsReturnBodyOn200() throws IOException {
    assertArrayEquals(PNG, client.deidentify(PNG, List.of()).orElseThrow());
    assertArrayEquals(PNG, client.overlay(PNG, null).orElseThrow());
    assertArrayEquals(PNG, client.mask(PNG, List.of()).orElseThrow());
  }

  @Test
  void noContentMeansNoPhi() throws IOException {
    status = 204;
    assertTrue(client.deidentify(PNG, List.of()).isEmpty());
    assertTrue(client.regions(PNG, List.of()).isEmpty());
  }

  @Test
  void regionsAreParsed() throws IOException {
    assertEquals(List.of(PhiRegion.rect(10, 4, 200, 50)), client.regions(PNG, List.of()));
  }

  @Test
  void phiTermsAreRepeatedQueryParameters() throws IOException {
    client.deidentify(PNG, List.of("Matthew", "Patrick", "Matthew", " ", "Doe^Jane"));
    assertEquals("phi=Matthew&phi=Patrick&phi=Doe%5EJane", lastQuery.get());
  }

  @Test
  void serverErrorsCarryTheStatus() {
    status = 400;
    var e =
        assertThrows(
            DeidServerClient.DeidServerException.class, () -> client.deidentify(PNG, List.of()));
    assertEquals(400, e.status());
  }

  @Test
  void healthAndUnreachable() {
    assertTrue(client.isHealthy());
    server.stop(0);
    assertFalse(client.isHealthy());
    var e =
        assertThrows(
            DeidServerClient.DeidServerException.class, () -> client.regions(PNG, List.of()));
    assertEquals(-1, e.status());
  }

  @Test
  void parsesRegionsJsonVariants() {
    assertEquals(List.of(), PhiRegion.parseArray(" [ ] "));
    assertEquals(
        List.of(PhiRegion.rect(1, 2, 3, 4), PhiRegion.rect(5, 6, 7, 8)),
        PhiRegion.parseArray(
            "[{\"x\":1,\"y\":2,\"width\":3,\"height\":4},"
                + "{\"height\":8,\"type\":\"rect\",\"width\":7,\"y\":6,\"x\":5.0}]"));
    assertThrows(
        IllegalArgumentException.class,
        () -> PhiRegion.parseArray("[{\"type\":\"circle\",\"x\":1,\"y\":2,\"r\":3}]"));
    assertThrows(IllegalArgumentException.class, () -> PhiRegion.parseArray("[{\"x\":1}"));
  }
}
