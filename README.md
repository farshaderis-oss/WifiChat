# WIFIChat v2.0.0 — PQC-Hardened LAN-First Encrypted Chat & File Sharing

**WIFIChat v2** (`versionCode = 3`) is a self-hosted Android application (Kotlin + Jetpack Compose + Embedded Ktor CIO Server + Room SQLite) with a built-in high-contrast Web Client featuring:

- **Hybrid Post-Quantum Cryptography (`PostQuantumCryptoManager.kt`):** BouncyCastle `1.79` lightweight API implementing **X25519 + ML-KEM-768 (FIPS-203 / Kyber768)** + **HKDF-SHA256** + **AES-256-GCM with AAD**.
- **Android Keystore Hardening (`KeystoreManager.kt`):** Non-exportable AES-256-GCM key wrapping the master key (hardware-backed TEE/StrongBox where supported).
- **Mutual Device Pairing & Approval:** Every new device requires host approval with a matching **6-digit SAS verification code** derived via HKDF-SHA256 from hybrid PQC key material.
- **LAN-First + Internet Tunnel Fallback:** Probes local Wi-Fi/Hotspot LAN first (2.5s timeout) and automatically falls back to your configured HTTPS Tunnel URL (**Cloudflare Tunnel** / **Tailscale** / **WireGuard**).
- **`FLAG_SECURE`** enabled by default to block screenshots & Recents previews (configurable in **Host & Security**).
- **All v1.1.0 features preserved:** Multi-file batch upload, full folder upload with path-traversal protection, streaming `ZipOutputStream` download, dark/light theme, WhatsApp-style three-dot menu, zero-truncation LTR code blocks.

> **Default Host Password:** `wifichat1234` (stored ONLY as salted PBKDF2-HMAC-SHA256 hash — change it immediately from **Host & Security**).

---

## راه‌اندازی تونل اینترنتی امن (اختیاری — Cloudflare Tunnel یا Tailscale)

هرگز پورت `8080` را به‌صورت مستقیم و بدون رمزنگاری روی اینترنت باز نکنید. دو روش رایگان و امن:

### روش ۱: Cloudflare Tunnel (موقت و سریع)
روی سیستم/سرور داخل همان شبکه Wi-Fi:
```bash
cloudflared tunnel --url http://<LAN-IP>:8080
```
آدرس `https://xxxx.trycloudflare.com` تولیدشده را در بخش **Internet Tunnel URL** داخل تب **Host & Security** اپ اندروید (و تنظیمات کلاینت وب) وارد کنید.

### روش ۲: Tailscale (شبکه خصوصی WireGuard)
1. Tailscale را روی گوشی میزبان و دستگاه‌های خود نصب کنید و با یک حساب وارد شوید.
2. از آدرس خصوصی `http://<TAILSCALE-IP>:8080` یا `https://<DEVICE>.ts.net` به‌عنوان Tunnel URL استفاده کنید.

---

## Pinned Build Stack (Verified Compatible)

- **Gradle:** `8.7` (`gradle/wrapper/gradle-wrapper.properties`)
- **AGP:** `8.5.2` | **Kotlin:** `2.0.21` | **KSP:** `2.0.21-1.0.27`
- **JDK:** `17` (`temurin`) | **compileSdk/targetSdk:** `34` (`minSdk = 26`)
- **BouncyCastle:** `org.bouncycastle:bcprov-jdk18on:1.79`
- **Room:** `2.6.1` | **Ktor CIO:** `2.3.12` | **DocumentFile:** `1.0.1`

### Optional: Download `gradle-wrapper.jar` locally (Windows PowerShell)
```powershell
curl.exe -L -o gradle\wrapper\gradle-wrapper.jar https://raw.githubusercontent.com/gradle/gradle/v8.7.0/gradle/wrapper/gradle-wrapper.jar
```

---

## Honest Security Notes

- No encryption system can be claimed "100% unhackable." Security depends on keeping the host device uncompromised, changing the default password, verifying the 6-digit SAS code on every new device, and using HTTPS tunnels (Cloudflare Tunnel / Tailscale / WireGuard) outside trusted LAN networks.
- BouncyCastle ML-KEM-768 is run via the lightweight API on Android for zero JCA provider conflicts, paired with Android Keystore key wrapping and field-level AES-256-GCM + AAD in Room SQLite and encrypted `.enc` files.
