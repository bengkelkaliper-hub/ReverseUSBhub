# USBData v0.2.0 — experimental real file transfer

Install the same APK on both devices. Select Send files and 1–100 files on sender; Receive files and a writable folder (Storage Access Framework) on receiver. Press HOST on tablet, after AOA START press ACCESSORY on phone, then HOST on tablet. Either side may send. Baseline benchmark preserves the v0.1.2 workload after new session negotiation. Fast benchmark uses precomputed frames (~64 MiB each way), not the same workload. Keep screens on and app visible. No root or network permission.

Stable path preserves 16383-byte frames and buffered accessory reads. Turbo (host checkbox) experiments with four asynchronous direct-buffer requests; short/zero completions abort, no unsafe automatic retry. Reset cable and use Stable if Turbo fails. Buffered file I/O 256 KiB, four reusable frames, 64-bit lengths up to 1 TiB protocol limit, sender/receiver SHA-256, temporary files renamed after close and digest verification; no disk readback or fsync guarantee. Folder provider must support create/write/rename/delete, source size must be known. Partial cleanup best effort; already completed files retained; no resume, encryption, background transfer or wireless yet. Use a new empty local folder and sufficient free space. Actual large-file speed, Turbo stability, provider behavior and >4 GiB transfer not yet tested. V0.1.2 reference: phone RX 11.65/10.16 MB/s, phone TX 5.85/5.76 MB/s, two verified synthetic sessions. New protocol incompatible with earlier APKs. Original branches and main remain unchanged.

CI runs pure-Java stream regression tests and Android build. Hardware USB is not simulated by these tests.

CI artifact: USBData-v0.2.0 (APK and checksum).

## V0.2.1 — UI refresh
Original USBData blue/white UI inspired by the Send/Receive-first pattern of SHAREit. Native Android widgets; no third-party dependencies or ads. Home, live local USB detection, file/folder picker, automatic role suggestion with manual HOST/ACCESSORY override, progress card, benchmark chooser and diagnostics dialog. USB transport methods and TransferEngine.java retained; protocol 3 unchanged. UI status is detection, not proof of completed handshake. No new speed claims. System SAF picker retained; no custom media browser, transfer history database, wireless features or background service. Screen layout and runtime require device testing.

CI artifact: USBData-v0.2.1 (APK and checksum).

## V0.2.2 — native file picker
Five tabs with search and multi-selection across tabs. MediaStore lists permitted media; SAF browsing covers other documents. Installed launcher apps with readable original APKs can be selected; split APKs are grouped for selection but transferred as separate package-prefixed APK components. No app data, no universal APK generation, no installer. No all-files access. Maximum 100 components. Media thumbnails not implemented. Protocol and Turbo unchanged; runtime Android validation pending.

## ShareC v0.3.0
Rebrand and simplified blue/white infinity cable vector launcher icon. Package ID and AOA USBData/PhoneBridge identifiers retained for compatibility. Automatic public Download/ShareC storage via MediaStore pending files on Android 10+, legacy public Downloads with permission on Android 8/9. Folder appears at first receive. Stable and Turbo retained. HyperTurbo host uses 32-frame windows, refills requests within each window, tests depth 4/8/16 over four windows each direction, chooses best measured USB-window rate; heuristic, not guaranteed optimal. Two-window storage/hash pipeline on HyperTurbo host, 16383-byte wire frames unchanged. No automatic retransmission after errors. No simultaneous bidirectional file transfer, resume, native, USB Ethernet or Wi-Fi hybrid yet. Real device and storage validation required.
