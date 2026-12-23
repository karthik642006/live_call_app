# HOLOCALL – Phase 3 Real-Time AI Human Segmentation Architecture

## 1. AI Model Evaluation, Selection & Licensing

| Candidate | Execution | Footprint | Output Format | 16 KB Page Alignment | License | Decision |
|---|---|---|---|---|---|---|
| **MediaPipe `ImageSegmenter` + `selfie_segmenter.tflite` (FP16)** | On-device GPU Delegate + CPU Fallback | **244 KB** model | Float32 confidence mask (`MPImage.IMAGE_FORMAT_VEC32F1`, `[0.0..1.0]`) | Yes (`tasks-vision >= 0.10.26`) | **Apache 2.0** | **Selected** |
| MediaPipe `selfie_multiclass_256x256.tflite` | On-device GPU/CPU | 16.4 MB model | 6-class confidence masks | Yes | Apache 2.0 | Swappable later via `SegmentationModelManager` |
| ML Kit `segmentation-selfie:16.0.0-beta6` | On-device | Bundled SDK | Confidence ByteBuffer | Verify per release | Google ML Kit ToS | Rejected (ToS lock-in, less control over delegate swap) |
| ML Kit Subject Segmentation | Play Services | Dynamic | Static bitmap cutout | Play Services | Google APIs ToS | Rejected (static images only, ~200ms latency) |

**Verified Model Output Format**: `selfie_segmenter.tflite` does **not** output transparent video directly. Its embedded `labels.txt` contains a single `selfie` class and MediaPipe `ImageSegmenter` outputs a float32 confidence map (`256x256` scaled to input aspect ratio) representing foreground probability `[0.0..1.0]`. `ForegroundRenderer` converts this refined confidence map into per-pixel alpha transparency for local preview (Mode B) and Phase 4 AR readiness, or composites it over a solid/custom backdrop before WebRTC I420 encoding.

## 2. Pipeline Architecture

```
WebRTC CameraVideoCapturer (YUV I420 + sensor rotation)
  └─> ProcessingCapturerObserver -> SegmentationWebRTCAdapter
        ├─ Mode A (ORIGINAL): zero-copy pass-through (returns original VideoFrame)
        └─ Mode B / C:
             1. CameraFrameProcessor: normalizes rotation (0/90/180/270) -> pooled upright ARGB + aspect-preserved MPImage bitmap
             2. HumanSegmentationEngine (single-thread async worker, frame-conflating):
                  └─ SegmentationModelManager (MediaPipe VIDEO mode, GPU -> CPU fallback)
                  └─ MaskRefinementProcessor (3x3 tent smoothing + motion-adaptive temporal EMA + smoothstep edge curve)
             3. ForegroundRenderer (triple-buffered preview Bitmap + pooled composite ARGB):
                  ├─ Mode B (BACKGROUND_REMOVED): true alpha RGBA preview over checkerboard + studio void WebRTC I420
                  └─ Mode C (CUSTOM_BACKGROUND): alpha-blended custom background for both preview & WebRTC I420
             4. CameraFrameProcessor.argbToI420Buffer -> VideoFrame(rotation = 0) -> WebRTC encoder
```

### Key Safeguards
- **Zero UI blocking & zero frame queueing**: Inference runs on a dedicated `"HolocallSegInference"` thread guarded by `AtomicBoolean`. Outdated frames are never queued; rendering always composites immediately using the latest refined mask.
- **Thermal & performance protection**: Monitors `PowerManager.currentThermalStatus` (API 29+) and rolling inference EMA. Under thermal throttling or sustained slow inference (>65 ms), dynamically scales working buffers down (`2x`), throttles inference cadence (`1/2` frames), and falls back from GPU to CPU delegate cleanly.
- **Decoupled from Firebase**: Zero imports or references to Firestore or signalling inside `com.example.core.segmentation`.

## 3. WebRTC Integration Approach: A vs. B

| Criterion | Approach A: Process Before WebRTC Encoding (**Selected**) | Approach B: Separate Foreground + Alpha Mask Streams |
|---|---|---|
| **Network Bandwidth** | **Single video stream** (~0.5–1.5 Mbps); zero extra signalling or track overhead | High (+30–100% bitrate for packed double-height frame or secondary mask stream) |
| **Frame Rate** | **Single encode/decode pipeline**; higher sustained FPS on mid-range phones | Lower FPS due to double pixel count or dual hardware encoder contention |
| **Latency** | **Minimal**; foreground & background share the exact same encoded frame | Higher; requires RTP timestamp synchronization between RGB & mask streams |
| **Image Quality** | Edge feathering & de-fringing run on **uncompressed** camera frames before codec quantization | Lossy VP8/H264 compression on grayscale mask introduces boundary mosquito noise/halos |
| **Transparency Support** | Standard WebRTC `I420`/H264/VP8 has **no alpha channel**; composited on sender | Receiver reconstructs alpha (with codec artifacts) or uses double-height packing |
| **Android Performance** | Receiver does **zero extra ML or per-pixel compositing** work | Both sender and receiver incur extra pixel-blending and decoder memory pressure |

**Selection Rationale**: Approach A is selected for Phase 3 because it preserves Phase 2 calling reliability, bandwidth efficiency, and latency while proving real-time foreground isolation on live calls. Simultaneously, `ForegroundRenderer` produces true-alpha `ARGB_8888` foreground frames alongside `MaskRefinementProcessor` confidence masks, establishing the exact interface needed in **Phase 4 (Mobile AR Telepresence)** when remote or local AR placement requires alpha-masked foreground textures.

## 4. Physical Device Testing & Measurements

*Note: Inference latency (ms), GPU vs. CPU delegate selection, and actual segmentation/render FPS depend on real smartphone camera hardware and GPU drivers and must be recorded during two-device physical testing (e.g., inside the live telemetry bar on `SegmentationPreviewScreen` and the `AI` badge on `CallingScreen`).*
