# WIFIChat — Local Wi-Fi LAN Encrypted Chat & File Sharing

**WIFIChat** is a self-hosted Android application (Kotlin + Jetpack Compose + Embedded Ktor CIO Server + Room SQLite) with a built-in, high-contrast Web Client served directly over your local Wi-Fi / Hotspot LAN.

> **Default Host Password:** `wifichat1234` (stored as salted PBKDF2-HMAC-SHA256 hash — change it immediately from the **Host & Logs** tab inside the Android app).

---

## Pinned Build Stack (Verified Compatible)

- **Gradle:** `8.7` (`gradle/wrapper/gradle-wrapper.properties`)
- **Android Gradle Plugin (AGP):** `8.5.2`
- **Kotlin:** `2.0.21` (Compose Compiler & Serialization plugins: `2.0.21`)
- **KSP:** `2.0.21-1.0.27`
- **JDK:** `17` (`temurin`)
- **Compile / Target SDK:** `34` (`minSdk = 26`)
- **Room:** `2.6.1`
- **Ktor CIO Server:** `2.3.12`
- **Compose BOM:** `2024.10.01`

---

## Downloading `gradle-wrapper.jar` (Optional for Local `./gradlew`)

No fake `gradle-wrapper.jar` is bundled. GitHub Actions automatically builds with pinned **Gradle 8.7** even if the jar is missing. To run `./gradlew` locally on Windows, download the official Gradle 8.7 wrapper jar once:

```powershell
curl.exe -L -o gradle\wrapper\gradle-wrapper.jar https://raw.githubusercontent.com/gradle/gradle/v8.7.0/gradle/wrapper/gradle-wrapper.jar
```

Or on Linux/macOS (if Gradle 8.7 is installed):

```bash
gradle wrapper --gradle-version 8.7
```

---

## Quickstart: Upload to GitHub & Download APK (راهنمای سریع فارسی)

1. فایل `WIFIChat-Debugged.zip` را Extract کنید.
2. محتوای پوشه `WIFIChat` (شامل `.github/workflows/android.yml` و پوشه `gradle/wrapper/`) را در مخزن GitHub Push کنید:
   ```bash
   cd WIFIChat
   git init
   git add .
   git commit -m "Clean debugged WIFIChat Android + Web release"
   git branch -M main
   git remote add origin https://github.com/<USERNAME>/<REPO>.git
   git push -u origin main
   ```
3. وارد تب **Actions** شوید و workflow **Android Debug Build** را ببینید (یا روی **Run workflow** کلیک کنید).
4. پس از سبز شدن بیلد، از بخش **Artifacts** فایل **`WIFIChat-debug-apk`** را دانلود، Extract و `app-debug.apk` را روی گوشی اندروید نصب کنید.
5. از تب **Host & Logs** سرور را استارت کنید، آدرس `http://<IP>:8080` را در مرورگر باز کنید و رمز پیش‌فرض `wifichat1234` را تغییر دهید.

---

## Security Note on HTTP LAN & WebCrypto

Modern browsers restrict `window.crypto.subtle` (WebCrypto API) to **Secure Contexts** (`https://` or `http://localhost`). Because LAN devices connect over plain `http://192.168.x.x:8080`, encryption/decryption of messages and files at rest is performed using **AES-256-GCM** on the Android host (`AesGcmCrypto.kt`), while client authentication uses `HttpOnly; SameSite=Lax` cookies, Bearer tokens, and per-IP rate limiting (5 failed attempts / 60s).
