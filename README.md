# USBData v0.1.0 — AOA connection probe
Experimental Android-to-Android USB connection and synthetic benchmark. Not a file-transfer app yet.
Install the same debug APK on both Android devices. Open both apps, connect a USB-C data cable, enable OTG if necessary. Tap HOST on the device in host role. After AOA START and re-enumeration, tap ACCESSORY on the other device, then HOST again. Grant USB permissions. Copy logs from both devices. Reverse the USB role and repeat. Keep app visible. Cancel and unplug if blocked. No network, root, ADB, or file storage permissions are requested.
Benchmark sends 8 MiB of deterministic bytes each way with data comparison and SHA-256. Throughput includes generation/hash overhead; it is not raw bus speed or storage throughput.
AOA support, USB role switching, re-enumeration, accessory read cancellation, and physical throughput require real hardware. No runtime claims before testing. 
Build: JDK 17, Gradle 8.9, SDK 35, AGP 8.7.3. Run gradle :app:assembleDebug.

CI artifact: USBData-v0.1.0 (debug APK and SHA256SUMS.txt). The main branch is intentionally unchanged.
