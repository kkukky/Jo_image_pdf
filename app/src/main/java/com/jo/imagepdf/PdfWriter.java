package com.jo.imagepdf;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;

import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * 외부 라이브러리 없이 사진을 한 장에 한 쪽씩 넣은 PDF를 만든다.
 * 사진은 JPEG로 다시 압축해서 넣기 때문에 파일 크기가 작게 나온다.
 */
final class PdfWriter {
    interface Progress {
        void on(int done, int total);
    }

    private static final double A4_W = 595.28;
    private static final double A4_H = 841.89;
    private static final double MARGIN = 24;
    private static final int MAX_EDGE = 2000;
    private static final int JPEG_QUALITY = 85;

    private PdfWriter() {}

    private static final class Counting extends FilterOutputStream {
        long count;

        Counting(OutputStream o) {
            super(o);
        }

        @Override
        public void write(int b) throws IOException {
            out.write(b);
            count++;
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            out.write(b, off, len);
            count += len;
        }
    }

    private static void str(OutputStream o, String s) throws IOException {
        o.write(s.getBytes(StandardCharsets.ISO_8859_1));
    }

    private static String f2(double v) {
        return String.format(Locale.US, "%.2f", v);
    }

    /** @return 쓴 바이트 수 */
    static long write(List<File> files, OutputStream raw, Progress progress) throws IOException {
        int n = files.size();
        Counting out = new Counting(new BufferedOutputStream(raw, 1 << 16));
        List<Long> offs = new ArrayList<>();

        str(out, "%PDF-1.4\n");
        out.write(new byte[]{'%', (byte) 0xE2, (byte) 0xE3, (byte) 0xCF, (byte) 0xD3, '\n'});

        offs.add(out.count);
        str(out, "1 0 obj\n<< /Type /Catalog /Pages 2 0 R >>\nendobj\n");

        StringBuilder kids = new StringBuilder();
        for (int i = 0; i < n; i++) {
            kids.append(3 + 3 * i).append(" 0 R ");
        }
        offs.add(out.count);
        str(out, "2 0 obj\n<< /Type /Pages /Count " + n + " /Kids [" + kids + "] >>\nendobj\n");

        for (int i = 0; i < n; i++) {
            Bitmap b = ImageUtil.decodeScaled(files.get(i), MAX_EDGE);
            if (b == null) {
                throw new IOException((i + 1) + "번째 사진을 읽지 못했습니다");
            }
            if (b.hasAlpha()) {
                Bitmap flat = Bitmap.createBitmap(b.getWidth(), b.getHeight(), Bitmap.Config.ARGB_8888);
                Canvas c = new Canvas(flat);
                c.drawColor(Color.WHITE);
                c.drawBitmap(b, 0, 0, null);
                b.recycle();
                b = flat;
            }
            int w = b.getWidth();
            int h = b.getHeight();
            ByteArrayOutputStream jpg = new ByteArrayOutputStream(Math.max(4096, w * h / 8));
            b.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, jpg);
            b.recycle();

            // 사진 방향에 맞춰 A4 세로/가로 페이지를 고르고, 여백을 두고 가운데에 맞춘다.
            boolean landscape = w > h;
            double pw = landscape ? A4_H : A4_W;
            double ph = landscape ? A4_W : A4_H;
            double k = Math.min((pw - 2 * MARGIN) / w, (ph - 2 * MARGIN) / h);
            double dw = w * k;
            double dh = h * k;
            double x = (pw - dw) / 2;
            double y = (ph - dh) / 2;

            int page = 3 + 3 * i;
            int cont = page + 1;
            int img = page + 2;

            offs.add(out.count);
            str(out, page + " 0 obj\n<< /Type /Page /Parent 2 0 R /MediaBox [0 0 "
                    + f2(pw) + " " + f2(ph) + "] /Resources << /XObject << /Im0 " + img
                    + " 0 R >> >> /Contents " + cont + " 0 R >>\nendobj\n");

            byte[] content = String.format(Locale.US, "q %.2f 0 0 %.2f %.2f %.2f cm /Im0 Do Q",
                    dw, dh, x, y).getBytes(StandardCharsets.ISO_8859_1);
            offs.add(out.count);
            str(out, cont + " 0 obj\n<< /Length " + content.length + " >>\nstream\n");
            out.write(content);
            str(out, "\nendstream\nendobj\n");

            offs.add(out.count);
            str(out, img + " 0 obj\n<< /Type /XObject /Subtype /Image /Width " + w + " /Height " + h
                    + " /ColorSpace /DeviceRGB /BitsPerComponent 8 /Filter /DCTDecode /Length "
                    + jpg.size() + " >>\nstream\n");
            jpg.writeTo(out);
            str(out, "\nendstream\nendobj\n");

            if (progress != null) {
                progress.on(i + 1, n);
            }
        }

        long xref = out.count;
        int total = 2 + 3 * n;
        StringBuilder sb = new StringBuilder();
        sb.append("xref\n0 ").append(total + 1).append("\n");
        sb.append("0000000000 65535 f \n");
        for (long o : offs) {
            sb.append(String.format(Locale.US, "%010d 00000 n \n", o));
        }
        sb.append("trailer\n<< /Size ").append(total + 1).append(" /Root 1 0 R >>\n");
        sb.append("startxref\n").append(xref).append("\n%%EOF\n");
        str(out, sb.toString());
        out.flush();
        return out.count;
    }
}
