# USBData v0.1.1 — AOA connection probe
Experimental Android-to-Android USB connection and synthetic benchmark. Not a file-transfer app yet.
Install the same debug APK on both Android devices. Open both apps, connect a USB-C data cable, enable OTG if necessary. Tap HOST on the device in host role. After AOA START and re-enumeration, tap ACCESSORY on the other device, then HOST again. Grant USB permissions. Copy logs from both devices. Reverse the USB role and repeat. Keep app visible. Cancel and unplug if blocked. No network, root, ADB, or file storage permissions are requested.
Benchmark sends 8 MiB of deterministic bytes each way with data comparison and SHA-256. Throughput includes generation/hash overhead; it is not raw bus speed or storage throughput.
AOA support, USB role switching, re-enumeration, accessory read cancellation, and physical throughput require real hardware. No runtime claims before testing. 
Build: JDK 17, Gradle 8.9, SDK 35, AGP 8.7.3. Run gradle :app:assembleDebug.

CI artifact: USBData-v0.1.1 (debug APK and SHA256SUMS.txt). The main branch is intentionally unchanged.

## V0.1.1 evidence-driven fix
Host selection ignores unrelated USB storage and logs every interface. Observed topology: Redmi Pad 2 host; Xiaomi 13T device 2717:ff48 (MTP+ADB), alongside mass storage 349c:0418. AOA candidate 18d1:2d00/2d01. Only one phone candidate may be selected; no arbitrary control transfers to storage. Manual second HOST tap after re-enumeration is intentional. Historical AOA transitions do not prove USBData payload transfer. Both devices must run the same APK and competing USB apps should be closed. No source or device logs containing serial numbers are committed.

CI artifact: USBData-v0.1.1 (APK and checksum).

## V0.1.2
Host log confirmed AOA v2, 18d1:2d01, 512-byte endpoints, host TX 8 MiB at 10.79 MB/s, then zero-byte IN completion. No receiver log was available. Candidate fixes: bounded IN zero-length handling, non-multiple-of-512/64 frame lengths (16383 data and 63 control), 16KiB accessory read buffer with retained overflow, explicit per-phase remote SHA-256 ACK, package-scoped mutable USB permission callback, and phase diagnostics. Protocol is incompatible with v0.1.1: install same version on both peers. 8388096 bytes per direction. Failure requires manual unplug/reconnect; no arbitrary retransmission. Build is not physical validation.

CI artifact: USBData-v0.1.2 (APK and checksum).
