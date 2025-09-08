package police;

import org.openqa.selenium.*;
import org.openqa.selenium.chrome.ChromeDriver;
import org.openqa.selenium.support.ui.*;

import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.Duration;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.ZipFile;

public class police {
    public static void main(String[] args) throws Exception {
        System.setProperty("webdriver.chrome.driver",
            "C:\\Users\\dudes\\Documents\\Files\\Selenium Course\\chromedriver-win64\\chromedriver-win64\\chromedriver.exe");

        WebDriver driver = new ChromeDriver();
        WebDriverWait wait = new WebDriverWait(driver, Duration.ofSeconds(20));

        try {
            // 1) Open login page
            driver.get("https://feedback.vampior.com/login");

            // 2) Login
            driver.findElement(By.id("email")).sendKeys("");
            driver.findElement(By.id("password")).sendKeys("");
            driver.findElement(By.className("btn-primary")).click();

            // 3) Wait until we're actually logged in (adjust a locator/URL that only appears when authenticated)
            wait.until(ExpectedConditions.or(
                ExpectedConditions.urlContains("/dashboard"),
                ExpectedConditions.presenceOfElementLocated(By.partialLinkText("QR Generation"))
            ));

            // 4) (Optional) Navigate to QR page to be sure session is good
            driver.findElement(By.partialLinkText("QR Generation")).click();

            // 5) Collect cookies from Selenium session
            Set<Cookie> cookies = driver.manage().getCookies();
            String cookieHeader = cookies.stream()
                    .map(c -> c.getName() + "=" + c.getValue())
                    .collect(Collectors.joining("; "));

            // 6) Download using the same authenticated cookies
            String fileURL = "https://feedback.vampior.com/qr/generate-all";
            String savePath = "C:/Users/dudes/Downloads/branches.zip";

            HttpURLConnection conn = (HttpURLConnection) new URL(fileURL).openConnection();
            conn.setInstanceFollowRedirects(true);
            conn.setRequestMethod("GET");
            conn.setRequestProperty("Cookie", cookieHeader);
            conn.setRequestProperty("Accept", "application/zip,application/octet-stream;q=0.9,*/*;q=0.8");

            int code = conn.getResponseCode();
            String contentType = conn.getContentType();
            String disposition = conn.getHeaderField("Content-Disposition");
            System.out.println("HTTP " + code + " | Content-Type: " + contentType + " | Disposition: " + disposition);

            if (code == HttpURLConnection.HTTP_OK &&
                contentType != null &&
                contentType.toLowerCase().contains("zip")) {

                try (InputStream in = conn.getInputStream();
                     FileOutputStream out = new FileOutputStream(savePath)) {

                    byte[] buffer = new byte[8192];
                    int n;
                    while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                }

                // 7) Quick validation: try opening as Zip
                try (ZipFile zf = new ZipFile(savePath)) {
                    System.out.println("✅ File downloaded and verified as ZIP: " + savePath);
                }
            } else {
                // Read error/HTML body for debugging so you can see it's probably a login page
                InputStream err = (code >= 400 ? conn.getErrorStream() : conn.getInputStream());
                if (err != null) {
                    String body = new String(err.readAllBytes());
                    System.out.println("❌ Unexpected response. First 300 chars:\n" +
                            body.substring(0, Math.min(300, body.length())));
                }
                System.out.println("❌ Download failed. You likely received HTML (login/redirect) instead of a ZIP.");
            }

            conn.disconnect();
        } finally {
            driver.quit();
        }
    }
}
