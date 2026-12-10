package org.dicoogle.deid.ocr;

import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import javax.imageio.ImageIO;

/**
 * Native (uncompressed, little-endian) DICOM pixel data, viewed frame by frame.
 *
 * <p>Supports 1 or 3 samples per pixel, 8 or 16 bits allocated, signed or unsigned, and both planar
 * configurations. This class only depends on the JDK so that it can be tested without a DICOM
 * library.
 */
public final class PixelFrames {

  private final int rows;
  private final int columns;
  private final int frames;
  private final int samples;
  private final int bitsAllocated;
  private final int bitsStored;
  private final boolean signed;
  private final int planarConfiguration;
  private final byte[] data;

  public PixelFrames(
      int rows,
      int columns,
      int frames,
      int samples,
      int bitsAllocated,
      int bitsStored,
      boolean signed,
      int planarConfiguration,
      byte[] data) {
    if (rows <= 0 || columns <= 0 || frames <= 0) {
      throw new UnsupportedPixelDataException("Invalid image size");
    }
    if (samples != 1 && samples != 3) {
      throw new UnsupportedPixelDataException("Samples per pixel must be 1 or 3, got " + samples);
    }
    if (bitsAllocated != 8 && bitsAllocated != 16) {
      throw new UnsupportedPixelDataException(
          "Bits allocated must be 8 or 16, got " + bitsAllocated);
    }
    if (samples == 3 && bitsAllocated != 8) {
      throw new UnsupportedPixelDataException("Color images must have 8 bits per sample");
    }
    long needed = (long) rows * columns * frames * samples * (bitsAllocated / 8);
    if (data == null || data.length < needed) {
      throw new UnsupportedPixelDataException(
          "Pixel data has " + (data == null ? 0 : data.length) + " bytes, expected " + needed);
    }
    this.rows = rows;
    this.columns = columns;
    this.frames = frames;
    this.samples = samples;
    this.bitsAllocated = bitsAllocated;
    this.bitsStored = Math.min(Math.max(bitsStored, 1), bitsAllocated);
    this.signed = signed;
    this.planarConfiguration = samples == 3 ? planarConfiguration : 0;
    this.data = data;
  }

  /** Thrown for pixel data this plugin cannot rewrite (compressed, big endian, 32-bit, ...). */
  public static class UnsupportedPixelDataException extends RuntimeException {
    public UnsupportedPixelDataException(String message) {
      super(message);
    }
  }

  public int rows() {
    return rows;
  }

  public int columns() {
    return columns;
  }

  public int frames() {
    return frames;
  }

  public int bitsAllocated() {
    return bitsAllocated;
  }

  /** The (possibly modified) pixel data, in the original layout. */
  public byte[] data() {
    return data;
  }

  // ---------------------------------------------------------------- raw access
  private int index(int frame, int x, int y, int sample) {
    int frameSize = rows * columns * samples;
    int pixel =
        planarConfiguration == 0
            ? (y * columns + x) * samples + sample
            : sample * rows * columns + y * columns + x;
    return (frame * frameSize + pixel) * (bitsAllocated / 8);
  }

  /** Stored value of one sample, with the sign applied. */
  int value(int frame, int x, int y, int sample) {
    int i = index(frame, x, y, sample);
    int raw = bitsAllocated == 8 ? data[i] & 0xFF : (data[i] & 0xFF) | ((data[i + 1] & 0xFF) << 8);
    int v = raw & ((1 << bitsStored) - 1);
    if (signed && (v & (1 << (bitsStored - 1))) != 0) {
      v -= 1 << bitsStored;
    }
    return v;
  }

  void setValue(int frame, int x, int y, int sample, int value) {
    int i = index(frame, x, y, sample);
    data[i] = (byte) value;
    if (bitsAllocated == 16) {
      data[i + 1] = (byte) (value >> 8);
    }
  }

  // ------------------------------------------------------------------- export
  /**
   * Encodes one frame as PNG for the de-identification server: 16-bit grayscale, 8-bit grayscale or
   * 8-bit RGB. Signed values are shifted to be non-negative (order is kept, which is all the OCR
   * needs; the server normalizes the range anyway).
   */
  public byte[] toPng(int frame) throws IOException {
    BufferedImage img;
    if (samples == 3) {
      img = new BufferedImage(columns, rows, BufferedImage.TYPE_3BYTE_BGR);
      WritableRaster r = img.getRaster();
      int[] px = new int[3];
      for (int y = 0; y < rows; y++) {
        for (int x = 0; x < columns; x++) {
          px[0] = value(frame, x, y, 0);
          px[1] = value(frame, x, y, 1);
          px[2] = value(frame, x, y, 2);
          r.setPixel(x, y, px);
        }
      }
    } else {
      boolean wide = bitsAllocated == 16;
      img =
          new BufferedImage(
              columns, rows, wide ? BufferedImage.TYPE_USHORT_GRAY : BufferedImage.TYPE_BYTE_GRAY);
      WritableRaster r = img.getRaster();
      int offset = signed ? 1 << (bitsStored - 1) : 0;
      int max = wide ? 0xFFFF : 0xFF;
      for (int y = 0; y < rows; y++) {
        for (int x = 0; x < columns; x++) {
          r.setSample(x, y, 0, Math.min(value(frame, x, y, 0) + offset, max));
        }
      }
    }
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    if (!ImageIO.write(img, "png", out)) {
      throw new IOException("No PNG writer available");
    }
    return out.toByteArray();
  }

  // --------------------------------------------------------------------- fill
  /**
   * Fills each region of one frame with the median of a ring of {@code ring} pixels around it, per
   * sample (the same strategy as the Python server's {@code /deidentify}). Returns the number of
   * pixels changed (counting each pixel once).
   */
  public long fill(int frame, List<PhiRegion> regions, int ring) {
    long changed = 0;
    for (PhiRegion region : regions) {
      int x0 = clamp(region.x(), 0, columns);
      int y0 = clamp(region.y(), 0, rows);
      int x1 = clamp(region.x() + region.width(), 0, columns);
      int y1 = clamp(region.y() + region.height(), 0, rows);
      if (x1 <= x0 || y1 <= y0) {
        continue;
      }
      int rx0 = Math.max(x0 - ring, 0);
      int ry0 = Math.max(y0 - ring, 0);
      int rx1 = Math.min(x1 + ring, columns);
      int ry1 = Math.min(y1 + ring, rows);
      for (int s = 0; s < samples; s++) {
        int[] around = new int[(rx1 - rx0) * (ry1 - ry0)];
        int n = 0;
        for (int y = ry0; y < ry1; y++) {
          for (int x = rx0; x < rx1; x++) {
            if (x < x0 || x >= x1 || y < y0 || y >= y1) {
              around[n++] = value(frame, x, y, s);
            }
          }
        }
        int fill = n == 0 ? minimum() : median(around, n);
        for (int y = y0; y < y1; y++) {
          for (int x = x0; x < x1; x++) {
            setValue(frame, x, y, s, fill);
          }
        }
      }
      changed += (long) (x1 - x0) * (y1 - y0);
    }
    return changed;
  }

  private int minimum() {
    return signed ? -(1 << (bitsStored - 1)) : 0;
  }

  private static int median(int[] values, int n) {
    int[] v = Arrays.copyOf(values, n);
    Arrays.sort(v);
    return v[n / 2];
  }

  private static int clamp(int v, int lo, int hi) {
    return Math.max(lo, Math.min(hi, v));
  }
}
