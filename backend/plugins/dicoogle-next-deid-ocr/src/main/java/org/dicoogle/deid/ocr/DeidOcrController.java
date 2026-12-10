package org.dicoogle.deid.ocr;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.VR;
import org.dicoogle.core.query.QueryRouter;
import org.dicoogle.core.storage.StorageRouter;
import org.dicoogle.sdk.query.QueryRetrieveLevel;
import org.dicoogle.sdk.query.QueryService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

/**
 * REST endpoints of the OCR de-identification plugin (under the backend's {@code /api} context).
 *
 * <ul>
 *   <li>{@code GET /deid/status}: plugin and Python server status.
 *   <li>{@code POST /deid/{deidentify|overlay|mask|regions}}: the specification's endpoints,
 *       proxied to the Python server (PNG body, optional repeated {@code phi}).
 *   <li>{@code GET /deid/instance/regions?uid=}: regions with burned-in text in a stored instance.
 *   <li>{@code GET /deid/instance/clean?uid=}: a copy of a stored instance with the burned-in text
 *       removed ({@code application/dicom}), or 204 if no text was found. The stored instance is
 *       not modified.
 * </ul>
 */
@RestController
@RequestMapping("/deid")
@ConditionalOnProperty(prefix = "app.deid.ocr", name = "enabled", havingValue = "true")
public class DeidOcrController {

  private static final Logger LOGGER = LoggerFactory.getLogger(DeidOcrController.class);
  private static final MediaType APPLICATION_DICOM = MediaType.parseMediaType("application/dicom");

  private final DeidOcrPlugin plugin;
  private final QueryRouter queryRouter;
  private final StorageRouter storageRouter;

  public DeidOcrController(
      DeidOcrPlugin plugin, QueryRouter queryRouter, StorageRouter storageRouter) {
    this.plugin = plugin;
    this.queryRouter = queryRouter;
    this.storageRouter = storageRouter;
  }

  @GetMapping(value = "/status", produces = MediaType.APPLICATION_JSON_VALUE)
  public Map<String, Object> status() {
    return plugin.status();
  }

  // ------------------------------------------------------------ specification proxy
  @PostMapping("/{endpoint}")
  public ResponseEntity<?> proxy(
      @PathVariable("endpoint") String endpoint,
      @RequestBody byte[] image,
      @RequestParam(value = "phi", required = false) List<String> phi) {
    DeidServerClient.Endpoint ep;
    try {
      ep = DeidServerClient.Endpoint.parse(endpoint);
    } catch (IllegalArgumentException e) {
      throw new ResponseStatusException(HttpStatus.NOT_FOUND, e.getMessage());
    }
    try {
      DeidServerClient client = plugin.client();
      if (ep == DeidServerClient.Endpoint.REGIONS) {
        return ResponseEntity.ok()
            .contentType(MediaType.APPLICATION_JSON)
            .body(client.regions(image, phi));
      }
      return client
          .image(ep, image, phi)
          .<ResponseEntity<?>>map(
              png -> ResponseEntity.ok().contentType(MediaType.IMAGE_PNG).body(png))
          .orElseGet(() -> ResponseEntity.noContent().build());
    } catch (IOException e) {
      throw toHttp(e);
    }
  }

  // -------------------------------------------------------------- stored instances
  @GetMapping(value = "/instance/regions", produces = MediaType.APPLICATION_JSON_VALUE)
  public Map<String, Object> instanceRegions(
      @RequestParam("uid") String sopInstanceUid,
      @RequestParam(value = "provider", required = false) String provider,
      @RequestParam(value = "perFrame", required = false) Boolean perFrame,
      @RequestParam(value = "phiFromHeader", required = false) Boolean phiFromHeader,
      @RequestParam(value = "phi", required = false) List<String> phi) {
    DeidOcrProperties props = plugin.properties();
    try {
      DicomPixelDeidentifier deid = new DicomPixelDeidentifier(plugin.client());
      DicomPixelDeidentifier.Instance instance = load(sopInstanceUid, provider);
      boolean every = perFrame != null ? perFrame : props.isPerFrame();
      List<Integer> frames =
          DicomPixelDeidentifier.framesToAnalyse(
              instance.pixels().frames(), props.getSampleFrames(), every);
      Map<Integer, List<PhiRegion>> found =
          deid.findRegions(instance, frames, terms(instance, phi, phiFromHeader));
      Map<String, Object> out = new LinkedHashMap<>();
      out.put("sopInstanceUid", sopInstanceUid);
      out.put("frames", instance.pixels().frames());
      out.put("analysedFrames", frames);
      Map<String, List<PhiRegion>> byFrame = new LinkedHashMap<>();
      found.forEach((f, r) -> byFrame.put(Integer.toString(f), r));
      out.put("regions", byFrame);
      return out;
    } catch (PixelFrames.UnsupportedPixelDataException e) {
      throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, e.getMessage());
    } catch (IOException e) {
      throw toHttp(e);
    }
  }

  @GetMapping("/instance/clean")
  public ResponseEntity<byte[]> instanceClean(
      @RequestParam("uid") String sopInstanceUid,
      @RequestParam(value = "provider", required = false) String provider,
      @RequestParam(value = "perFrame", required = false) Boolean perFrame,
      @RequestParam(value = "phiFromHeader", required = false) Boolean phiFromHeader,
      @RequestParam(value = "phi", required = false) List<String> phi) {
    DeidOcrProperties props = plugin.properties();
    try {
      DicomPixelDeidentifier deid = new DicomPixelDeidentifier(plugin.client());
      DicomPixelDeidentifier.Instance instance = load(sopInstanceUid, provider);
      DicomPixelDeidentifier.Result result =
          deid.deidentify(
              instance,
              terms(instance, phi, phiFromHeader),
              props.getSampleFrames(),
              perFrame != null ? perFrame : props.isPerFrame());
      int regions = result.regionsByFrame().values().stream().mapToInt(List::size).sum();
      LOGGER.info(
          "deid/instance/clean uid={}: {} region(s) in {} analysed frame(s), {} pixels filled",
          sopInstanceUid,
          regions,
          result.analysedFrames().size(),
          result.pixelsFilled());
      if (!result.phiFound()) {
        return ResponseEntity.noContent().header("X-Deid-Regions", "0").build();
      }
      return ResponseEntity.ok()
          .contentType(APPLICATION_DICOM)
          .header("X-Deid-Regions", Integer.toString(regions))
          .header("X-Deid-Pixels-Filled", Long.toString(result.pixelsFilled()))
          .header(
              HttpHeaders.CONTENT_DISPOSITION,
              "attachment; filename=\""
                  + sopInstanceUid.replaceAll("[^0-9A-Za-z.]", "_")
                  + "_clean.dcm\"")
          .body(result.cleanedDicom());
    } catch (PixelFrames.UnsupportedPixelDataException e) {
      throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, e.getMessage());
    } catch (IOException e) {
      throw toHttp(e);
    }
  }

  private List<String> terms(
      DicomPixelDeidentifier.Instance instance, List<String> phi, Boolean phiFromHeader) {
    List<String> out = new ArrayList<>(phi == null ? List.of() : phi);
    boolean fromHeader =
        phiFromHeader != null ? phiFromHeader : plugin.properties().isPhiFromHeader();
    if (fromHeader) {
      out.addAll(DicomPixelDeidentifier.headerPhi(instance.dataset()));
    }
    return out;
  }

  private DicomPixelDeidentifier.Instance load(String sopInstanceUid, String provider) {
    URI uri = locate(sopInstanceUid, provider);
    try (InputStream in = storageRouter.requireReadable(uri.getScheme()).openForRead(uri)) {
      return DicomPixelDeidentifier.read(in);
    } catch (IOException e) {
      LOGGER.error("deid: failed to read instance {} from {}", sopInstanceUid, uri, e);
      throw new ResponseStatusException(
          HttpStatus.INTERNAL_SERVER_ERROR, "Failed to read the DICOM instance from storage");
    }
  }

  private URI locate(String sopInstanceUid, String provider) {
    Attributes keys = new Attributes();
    keys.setString(Tag.QueryRetrieveLevel, VR.CS, QueryRetrieveLevel.IMAGE.name());
    keys.setString(Tag.SOPInstanceUID, VR.UI, sopInstanceUid);
    QueryService.QueryRequest request =
        new QueryService.QueryRequest(
            QueryService.InformationModel.STUDY_ROOT,
            QueryRetrieveLevel.IMAGE,
            "DICOOGLE",
            "DICOOGLE",
            0,
            keys,
            null,
            Map.of(),
            false,
            false,
            () -> false,
            null);
    List<QueryService.QueryResult> results =
        provider != null && !provider.isBlank()
            ? queryRouter.query(request, List.of(provider))
            : queryRouter.queryAll(request);
    return results.stream()
        .map(QueryService.QueryResult::storageUri)
        .filter(u -> u != null)
        .findFirst()
        .orElseThrow(
            () ->
                new ResponseStatusException(
                    HttpStatus.NOT_FOUND,
                    "No instance found with SOPInstanceUID: " + sopInstanceUid));
  }

  private static ResponseStatusException toHttp(IOException e) {
    if (e instanceof DeidServerClient.DeidServerException d
        && d.status() >= 400
        && d.status() < 500) {
      return new ResponseStatusException(HttpStatus.BAD_REQUEST, d.getMessage());
    }
    if (e instanceof DeidServerClient.DeidServerException d && d.status() >= 500) {
      return new ResponseStatusException(HttpStatus.BAD_GATEWAY, d.getMessage());
    }
    LOGGER.warn("OCR de-identification unavailable: {}", e.getMessage());
    return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, e.getMessage());
  }
}
