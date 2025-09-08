package police;

import com.google.zxing.*;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import com.google.zxing.qrcode.QRCodeReader;

import javax.imageio.ImageIO;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipFile;

public class VerifyQrZips {

    public static void main(String[] args) throws Exception {
        // Adjust paths if needed
        String zipPath   = "C:/Users/dudes/Downloads/branches.zip";
        String reportCsv = "C:/Users/dudes/Downloads/qr_verification_report.csv";

        // ✅ If you want to WARN when the final host isn't in this list, add hosts here.
        // Leave EMPTY to ignore host checking entirely.
        Set<String> allowedHosts = new HashSet<>(Arrays.asList(
            // "feedback.vampior.com",
            // "vampior.com"
        ));
        final boolean WARN_ON_HOST_MISMATCH = true; // if true + whitelist non-empty => "OK_HOST_WARN" (not a failure)

        List<ResultRow> rows = new ArrayList<>();
        Set<String> seenHosts = new TreeSet<>();

        // Quick integrity check (optional)
        try (ZipFile zf = new ZipFile(zipPath)) { /* no-op; ensures it's a real ZIP */ }
        catch (IOException e) { System.err.println("The file is not a valid ZIP: " + zipPath); return; }

        try (InputStream fis = new FileInputStream(zipPath);
             ZipInputStream zis = new ZipInputStream(fis)) {

            ZipEntry entry;
            while ((entry = zis.getNextEntry()) != null) {
                if (entry.isDirectory()) continue;

                String nameLc = entry.getName().toLowerCase(Locale.ROOT);
                if (!(nameLc.endsWith(".png") || nameLc.endsWith(".jpg") || nameLc.endsWith(".jpeg") || nameLc.endsWith(".webp"))) {
                    rows.add(ResultRow.of(entry.getName(), "", "SKIPPED (not an image)", "", "", 0));
                    continue;
                }

                ByteArrayOutputStream baos = new ByteArrayOutputStream();
                copy(zis, baos);
                byte[] imgBytes = baos.toByteArray();
                BufferedImage img = ImageIO.read(new ByteArrayInputStream(imgBytes));

                if (img == null) {
                    rows.add(ResultRow.of(entry.getName(), "", "ERROR (unreadable image)", "", "", 0));
                    continue;
                }

                List<String> decodedValues = decodeQrs(img);

                if (decodedValues.isEmpty()) {
                    rows.add(ResultRow.of(entry.getName(), "", "NO_QR_FOUND", "", "", 0));
                } else {
                    LinkedHashSet<String> unique = new LinkedHashSet<>(decodedValues);
                    for (String decoded : unique) {
                        String status;
                        int httpCode = 0;
                        String finalUrl = "";

                        if (looksLikeUrl(decoded)) {
                            HttpCheckResult check = checkUrl(decoded, 15000, 20000, 5);
                            boolean hostOk = isHostAllowed(check.finalUrl, allowedHosts);

                            // collect host for convenience
                            try {
                                String host = (check.finalUrl == null) ? null : URI.create(check.finalUrl).getHost();
                                if (host != null) seenHosts.add(host.toLowerCase(Locale.ROOT));
                            } catch (Exception ignore) {}

                            if (check.ok) {
                                if (!allowedHosts.isEmpty() && !hostOk && WARN_ON_HOST_MISMATCH) {
                                    status = "OK_HOST_WARN"; // reachable, but host not in your whitelist
                                } else {
                                    status = "OK"; // reachable; host either allowed or not enforced
                                }
                                httpCode = check.code;
                                finalUrl = check.finalUrl;
                            } else {
                                status = "BAD_HTTP"; // unreachable or 4xx/5xx
                                httpCode = check.code;
                                finalUrl = check.finalUrl;
                            }
                        } else {
                            status = "NOT_A_URL";
                        }

                        rows.add(ResultRow.of(entry.getName(), decoded, status, String.valueOf(httpCode), finalUrl, httpCode));
                    }
                }

                zis.closeEntry();
            }
        }

        writeCsv(reportCsv, rows);
        System.out.println("✅ Done. Report: " + reportCsv);

        long okCount = rows.stream().filter(r -> r.status.equals("OK") || r.status.equals("OK_HOST_WARN")).count();
        long badCount = rows.stream().filter(r -> r.status.equals("BAD_HTTP")).count();
        long noQr = rows.stream().filter(r -> r.status.equals("NO_QR_FOUND")).count();
        System.out.println("Summary: OK/OK_HOST_WARN=" + okCount + "  BAD_HTTP=" + badCount + "  NO_QR_FOUND=" + noQr + "  TotalRows=" + rows.size());

        if (!seenHosts.isEmpty()) {
            System.out.println("Hosts seen:");
            for (String h : seenHosts) System.out.println(" - " + h);
        }
    }

    // ---------- URL/Host helpers ----------

    private static boolean looksLikeUrl(String s) {
        if (s == null) return false;
        String lower = s.trim().toLowerCase(Locale.ROOT);
        return lower.startsWith("http://") || lower.startsWith("https://");
    }

    private static boolean isHostAllowed(String url, Set<String> allowedHosts) {
        if (allowedHosts == null || allowedHosts.isEmpty()) return true; // disabled
        if (url == null || url.isBlank()) return false;
        try {
            String host = URI.create(url).getHost();
            if (host == null) return false;
            String hostLc = host.toLowerCase(Locale.ROOT);
            for (String allowed : allowedHosts) {
                String a = allowed.toLowerCase(Locale.ROOT);
                if (hostLc.equals(a) || hostLc.endsWith("." + a)) return true; // exact or subdomain
            }
            return false;
        } catch (Exception e) {
            return false;
        }
    }

    // Follow redirects manually to capture final URL; treat 2xx/3xx as reachable
    private static HttpCheckResult checkUrl(String url, int connTimeoutMs, int readTimeoutMs, int maxRedirects) {
        String current = url;
        int redirects = 0;

        while (redirects <= maxRedirects) {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(current).openConnection();
                conn.setInstanceFollowRedirects(false);
                conn.setConnectTimeout(connTimeoutMs);
                conn.setReadTimeout(readTimeoutMs);
                conn.setRequestProperty("User-Agent", "QR-Verifier/1.0");
                conn.setRequestMethod("GET");

                int code = conn.getResponseCode();
                if (code >= 200 && code < 300) {
                    return new HttpCheckResult(true, code, current);
                } else if (code >= 300 && code < 400) {
                    String loc = conn.getHeaderField("Location");
                    if (loc == null || loc.isBlank()) {
                        return new HttpCheckResult(false, code, current);
                    }
                    try {
                        current = URI.create(current).resolve(loc).toString();
                    } catch (Exception e) {
                        current = loc;
                    }
                    redirects++;
                } else {
                    return new HttpCheckResult(false, code, current);
                }
            } catch (IOException e) {
                return new HttpCheckResult(false, 0, current);
            }
        }
        return new HttpCheckResult(false, 0, current);
    }

    // ---------- QR decoding ----------

    private static List<String> decodeQrs(BufferedImage src) {
        List<String> out = new ArrayList<>();
        final int[] rotations = {0, 90, 180, 270};
        final double[] scales = {1.0, 1.5, 2.0};

        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, Collections.singletonList(BarcodeFormat.QR_CODE));

        for (double scale : scales) {
            BufferedImage scaled = (scale == 1.0) ? src : scaleImage(src, scale);
            for (int rot : rotations) {
                BufferedImage img = (rot == 0) ? scaled : rotate90s(scaled, rot);
                tryDecode(img, out, hints, true);
                tryDecode(img, out, hints, false);
            }
        }
        return out;
    }

    private static void tryDecode(BufferedImage img, List<String> out, Map<DecodeHintType, Object> hints, boolean hybrid) {
        LuminanceSource luminance = new BufferedImageLuminanceSource(img);
        BinaryBitmap bitmap = new BinaryBitmap(hybrid ? new HybridBinarizer(luminance)
                                                      : new com.google.zxing.common.GlobalHistogramBinarizer(luminance));
        try {
            Result r = new QRCodeReader().decode(bitmap, hints);
            if (r != null && r.getText() != null) out.add(r.getText());
        } catch (Exception ignore) {
            try {
                Result r2 = new com.google.zxing.MultiFormatReader().decode(bitmap, hints);
                if (r2 != null && r2.getText() != null) out.add(r2.getText());
            } catch (Exception ignore2) {}
        }
    }

    private static BufferedImage scaleImage(BufferedImage src, double scale) {
        int w = (int) Math.round(src.getWidth() * scale);
        int h = (int) Math.round(src.getHeight() * scale);
        BufferedImage dst = new BufferedImage(w, h, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = dst.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(src, 0, 0, w, h, null);
        g.dispose();
        return dst;
    }

    private static BufferedImage rotate90s(BufferedImage src, int deg) {
        int turns = ((deg % 360) + 360) / 90 % 4;
        if (turns == 0) return src;
        BufferedImage img = src;
        for (int i = 0; i < turns; i++) {
            int w = img.getHeight();
            int h = img.getWidth();
            BufferedImage rotated = new BufferedImage(w, h, img.getType() == 0 ? BufferedImage.TYPE_INT_ARGB : img.getType());
            Graphics2D g = rotated.createGraphics();
            AffineTransform at = new AffineTransform();
            at.translate(w / 2.0, h / 2.0);
            at.rotate(Math.toRadians(90));
            at.translate(-img.getWidth() / 2.0, -img.getHeight() / 2.0);
            g.setTransform(at);
            g.drawImage(img, 0, 0, null);
            g.dispose();
            img = rotated;
        }
        return img;
    }

    // ---------- CSV & utils ----------

    private static void writeCsv(String path, List<ResultRow> rows) throws IOException {
        try (BufferedWriter w = new BufferedWriter(new OutputStreamWriter(new FileOutputStream(path), StandardCharsets.UTF_8))) {
            w.write("file,decoded,status,http_code,final_url");
            w.newLine();
            for (ResultRow r : rows) {
                w.write(csv(r.file));
                w.write(',');
                w.write(csv(r.decoded));
                w.write(',');
                w.write(csv(r.status));
                w.write(',');
                w.write(csv(r.httpCode));
                w.write(',');
                w.write(csv(r.finalUrl));
                w.newLine();
            }
        }
    }

    private static String csv(String s) {
        if (s == null) return "";
        String v = s.replace("\"", "\"\"");
        return "\"" + v + "\"";
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) != -1) out.write(buf, 0, n);
    }

    // ---------- small models ----------

    private static class ResultRow {
        final String file;
        final String decoded;
        final String status;
        final String httpCode;
        final String finalUrl;

        private ResultRow(String file, String decoded, String status, String httpCode, String finalUrl) {
            this.file = file; this.decoded = decoded; this.status = status; this.httpCode = httpCode; this.finalUrl = finalUrl;
        }
        static ResultRow of(String file, String decoded, String status, String httpCode, String finalUrl, int code) {
            return new ResultRow(file, decoded, status, String.valueOf(code), finalUrl);
        }
    }

    private static class HttpCheckResult {
        final boolean ok;
        final int code;
        final String finalUrl;
        HttpCheckResult(boolean ok, int code, String finalUrl) {
            this.ok = ok; this.code = code; this.finalUrl = finalUrl;
        }
    }
}
