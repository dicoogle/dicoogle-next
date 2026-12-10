package org.dicoogle.deid.ocr;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.io.DicomInputStream;
import org.dcm4che3.io.DicomOutputStream;
import org.dcm4che3.util.UIDUtils;

/**
 * Removes burned-in text from the pixel data of a DICOM instance using a de-identification server.
 *
 * <p>Each analysed frame is sent to {@code POST /regions} as PNG (16-bit grayscale, 8-bit grayscale
 * or 8-bit RGB), and the returned rectangles are filled directly in the native pixel data with the
 * median of the surrounding pixels, so bit depth, signedness and all other attributes are kept. For
 * multi-frame instances a sample of frames is analysed and the union of the regions is applied to
 * every frame (burned-in text is usually fixed), unless {@code perFrame} is set.
 *
 * <p>Only the pixels are treated: the header (PatientName, PatientID, dates, ...) is not
 * de-identified. The output gets new SOP Instance and Series Instance UIDs and a De-identification
 * Method entry. Only native (uncompressed) little-endian transfer syntaxes are supported.
 */
public class DicomPixelDeidentifier {

  static final String METHOD = "Burned-in text removed by OCR (dicoogle-next-deid-ocr)";
  private static final int RING = 6;

  private static final int[] PHI_TAGS = {
    Tag.PatientName,
    Tag.PatientID,
    Tag.OtherPatientIDs,
    Tag.PatientBirthDate,
    Tag.AccessionNumber,
    Tag.StudyDate,
    Tag.StudyID,
    Tag.InstitutionName,
    Tag.ReferringPhysicianName,
    Tag.PerformingPhysicianName,
    Tag.OperatorsName
  };

  private final DeidServerClient client;

  public DicomPixelDeidentifier(DeidServerClient client) {
    this.client = client;
  }

  /** A parsed instance with its pixel data. */
  public record Instance(Attributes dataset, String transferSyntax, PixelFrames pixels) {}

  /** What was found and, if anything was found, the cleaned instance. */
  public record Result(
      Map<Integer, List<PhiRegion>> regionsByFrame,
      List<Integer> analysedFrames,
      long pixelsFilled,
      byte[] cleanedDicom) {

    public boolean phiFound() {
      return cleanedDicom != null;
    }
  }

  public static Instance read(InputStream in) throws IOException {
    try (DicomInputStream dis = new DicomInputStream(in)) {
      dis.readFileMetaInformation();
      String ts = dis.getTransferSyntax();
      if (!UID.ExplicitVRLittleEndian.equals(ts) && !UID.ImplicitVRLittleEndian.equals(ts)) {
        throw new PixelFrames.UnsupportedPixelDataException(
            "Transfer syntax "
                + ts
                + " is not supported: only uncompressed little-endian instances can be cleaned");
      }
      Attributes ds = dis.readDataset();
      Object pixelData = ds.getValue(Tag.PixelData);
      if (!(pixelData instanceof byte[] bytes)) {
        throw new PixelFrames.UnsupportedPixelDataException(
            pixelData == null ? "Instance has no pixel data" : "Unsupported pixel data encoding");
      }
      PixelFrames pixels =
          new PixelFrames(
              ds.getInt(Tag.Rows, 0),
              ds.getInt(Tag.Columns, 0),
              Math.max(ds.getInt(Tag.NumberOfFrames, 1), 1),
              ds.getInt(Tag.SamplesPerPixel, 1),
              ds.getInt(Tag.BitsAllocated, 0),
              ds.getInt(Tag.BitsStored, ds.getInt(Tag.BitsAllocated, 0)),
              ds.getInt(Tag.PixelRepresentation, 0) == 1,
              ds.getInt(Tag.PlanarConfiguration, 0),
              bytes);
      return new Instance(ds, ts, pixels);
    }
  }

  /** PHI terms taken from the header, to help the OCR (passed as the {@code phi} parameter). */
  public static List<String> headerPhi(Attributes ds) {
    Set<String> terms = new LinkedHashSet<>();
    for (int tag : PHI_TAGS) {
      String[] values = ds.getStrings(tag);
      if (values == null) {
        continue;
      }
      for (String v : values) {
        if (v == null || v.isBlank()) {
          continue;
        }
        for (String part : v.split("[\\^=]")) {
          if (part.strip().length() >= 2) {
            terms.add(part.strip());
          }
        }
      }
    }
    return new ArrayList<>(terms);
  }

  /** Frames analysed: all of them, or {@code sample} spread evenly (first and last included). */
  public static List<Integer> framesToAnalyse(int frames, int sample, boolean perFrame) {
    TreeSet<Integer> out = new TreeSet<>();
    if (perFrame || sample >= frames) {
      for (int i = 0; i < frames; i++) {
        out.add(i);
      }
    } else if (sample <= 1) {
      out.add(0);
    } else {
      for (int k = 0; k < sample; k++) {
        out.add((int) Math.round(k * (frames - 1) / (double) (sample - 1)));
      }
    }
    return new ArrayList<>(out);
  }

  /** Finds the regions with PHI in the analysed frames, without changing anything. */
  public Map<Integer, List<PhiRegion>> findRegions(
      Instance instance, List<Integer> frames, List<String> phi) throws IOException {
    Map<Integer, List<PhiRegion>> found = new LinkedHashMap<>();
    for (int f : frames) {
      found.put(f, client.regions(instance.pixels().toPng(f), phi));
    }
    return found;
  }

  /**
   * Finds and removes burned-in text. When nothing is found, {@link Result#cleanedDicom()} is null
   * (mirroring the specification's 204 "no changes needed").
   */
  public Result deidentify(Instance instance, List<String> phi, int sampleFrames, boolean perFrame)
      throws IOException {
    PixelFrames pixels = instance.pixels();
    List<Integer> analysed = framesToAnalyse(pixels.frames(), sampleFrames, perFrame);
    Map<Integer, List<PhiRegion>> found = findRegions(instance, analysed, phi);

    long filled = 0;
    if (perFrame) {
      for (var e : found.entrySet()) {
        filled += pixels.fill(e.getKey(), e.getValue(), RING);
      }
    } else {
      Set<PhiRegion> union = new LinkedHashSet<>();
      found.values().forEach(union::addAll);
      if (!union.isEmpty()) {
        for (int f = 0; f < pixels.frames(); f++) {
          filled += pixels.fill(f, List.copyOf(union), RING);
        }
      }
    }
    if (filled == 0) {
      return new Result(found, analysed, 0, null);
    }
    return new Result(found, analysed, filled, write(instance));
  }

  private static byte[] write(Instance instance) throws IOException {
    Attributes ds = instance.dataset();
    PixelFrames pixels = instance.pixels();
    ds.setBytes(Tag.PixelData, pixels.bitsAllocated() == 16 ? VR.OW : VR.OB, pixels.data());
    ds.setString(Tag.SOPInstanceUID, VR.UI, UIDUtils.createUID());
    ds.setString(Tag.SeriesInstanceUID, VR.UI, UIDUtils.createUID());
    String[] old = ds.getStrings(Tag.DeidentificationMethod);
    List<String> methods = new ArrayList<>(old == null ? List.of() : List.of(old));
    methods.add(METHOD);
    ds.setString(Tag.DeidentificationMethod, VR.LO, methods.toArray(String[]::new));

    Attributes fmi = ds.createFileMetaInformation(UID.ExplicitVRLittleEndian);
    ByteArrayOutputStream out = new ByteArrayOutputStream(pixels.data().length + 4096);
    try (DicomOutputStream dos = new DicomOutputStream(out, UID.ExplicitVRLittleEndian)) {
      dos.writeDataset(fmi, ds);
    }
    return out.toByteArray();
  }
}
