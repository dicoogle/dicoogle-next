package org.dicoogle.app.api;

import static org.hamcrest.Matchers.containsInAnyOrder;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.BitSet;
import java.util.List;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.io.DicomInputStream;
import org.dicoogle.query.lucene.LuceneQueryIndexPlugin;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@DirtiesContext
@AutoConfigureMockMvc
@ActiveProfiles("test")
@EnabledIfSystemProperty(named = "localCtSeg", matches = "true")
class DicomwebSegmentationTest {
  @TempDir static Path root;
  @Autowired MockMvc mvc;
  @Autowired LuceneQueryIndexPlugin lucene;

  @DynamicPropertySource
  static void storage(DynamicPropertyRegistry properties) {
    properties.add("app.storage.file-ro.root-dir", () -> root.resolve("storage").toString());
    properties.add("app.query.lucene.root-dir", () -> root.resolve("index").toString());
  }

  @Test
  void preservesCtSlicesAndOrderedSegFrameSources() throws Exception {
    Attributes first = stage("ct-1");
    Attributes second = stage("ct-2");
    Attributes third = stage("ct-3");
    Attributes seg = stage("seg");
    assertEquals(4, lucene.indexPath(root.resolve("storage").toUri()));
    assertEquals(first.getString(Tag.StudyInstanceUID), seg.getString(Tag.StudyInstanceUID));
    checkSeries(first, second, third);
    checkSeries(seg);
    Attributes ct1 = retrieve(first);
    Attributes ct2 = retrieve(second);
    Attributes ct3 = retrieve(third);
    Attributes mask = retrieve(seg);
    assertEquals(3, mask.getInt(Tag.NumberOfFrames, 0));
    assertEquals(1, mask.getInt(Tag.BitsAllocated, 0));
    assertEquals(7, mask.getInt(Tag.Rows, 0));
    assertEquals(9, mask.getInt(Tag.Columns, 0));
    // Each frame occupies 63 bits. There is no byte padding between frames.
    var pixels = BitSet.valueOf(mask.getBytes(Tag.PixelData));
    // The synthetic SEG frames run in reverse CT instance order.
    var slices = List.of(ct3, ct2, ct1);
    var frames = mask.getSequence(Tag.PerFrameFunctionalGroupsSequence);
    assertEquals(slices.size(), frames.size());
    for (int n = 0; n < frames.size(); n++) {
      var expected = new BitSet(63);
      expected.set(0);
      expected.set((3 - n) * 9 + 8);
      expected.set(62);
      assertEquals(expected, pixels.get(n * 63, (n + 1) * 63), "Mask frame " + (n + 1));
      var sources =
          frames
              .get(n)
              .getNestedDataset(Tag.DerivationImageSequence)
              .getSequence(Tag.SourceImageSequence);
      assertEquals(1, sources.size());
      assertEquals(
          slices.get(n).getString(Tag.SOPInstanceUID),
          sources.get(0).getString(Tag.ReferencedSOPInstanceUID),
          "SEG frame " + (n + 1));
    }
  }

  private Attributes stage(String name) throws Exception {
    Path file = Path.of("src/test/resources/ct-seg", name + ".dcm");
    try (var in = new DicomInputStream(file.toFile())) {
      var data = in.readDataset();
      Path directory =
          root.resolve("storage")
              .resolve(data.getString(Tag.PatientID))
              .resolve(data.getString(Tag.StudyInstanceUID))
              .resolve(data.getString(Tag.SeriesInstanceUID));
      Files.createDirectories(directory);
      Files.copy(file, directory.resolve(data.getString(Tag.SOPInstanceUID) + ".dcm"));
      return data;
    }
  }

  private String instances(Attributes data) {
    return "/dicom-web/studies/"
        + data.getString(Tag.StudyInstanceUID)
        + "/series/"
        + data.getString(Tag.SeriesInstanceUID)
        + "/instances";
  }

  private void checkSeries(Attributes... expected) throws Exception {
    String[] uids =
        java.util.Arrays.stream(expected)
            .map(d -> d.getString(Tag.SOPInstanceUID))
            .toArray(String[]::new);
    mvc.perform(get(instances(expected[0])).with(user("dicoogle").roles("ADMIN")))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[*]['00080018'].Value[0]", containsInAnyOrder(uids)));
  }

  private Attributes retrieve(Attributes expected) throws Exception {
    var response =
        mvc.perform(
                get(instances(expected) + "/" + expected.getString(Tag.SOPInstanceUID))
                    .with(user("dicoogle").roles("ADMIN")))
            .andExpect(status().isOk())
            .andExpect(content().contentType("application/dicom"))
            .andReturn()
            .getResponse();
    try (var in =
        new DicomInputStream(new ByteArrayInputStream(response.getContentAsByteArray()))) {
      var actual = in.readDataset();
      for (int tag :
          new int[] {
            Tag.StudyInstanceUID,
            Tag.SeriesInstanceUID,
            Tag.SOPInstanceUID,
            Tag.SOPClassUID,
            Tag.Rows,
            Tag.Columns,
            Tag.BitsAllocated,
            Tag.BitsStored,
            Tag.PixelRepresentation
          }) {
        assertEquals(expected.getString(tag), actual.getString(tag), Integer.toHexString(tag));
      }
      assertArrayEquals(expected.getBytes(Tag.PixelData), actual.getBytes(Tag.PixelData));
      return actual;
    }
  }
}
