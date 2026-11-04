package com.vergibtnix.motograph.util;

import com.google.zxing.BarcodeFormat;
import com.google.zxing.EncodeHintType;
import com.google.zxing.WriterException;
import com.google.zxing.common.BitMatrix;
import com.google.zxing.qrcode.QRCodeWriter;
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel;

import java.util.Map;

/** Erzeugt QR-Codes als SVG (ein Pfad, skaliert verlustfrei). */
public final class QrCode {

    private static final int QUIET_ZONE = 2;

    private QrCode() {}

    public static String svg(String text) {
        BitMatrix matrix;
        try {
            // Groesse 0 = jedes Modul genau 1 Einheit, skaliert wird ueber die viewBox
            matrix = new QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0,
                    Map.of(EncodeHintType.ERROR_CORRECTION, ErrorCorrectionLevel.M, EncodeHintType.MARGIN, QUIET_ZONE));
        } catch (WriterException e) {
            throw new IllegalArgumentException("QR-Code konnte nicht erzeugt werden: " + e.getMessage(), e);
        }

        int width = matrix.getWidth();
        int height = matrix.getHeight();
        StringBuilder path = new StringBuilder();
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                if (!matrix.get(x, y)) continue;
                // zusammenhaengende Module einer Zeile als ein Rechteck
                int run = 1;
                while (x + run < width && matrix.get(x + run, y)) run++;
                path.append('M').append(x).append(' ').append(y)
                        .append('h').append(run).append("v1h-").append(run).append('z');
                x += run - 1;
            }
        }

        return "<svg xmlns=\"http://www.w3.org/2000/svg\" viewBox=\"0 0 " + width + " " + height
                + "\" shape-rendering=\"crispEdges\"><rect width=\"100%\" height=\"100%\" fill=\"#fff\"/>"
                + "<path fill=\"#000\" d=\"" + path + "\"/></svg>";
    }
}
