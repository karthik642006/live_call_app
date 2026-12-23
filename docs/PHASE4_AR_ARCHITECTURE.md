# HOLOCALL Phase 4 – Real-Time Mobile AR Telepresence Architecture

## 1. System Overview
Phase 4 renders the remote segmented caller from Phase 3 directly inside the receiver's physical space through the smartphone's rear camera using **Google ARCore (`1.48.0`)** and **OpenGL ES 2.0 (`GLSurfaceView`)**, integrated into Jetpack Compose without altering Phase 1–3 WebRTC/Firestore signalling.

```
[Caller Phone - Person A]                          [Receiver Phone - Person B]
 Front Camera -> WebRTC Capture Thread              Rear Camera (ARCore Session + Depth16)
      |                                                       |
      v                                                       v
 HumanSegmentationEngine                             PlaneDetectionManager (Horiz + Vert)
 (MediaPipe Selfie Segmenter)                        AnchorPlacementManager (Est 1.70 m)
      |                                                       |
      v (AR_ALPHA_PACK via DataChannel trigger)               v
 ARAlphaPackCodec (Top RGB + Bottom Y-Alpha)         SegmentationRendererAdapter
      |                                              (Unpack Alpha or Rx Fallback Seg)
      v                                                       |
 WebRTC VP8/H264 Video + Opus Audio   ===========>   HumanARRenderer (GLSurfaceView + GLSL)
   + DataChannel ("holocall_ar_sync")                + Optional Hardware Depth Occlusion
```

## 2. ARCore & Rendering Architecture (`com.example.core.ar`)
- **`ARSessionManager`**: Probes `ArCoreApk.checkAvailability()`, triggers Play Services for AR install prompt if needed, configures `HORIZONTAL_AND_VERTICAL` plane finding, `LATEST_CAMERA_IMAGE`, `AUTO` focus, ambient light estimation, and `Config.DepthMode.AUTOMATIC` when supported.
- **`EnvironmentDetectionManager`**: Converts ARCore tracking state, tracking failure reasons (`INSUFFICIENT_LIGHT`, `EXCESSIVE_MOTION`, `INSUFFICIENT_FEATURES`, `CAMERA_UNAVAILABLE`), ambient light intensity, and plane counts into real-time user prompts.
- **`PlaneDetectionManager`**: Tracks active horizontal upward and vertical planes, running hit-tests biased toward floor/horizontal surfaces.
- **`AnchorPlacementManager`**: Owns ARCore `Anchor` creation, repositioning, removal, configurable estimated height (`Est. 1.70 m`), pinch scale (`0.50x–1.65x`), vertical offset (`-0.35m..+0.65m`), and Y-axis yaw rotation.
- **`DepthOcclusionManager`**: Acquires 16-bit ARCore depth maps (`acquireDepthImage16Bits()`) when supported, packs `DEPTH16` into `GL_LUMINANCE_ALPHA`, and passes ARCore's display UV basis matrix to the GLSL shader for soft foreground-vs-scene depth occlusion. Automatically falls back with a clear badge (`No Depth`) when hardware depth is unsupported.
- **`HumanARRenderer`**: Single OpenGL ES 2.0 `GLSurfaceView.Renderer` drawing the rear camera OES feed, cyan plane polygons, target placement reticle, ground contact shadow, and the upright anchored caller quad with dynamic ambient lighting and depth occlusion.
- **`WebRTCIntegrationManager` & `SegmentationRendererAdapter`**:
  - Coordinates the `"holocall_ar_sync"` WebRTC DataChannel (`ar_state` / `ar_ack`).
  - Pauses the Receiver's own WebRTC `CameraVideoCapturer` while ARCore owns the rear camera (`pauseLocalCameraForAr()` / `resumeLocalCameraAfterAr()`), preventing `CAMERA_IN_USE` failures while preserving live audio and remote video.
  - Queries genuine `RTCStatsReport` metrics (bitrate kbps, RTT ms, remote FPS).
- **`ARInteractionController`**: State holder orchestrating gestures (tap-to-place, drag-to-reposition, pinch-to-scale, two-finger twist-to-rotate) and clean exit back to 2D video calling.

## 3. Synchronized Foreground + Alpha Transport (`ARAlphaPackCodec`)
- Because WebRTC I420 video tracks have no alpha channel and dual-stream tracks introduce RTP frame/mask desynchronization, HOLOCALL packs an upright color foreground (`top 2/3`) and limited-range luminance mask (`bottom 1/3`, `Y in 16..235`, `U=V=128`) into a single hardware-encodable I420 frame whenever the peer activates AR Mode.
- **2 px foreground edge-color dilation** into low-alpha border pixels eliminates dark chroma subsampling halos around hair and shoulders.
- **Fallback**: If incoming video frames do not contain a packed neutral-chroma alpha strip, `SegmentationRendererAdapter` runs local on-device segmentation (`Rx Cutout`) so the caller is still isolated in AR.

## 4. Known Physical Limitations & Honest Disclaimers
- **Estimated Real-World Scale**: Monocular 2D video has no real metric height; HOLOCALL defaults to a configurable **Est. 1.70 m** standing height calibrated via pinch/slider controls.
- **Occlusion Scope**: Real physical occlusion requires a device that supports `ARCore Depth API (AUTOMATIC)`. Devices without Depth API support display `No Depth` and render the caller cleanly without scene-depth clipping.
- **Emulator vs Real Hardware**: ARCore tracking, rear-camera capture, two-phone WebRTC audio/video + AR alpha packing, and Depth16 occlusion must be validated on two physical Android devices.

## 5. Production Release Signing Note
- Release builds in `app/build.gradle.kts` read `KEYSTORE_PATH` (default `my-upload-key.jks`), `STORE_PASSWORD`, and `KEY_PASSWORD`. Supply your Play App Signing upload keystore via environment variables before running `./gradlew :app:bundleRelease :app:assembleRelease`. Debug builds (`HOLOCALL.apk` / `HOLOCALL.aab`) are generated and verified with the project debug keystore.
