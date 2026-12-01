package uz.sergelitim.analytics.service;

import com.google.zxing.*;
import com.google.zxing.client.j2se.BufferedImageLuminanceSource;
import com.google.zxing.common.GlobalHistogramBinarizer;
import com.google.zxing.common.HybridBinarizer;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

@Service
public class QrScannerService {

    @Value("${app.upload.dir:uploads}")
    private String uploadDir;

    public record QrScanResult(boolean detected, String content) {}

    public QrScanResult scanFromUploadUrl(String fileUrl) {
        if (fileUrl == null || fileUrl.isBlank()) {
            return new QrScanResult(false, "");
        }
        try {
            String trimmed = fileUrl.trim();
            File file;
            if (trimmed.startsWith("/uploads/")) {
                String filename = trimmed.substring("/uploads/".length());
                if (filename.contains("..") || filename.contains("/") || filename.contains("\\")) {
                    return new QrScanResult(false, "");
                }
                Path path = Paths.get(uploadDir).resolve(filename);
                file = path.toFile();
            } else {
                file = new File(trimmed);
            }
            if (!file.exists() || !file.isFile()) {
                return new QrScanResult(false, "");
            }
            return scanFile(file);
        } catch (Exception e) {
            return new QrScanResult(false, "");
        }
    }

    public QrScanResult scanFile(File file) {
        if (file == null || !file.exists()) return new QrScanResult(false, "");
        String name = file.getName().toLowerCase();
        if (name.endsWith(".pdf")) {
            return new QrScanResult(false, "");
        }
        try {
            BufferedImage img = ImageIO.read(file);
            if (img == null) return new QrScanResult(false, "");

            // 1. Try full image
            String decoded = tryDecode(img);
            if (decoded != null) return new QrScanResult(true, decoded);

            int w = img.getWidth();
            int h = img.getHeight();
            if (w < 60 || h < 60) return new QrScanResult(false, "");

            // 2. Try targeted crops (DTM/CEFR/IELTS certificates commonly place small QR codes at bottom or corners)
            int[][] crops = new int[][] {
                { 0, h / 2, w, h - h / 2 },                      // bottom half
                { w / 4, (int)(h * 0.60), w / 2, h - (int)(h * 0.60) }, // bottom center
                { w / 2, h / 2, w - w / 2, h - h / 2 },          // bottom right
                { 0, h / 2, w / 2, h - h / 2 },                  // bottom left
                { w / 2, 0, w - w / 2, h / 2 },                  // top right
                { 0, 0, w / 2, h / 2 }                           // top left
            };

            for (int[] r : crops) {
                int cw = Math.min(r[2], w - r[0]);
                int ch = Math.min(r[3], h - r[1]);
                if (cw < 40 || ch < 40) continue;
                BufferedImage sub = img.getSubimage(r[0], r[1], cw, ch);
                decoded = tryDecode(sub);
                if (decoded != null) return new QrScanResult(true, decoded);

                // 3. Try 2x upscaled crop for small QR codes on A4 scans
                if (cw < 1600 && ch < 1600) {
                    BufferedImage scaled = scaleImage(sub, cw * 2, ch * 2);
                    decoded = tryDecode(scaled);
                    if (decoded != null) return new QrScanResult(true, decoded);
                }
            }

            // 4. Try downscaled full image if very high resolution photo
            if (w > 1800 || h > 1800) {
                double ratio = Math.min(1200.0 / w, 1200.0 / h);
                BufferedImage down = scaleImage(img, Math.max(100, (int)(w * ratio)), Math.max(100, (int)(h * ratio)));
                decoded = tryDecode(down);
                if (decoded != null) return new QrScanResult(true, decoded);
            }

            return new QrScanResult(false, "");
        } catch (Exception e) {
            return new QrScanResult(false, "");
        }
    }

    private String tryDecode(BufferedImage img) {
        Map<DecodeHintType, Object> hints = new EnumMap<>(DecodeHintType.class);
        hints.put(DecodeHintType.TRY_HARDER, Boolean.TRUE);
        hints.put(DecodeHintType.POSSIBLE_FORMATS, List.of(BarcodeFormat.QR_CODE, BarcodeFormat.DATA_MATRIX));
        hints.put(DecodeHintType.CHARACTER_SET, "UTF-8");

        LuminanceSource source = new BufferedImageLuminanceSource(img);
        MultiFormatReader reader = new MultiFormatReader();

        try {
            Result res = reader.decode(new BinaryBitmap(new HybridBinarizer(source)), hints);
            if (res != null && res.getText() != null && !res.getText().isBlank()) {
                return res.getText().trim();
            }
        } catch (NotFoundException ignored) {
        } catch (Exception ignored) {
        }

        reader.reset();
        try {
            Result res = reader.decode(new BinaryBitmap(new GlobalHistogramBinarizer(source)), hints);
            if (res != null && res.getText() != null && !res.getText().isBlank()) {
                return res.getText().trim();
            }
        } catch (NotFoundException ignored) {
        } catch (Exception ignored) {
        }
        return null;
    }

    private BufferedImage scaleImage(BufferedImage src, int targetW, int targetH) {
        BufferedImage dst = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = dst.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        g.drawImage(src, 0, 0, targetW, targetH, null);
        g.dispose();
        return dst;
    }
}
