# WIFIChat v3.0.0 — Built-In Internet Access + Hybrid Post-Quantum Security

Self-hosted LAN-first & direct-internet chat + multi-file/folder transfer server built with **Kotlin + Jetpack Compose + Embedded Ktor CIO + Room SQLite + BouncyCastle Post-Quantum Cryptography**.

- **Version**: `3.0.0` (`versionCode = 4`)
- **Package**: `com.wifichat`
- **Stack**: Gradle `8.7`, AGP `8.5.2`, Kotlin `2.0.21`, KSP `2.0.21-1.0.27`, JDK `17`
- **Crypto**: `org.bouncycastle:bcprov-jdk18on:1.79` (**X25519 + ML-KEM-768 + HKDF-SHA256 + AES-256-GCM-AAD**)
- **QR Code**: `com.google.zxing:core:3.5.3` (pure Java, zero native deps)
- **Default Host Password**: `wifichat1234` (salted PBKDF2-HMAC-SHA256; change immediately in **Host & Security**)

## What's New in v3.0.0 (No Third-Party App Required on Home Routers)

1. **Built-In Public IP Discovery (`PublicIpDiscovery.kt`)**
   - Lightweight pure-Kotlin **RFC 5389 STUN** client (`stun.l.google.com:19302`, `stun1.l.google.com:19302`, `stun.cloudflare.com:3478`) with HTTPS fallback.
   - Displays **LAN IP**, **Public IP (STUN)**, and **Router WAN IP** inside `Host & Security`.
2. **Built-In UPnP IGD & NAT-PMP Auto Port-Forwarding (`PortMappingManager.kt`)**
   - Pure-Kotlin SSDP + SOAP (`WANIPConnection` / `WANPPPConnection`) + RFC 6886 NAT-PMP fallback.
   - Automatically opens TCP port (default `8080`), renews lease every 45 minutes, and removes mapping on server stop.
3. **Real External Reachability Test & Root-Cause CGNAT Diagnostics**
   - **Test External Access** button probes `GET /api/health` externally and reports latency or exact cause (router UPnP disabled, firewall blocking port, or carrier **CGNAT**).
4. **Smart Invite Link + Built-In QR Code (`QrCodeGenerator.kt`)**
   - Encodes both LAN and Internet/DDNS/Relay addresses (`?lan=...&wan=...`).
   - Clients always try **LAN first (2.5s timeout)** and automatically fall back to the public/DDNS/relay address.
5. **Host Identity Fingerprint (`TlsIdentityManager.kt`)**
   - Persistent EC P-256 keypair wrapped in Android Keystore with SHA-256 fingerprint.
   - *Note*: Ktor's embedded CIO engine does not support JVM `sslConnector`, so WIFIChat uses application-layer **Hybrid PQC (X25519 + ML-KEM-768) + AES-256-GCM-AAD** across LAN and Internet connections (and supports HTTPS reverse proxies / DDNS / optional WebSocket Relay URLs).

## Real Network Reality: Home Wi-Fi vs Mobile Carrier CGNAT

- **Home Wi-Fi with Public IP + UPnP Enabled**: Works directly with **no third-party app**. WIFIChat opens the router port automatically and shares `http://<public-ip>:<port>` via Smart Invite QR Code.
- **Mobile Data / ISP Behind CGNAT (`100.64.0.0/10` or double-NAT)**: No phone app in the world can accept direct inbound TCP connections from the internet through a carrier's shared CGNAT firewall alone. WIFIChat detects this automatically, displays a clear CGNAT warning, and provides an **Optional WebSocket Relay / Custom DDNS URL** field as the fallback path.

## Build on GitHub Actions

Push to `main` — `.github/workflows/android.yml` builds with **JDK 17** and **Gradle 8.7** and uploads `WIFIChat-debug-apk`.
