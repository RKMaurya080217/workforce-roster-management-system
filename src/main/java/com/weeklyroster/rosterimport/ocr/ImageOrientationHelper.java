package com.weeklyroster.rosterimport.ocr;

import com.weeklyroster.rosterimport.validation.ImportConfidenceLevel;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Pure-Java JPEG EXIF orientation reader and safe BufferedImage transformation helper.
 */
public final class ImageOrientationHelper {

    private ImageOrientationHelper() {
    }

    /**
     * Reads EXIF Orientation tag (0x0112) from JPEG bytes; returns 1 (normal) if absent or non-JPEG.
     */
    public static int readJpegExifOrientation(byte[] imageBytes) {
        if (imageBytes == null || imageBytes.length < 12) {
            return 1;
        }
        if ((imageBytes[0] & 0xFF) != 0xFF || (imageBytes[1] & 0xFF) != 0xD8) {
            return 1;
        }
        int idx = 2;
        while (idx + 4 < imageBytes.length) {
            int markerPrefix = imageBytes[idx] & 0xFF;
            if (markerPrefix != 0xFF) {
                break;
            }
            int marker = imageBytes[idx + 1] & 0xFF;
            idx += 2;
            if (marker == 0xD9 || marker == 0xDA) {
                break;
            }
            if (idx + 2 > imageBytes.length) {
                break;
            }
            int segLen = ((imageBytes[idx] & 0xFF) << 8) | (imageBytes[idx + 1] & 0xFF);
            if (segLen < 2 || idx + segLen > imageBytes.length) {
                break;
            }
            if (marker == 0xE1 && segLen >= 16) {
                if (imageBytes[idx + 2] == 'E' && imageBytes[idx + 3] == 'x'
                        && imageBytes[idx + 4] == 'i' && imageBytes[idx + 5] == 'f'
                        && imageBytes[idx + 6] == 0 && imageBytes[idx + 7] == 0) {
                    int tiffStart = idx + 8;
                    return parseTiffOrientation(imageBytes, tiffStart, idx + segLen);
                }
            }
            idx += segLen;
        }
        return 1;
    }

    public static BufferedImage applyExifOrientation(BufferedImage src, int orientation) {
        if (src == null || orientation <= 1 || orientation > 8) {
            return src;
        }
        int w = src.getWidth();
        int h = src.getHeight();
        boolean swapDims = (orientation >= 5 && orientation <= 8);
        int targetW = swapDims ? h : w;
        int targetH = swapDims ? w : h;

        AffineTransform tx = new AffineTransform();
        switch (orientation) {
            case 2 -> {
                tx.scale(-1.0, 1.0);
                tx.translate(-w, 0);
            }
            case 3 -> {
                tx.translate(w, h);
                tx.rotate(Math.PI);
            }
            case 4 -> {
                tx.scale(1.0, -1.0);
                tx.translate(0, -h);
            }
            case 5 -> {
                tx.rotate(-Math.PI / 2);
                tx.scale(-1.0, 1.0);
            }
            case 6 -> {
                tx.translate(h, 0);
                tx.rotate(Math.PI / 2);
            }
            case 7 -> {
                tx.scale(-1.0, 1.0);
                tx.translate(-h, 0);
                tx.translate(0, w);
                tx.rotate(3 * Math.PI / 2);
            }
            case 8 -> {
                tx.translate(0, w);
                tx.rotate(3 * Math.PI / 2);
            }
            default -> {
                return src;
            }
        }

        int imageType = src.getColorModel().hasAlpha() ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
        BufferedImage dest = new BufferedImage(targetW, targetH, imageType);
        Graphics2D g2d = dest.createGraphics();
        try {
            g2d.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            g2d.drawImage(src, tx, null);
        } finally {
            g2d.dispose();
        }
        return dest;
    }

    private static int parseTiffOrientation(byte[] data, int tiffStart, int limit) {
        if (tiffStart + 8 > limit) {
            return 1;
        }
        ByteOrder order;
        if (data[tiffStart] == 'I' && data[tiffStart + 1] == 'I') {
            order = ByteOrder.LITTLE_ENDIAN;
        } else if (data[tiffStart] == 'M' && data[tiffStart + 1] == 'M') {
            order = ByteOrder.BIG_ENDIAN;
        } else {
            return 1;
        }
        ByteBuffer buf = ByteBuffer.wrap(data, tiffStart, limit - tiffStart).slice().order(order);
        if (buf.capacity() < 8) {
            return 1;
        }
        int ifdOffset = buf.getInt(4);
        if (ifdOffset < 8 || ifdOffset + 2 > buf.capacity()) {
            return 1;
        }
        int entryCount = buf.getShort(ifdOffset) & 0xFFFF;
        int cursor = ifdOffset + 2;
        for (int i = 0; i < entryCount && cursor + 12 <= buf.capacity(); i++) {
            int tag = buf.getShort(cursor) & 0xFFFF;
            if (tag == 0x0112) {
                int val = buf.getShort(cursor + 8) & 0xFFFF;
                return (val >= 1 && val <= 8) ? val : 1;
            }
            cursor += 12;
        }
        return 1;
    }
}
