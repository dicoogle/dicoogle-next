package org.dicoogle.deid.ocr;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class PixelFramesTest {

  /** Signed 12-bit-in-16 CT-like frames: background -1000, a bright "text" block of 3071. */
  private static PixelFrames ct(int frames) {
    int rows = 32;
    int cols = 40;
    byte[] data = new byte[rows * cols * frames * 2];
    PixelFrames p = new PixelFrames(rows, cols, frames, 1, 16, 12, true, 0, data);
    for (int f = 0; f < frames; f++) {
      for (int y = 0; y < rows; y++) {
        for (int x = 0; x < cols; x++) {
          p.setValue(f, x, y, 0, (x >= 2 && x < 12 && y >= 2 && y < 6) ? 2047 : -1000);
        }
      }
    }
    return p;
  }

  @Test
  void signedValuesRoundTrip() {
    PixelFrames p = ct(1);
    assertEquals(-1000, p.value(0, 20, 20, 0));
    assertEquals(2047, p.value(0, 3, 3, 0));
  }

  @Test
  void fillReplacesRegionWithSurroundingMedian() {
    PixelFrames p = ct(2);
    long n = p.fill(1, List.of(PhiRegion.rect(1, 1, 12, 6)), 6);
    assertEquals(72, n);
    for (int y = 0; y < 32; y++) {
      for (int x = 0; x < 40; x++) {
        assertEquals(-1000, p.value(1, x, y, 0), "frame 1 at " + x + "," + y);
      }
    }
    assertEquals(2047, p.value(0, 3, 3, 0), "other frames untouched");
  }

  @Test
  void regionsOutsideTheImageAreClipped() {
    PixelFrames p = ct(1);
    assertEquals(0, p.fill(0, List.of(PhiRegion.rect(100, 100, 5, 5)), 6));
    assertEquals(4, p.fill(0, List.of(PhiRegion.rect(-2, -2, 4, 4)), 6));
  }

  @Test
  void pngKeepsSizeAndIsSixteenBit() throws IOException {
    PixelFrames p = ct(1);
    BufferedImage img = ImageIO.read(new ByteArrayInputStream(p.toPng(0)));
    assertEquals(40, img.getWidth());
    assertEquals(32, img.getHeight());
    assertEquals(16, img.getColorModel().getComponentSize(0));
    // signed values are shifted by 2^(bitsStored-1) = 2048
    assertEquals(-1000 + 2048, img.getRaster().getSample(30, 30, 0));
    assertEquals(2047 + 2048, img.getRaster().getSample(3, 3, 0));
  }

  @Test
  void rgbPlanarConfigurations() throws IOException {
    for (int planar = 0; planar <= 1; planar++) {
      byte[] data = new byte[4 * 5 * 3];
      PixelFrames p = new PixelFrames(4, 5, 1, 3, 8, 8, false, planar, data);
      p.setValue(0, 2, 1, 0, 200);
      p.setValue(0, 2, 1, 1, 100);
      p.setValue(0, 2, 1, 2, 50);
      int[] px =
          ImageIO.read(new ByteArrayInputStream(p.toPng(0)))
              .getRaster()
              .getPixel(2, 1, (int[]) null);
      assertEquals(200, px[0]);
      assertEquals(100, px[1]);
      assertEquals(50, px[2]);
    }
  }

  @Test
  void rejectsUnsupportedLayouts() {
    assertThrows(
        PixelFrames.UnsupportedPixelDataException.class,
        () -> new PixelFrames(2, 2, 1, 1, 32, 32, false, 0, new byte[16]));
    assertThrows(
        PixelFrames.UnsupportedPixelDataException.class,
        () -> new PixelFrames(2, 2, 1, 1, 16, 16, false, 0, new byte[3]));
  }

  @Test
  void frameSampling() {
    assertEquals(List.of(0, 1, 2), DicomPixelDeidentifier.framesToAnalyse(3, 5, false));
    assertEquals(List.of(0, 25, 50, 74, 99), DicomPixelDeidentifier.framesToAnalyse(100, 5, false));
    assertEquals(List.of(0), DicomPixelDeidentifier.framesToAnalyse(100, 1, false));
    assertEquals(10, DicomPixelDeidentifier.framesToAnalyse(10, 2, true).size());
  }
}
