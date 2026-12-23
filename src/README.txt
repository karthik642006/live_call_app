HOLOCALL Debug APK & AAB (Phase 4)
==================================

Files in this folder on disk:
- src/HOLOCALL.apk (~109 MB, debug-signed)
- src/HOLOCALL.aab (~59 MB, debug-signed)

Standard Gradle outputs:
- app/build/outputs/apk/debug/app-debug.apk
- app/build/outputs/bundle/debug/app-debug.aab

Why you may not see .apk / .aab files in the AI Studio code explorer:
- The browser code explorer hides binary .apk and .aab files.
- Even though HOLOCALL.apk and HOLOCALL.aab exist here in the container workspace, you cannot download them directly from the file tree.

How to download and install on two Android phones:
1. Open the Settings menu in AI Studio to generate/download the APK or AAB.
2. Or export the project as a ZIP and unzip it on your computer to find src/HOLOCALL.apk and src/HOLOCALL.aab.
3. Install HOLOCALL.apk on both Android phones to test real-time WebRTC calling, Phase 3 AI human segmentation, and Phase 4 AR telepresence.

Note on Play Store release signing:
- A Play Store production release-signed .aab/.apk requires your upload keystore (KEYSTORE_PATH / my-upload-key.jks, STORE_PASSWORD, KEY_PASSWORD). Only debug-signed builds can be generated in this workspace without private keystore credentials.
