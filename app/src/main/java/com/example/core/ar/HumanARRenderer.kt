package com.example.core.ar

import android.content.Context
import android.opengl.GLES11Ext
import android.opengl.GLES20
import android.opengl.GLSurfaceView
import android.opengl.Matrix
import android.os.SystemClock
import android.view.Display
import android.view.Surface
import android.hardware.display.DisplayManager
import com.google.ar.core.Coordinates2d
import com.google.ar.core.Frame
import com.google.ar.core.Plane
import com.google.ar.core.Pose
import com.google.ar.core.TrackingState
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.util.concurrent.ConcurrentLinkedQueue
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/**
 * Custom OpenGL ES 2.0 renderer for Phase 4 HOLOCALL AR Telepresence:
 * 1. ARCore rear camera background (`GL_TEXTURE_EXTERNAL_OES`)
 * 2. Translucent spatial floor/plane mesh & target placement reticle
 * 3. Grounded elliptical contact shadow
 * 4. Life-size upright remote caller foreground quad with synced alpha & optional DEPTH16 occlusion
 */
class HumanARRenderer(
    context: Context,
    private val controller: ARInteractionController
) : GLSurfaceView.Renderer {

    private sealed interface PendingGesture {
        data class Tap(val x: Float, val y: Float) : PendingGesture
        data class Drag(val x: Float, val y: Float) : PendingGesture
    }

    private val appContext = context.applicationContext
    private val displayManager = appContext.getSystemService(DisplayManager::class.java)
    private val pendingGestures = ConcurrentLinkedQueue<PendingGesture>()

    @Volatile
    var measuredArFps: Float = 0f
        private set

    private var viewportWidth = 1
    private var viewportHeight = 1
    private var lastFrameAtNs = 0L
    private var fpsEma = 0f
    private var lastEnvDispatchMs = 0L

    // GL handles
    private var cameraTextureId = 0
    private var humanTextureId = 0
    private var depthTextureId = 0

    private var cameraProgram = 0
    private var planeProgram = 0
    private var humanProgram = 0

    private var uploadedHumanVersion = -1L
    private var humanWidthPx = 480
    private var humanHeightPx = 640
    private var hasUploadedHumanTexture = false
    private var uploadedDepthVersion = -1L

    // Reusable matrices
    private val viewMatrix = FloatArray(16)
    private val projectionMatrix = FloatArray(16)
    private val modelMatrix = FloatArray(16)
    private val mvMatrix = FloatArray(16)
    private val mvpMatrix = FloatArray(16)

    // Reusable direct buffers for camera & depth UVs
    private val quadCoordsBuffer: FloatBuffer = createFloatBuffer(
        floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f, 1f, 1f)
    )
    private val cameraTexCoordsBuffer: FloatBuffer = createFloatBuffer(FloatArray(8))

    // Screen NDC basis points (-1,-1), (1,-1), (-1,1) -> DEPTH16 normalized UV transform
    private val basisNdcBuffer: FloatBuffer = createFloatBuffer(
        floatArrayOf(-1f, -1f, 1f, -1f, -1f, 1f)
    )
    private val basisUvBuffer: FloatBuffer = createFloatBuffer(
        floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f)
    )

    // Upright quad covering local x in [-0.5, 0.5], y in [0.0, 1.0], z = 0
    private val humanQuadVertices: FloatBuffer = createFloatBuffer(
        floatArrayOf(
            -0.5f, 0f, 0f,
            0.5f, 0f, 0f,
            -0.5f, 1f, 0f,
            0.5f, 1f, 0f
        )
    )
    private val humanQuadUvs: FloatBuffer = createFloatBuffer(
        floatArrayOf(
            0f, 1f,
            1f, 1f,
            0f, 0f,
            1f, 0f
        )
    )

    private var dynamicVertexBuffer: FloatBuffer = createFloatBuffer(FloatArray(128 * 3))

    fun enqueueTap(x: Float, y: Float) {
        pendingGestures.offer(PendingGesture.Tap(x, y))
    }

    fun enqueueDrag(x: Float, y: Float) {
        pendingGestures.offer(PendingGesture.Drag(x, y))
    }

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES20.glClearColor(0.03f, 0.05f, 0.09f, 1f)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
        GLES20.glEnable(GLES20.GL_BLEND)
        GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA)

        val texIds = IntArray(3)
        GLES20.glGenTextures(3, texIds, 0)
        cameraTextureId = texIds[0]
        humanTextureId = texIds[1]
        depthTextureId = texIds[2]

        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, humanTextureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTextureId)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_NEAREST)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE)
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE)

        cameraProgram = buildProgram(CAMERA_VERTEX_SHADER, CAMERA_FRAGMENT_SHADER)
        planeProgram = buildProgram(SOLID_VERTEX_SHADER, SOLID_FRAGMENT_SHADER)
        humanProgram = buildProgram(HUMAN_VERTEX_SHADER, HUMAN_FRAGMENT_SHADER)

        uploadedHumanVersion = -1L
        uploadedDepthVersion = -1L
        hasUploadedHumanTexture = false
        controller.sessionManager.setCameraTextureName(cameraTextureId)
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        GLES20.glViewport(0, 0, viewportWidth, viewportHeight)
        val rotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        controller.sessionManager.setDisplayGeometry(rotation, viewportWidth, viewportHeight)
        controller.onViewportChanged(viewportWidth, viewportHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT or GLES20.GL_DEPTH_BUFFER_BIT)
        recordArFps()

        val rotation = displayManager?.getDisplay(Display.DEFAULT_DISPLAY)?.rotation ?: Surface.ROTATION_0
        controller.sessionManager.setDisplayGeometry(rotation, viewportWidth, viewportHeight)

        val frame = controller.sessionManager.updateFrame() ?: return
        val session = controller.sessionManager.session ?: return

        if (frame.hasDisplayGeometryChanged() || cameraTexCoordsBuffer.get(0) == 0f && cameraTexCoordsBuffer.get(1) == 0f) {
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
                quadCoordsBuffer,
                Coordinates2d.TEXTURE_NORMALIZED,
                cameraTexCoordsBuffer
            )
            frame.transformCoordinates2d(
                Coordinates2d.OPENGL_NORMALIZED_DEVICE_COORDINATES,
                basisNdcBuffer,
                Coordinates2d.TEXTURE_NORMALIZED,
                basisUvBuffer
            )
        }

        // 1) Draw ARCore rear camera background
        drawCameraBackground()

        // 2) Update Depth occlusion frame if hardware-supported
        controller.depthOcclusionManager.updateFromFrame(frame)
        uploadLatestDepthTexture()
        uploadLatestHumanTexture()

        val camera = frame.camera
        camera.getViewMatrix(viewMatrix, 0)
        camera.getProjectionMatrix(projectionMatrix, 0, 0.1f, 30f)

        val planeSummary = controller.planeDetectionManager.collectTrackingPlanes(session)
        val centerHit = if (!controller.anchorPlacementManager.placementState.value.isPlaced) {
            controller.planeDetectionManager.hitTestPreferredSurface(
                frame = frame,
                screenX = viewportWidth * 0.5f,
                screenY = viewportHeight * 0.56f,
                allowVerticalFallback = false
            )
        } else {
            null
        }

        // Process any queued tap or drag gestures against this exact ARCore Frame
        processQueuedGestures(frame)

        // Dispatch throttled UI environment diagnostics
        val nowMs = SystemClock.elapsedRealtime()
        if (nowMs - lastEnvDispatchMs >= 160L) {
            lastEnvDispatchMs = nowMs
            val env = controller.environmentDetectionManager.analyzeFrame(
                frame = frame,
                planeSummary = planeSummary,
                isPlaced = controller.anchorPlacementManager.placementState.value.isPlaced,
                reticleValid = centerHit != null
            )
            controller.onEnvironmentEvaluated(env)
        }

        if (camera.trackingState != TrackingState.TRACKING) {
            return
        }

        // 3) Render detected planes & placement reticle when placing or dragging
        val placement = controller.anchorPlacementManager.placementState.value
        if (!placement.isPlaced) {
            drawPlanes(planeSummary.trackingPlanes)
            centerHit?.let { drawReticle(it.hitPose) }
        }

        // 4) Render anchored human telepresence quad
        val anchorPose = controller.anchorPlacementManager.updateAnchorSnapshot(frame)
        if (placement.isPlaced && anchorPose != null) {
            drawContactShadow(anchorPose, placement)
            if (hasUploadedHumanTexture) {
                val envLight = frame.lightEstimate.let {
                    if (it.state == com.google.ar.core.LightEstimate.State.VALID) {
                        it.pixelIntensity.coerceIn(0.60f, 1.15f)
                    } else {
                        1.0f
                    }
                }
                drawHumanQuad(anchorPose, camera.pose, placement, envLight)
            } else {
                drawReticle(anchorPose)
            }
        }
    }

    private fun processQueuedGestures(frame: Frame) {
        while (true) {
            val gesture = pendingGestures.poll() ?: break
            when (gesture) {
                is PendingGesture.Tap -> {
                    val hit = controller.planeDetectionManager.hitTestPreferredSurface(
                        frame = frame,
                        screenX = gesture.x,
                        screenY = gesture.y,
                        allowVerticalFallback = true
                    )
                    if (hit != null) {
                        controller.anchorPlacementManager.placeAtHit(hit, frame.camera.pose)
                    }
                }

                is PendingGesture.Drag -> {
                    val hit = controller.planeDetectionManager.hitTestPreferredSurface(
                        frame = frame,
                        screenX = gesture.x,
                        screenY = gesture.y,
                        allowVerticalFallback = false
                    )
                    if (hit != null) {
                        controller.anchorPlacementManager.repositionToHit(hit, frame.camera.pose)
                    }
                }
            }
        }
    }

    private fun uploadLatestHumanTexture() {
        val snap = controller.rendererAdapter.acquireLatestTextureSnapshot(uploadedHumanVersion) ?: return
        uploadedHumanVersion = snap.version
        humanWidthPx = snap.width
        humanHeightPx = snap.height

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, humanTextureId)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES20.GL_RGBA,
            snap.width,
            snap.height,
            0,
            GLES20.GL_RGBA,
            GLES20.GL_UNSIGNED_BYTE,
            snap.buffer
        )
        hasUploadedHumanTexture = true
    }

    private fun uploadLatestDepthTexture() {
        val depthSnap = controller.depthOcclusionManager.latestSnapshot() ?: return
        if (depthSnap.version == uploadedDepthVersion) return
        uploadedDepthVersion = depthSnap.version

        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTextureId)
        GLES20.glPixelStorei(GLES20.GL_UNPACK_ALIGNMENT, 1)
        GLES20.glTexImage2D(
            GLES20.GL_TEXTURE_2D,
            0,
            GLES20.GL_LUMINANCE_ALPHA,
            depthSnap.width,
            depthSnap.height,
            0,
            GLES20.GL_LUMINANCE_ALPHA,
            GLES20.GL_UNSIGNED_BYTE,
            depthSnap.depth16Buffer
        )
    }

    private fun drawCameraBackground() {
        GLES20.glDisable(GLES20.GL_DEPTH_TEST)
        GLES20.glDepthMask(false)

        GLES20.glUseProgram(cameraProgram)
        val posLoc = GLES20.glGetAttribLocation(cameraProgram, "a_Position")
        val uvLoc = GLES20.glGetAttribLocation(cameraProgram, "a_TexCoord")
        val texLoc = GLES20.glGetUniformLocation(cameraProgram, "u_CameraTexture")

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES, cameraTextureId)
        GLES20.glUniform1i(texLoc, 0)

        quadCoordsBuffer.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 2, GLES20.GL_FLOAT, false, 0, quadCoordsBuffer)

        cameraTexCoordsBuffer.position(0)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 0, cameraTexCoordsBuffer)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(uvLoc)
        GLES20.glDepthMask(true)
        GLES20.glEnable(GLES20.GL_DEPTH_TEST)
    }

    private fun drawPlanes(planes: List<Plane>) {
        if (planes.isEmpty()) return
        GLES20.glDepthMask(false)
        GLES20.glUseProgram(planeProgram)

        val posLoc = GLES20.glGetAttribLocation(planeProgram, "a_Position")
        val mvpLoc = GLES20.glGetUniformLocation(planeProgram, "u_MvpMatrix")
        val colorLoc = GLES20.glGetUniformLocation(planeProgram, "u_Color")

        for (plane in planes) {
            val poly = plane.polygon
            if (poly.limit() < 6) continue
            val vertexCount = poly.limit() / 2 + 2
            ensureDynamicVertexCapacity(vertexCount * 3)

            dynamicVertexBuffer.clear()
            // Center point
            dynamicVertexBuffer.put(0f)
            dynamicVertexBuffer.put(0f)
            dynamicVertexBuffer.put(0f)

            poly.rewind()
            while (poly.hasRemaining()) {
                val px = poly.get()
                val pz = poly.get()
                dynamicVertexBuffer.put(px)
                dynamicVertexBuffer.put(0f)
                dynamicVertexBuffer.put(pz)
            }
            poly.rewind()
            dynamicVertexBuffer.put(poly.get())
            dynamicVertexBuffer.put(poly.get().let { 0f })
            poly.rewind()
            poly.get()
            dynamicVertexBuffer.put(poly.get())
            dynamicVertexBuffer.flip()

            plane.centerPose.toMatrix(modelMatrix, 0)
            Matrix.multiplyMM(mvMatrix, 0, viewMatrix, 0, modelMatrix, 0)
            Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, mvMatrix, 0)

            GLES20.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
            if (plane.type == Plane.Type.VERTICAL) {
                GLES20.glUniform4f(colorLoc, 0.51f, 0.55f, 0.97f, 0.14f)
            } else {
                GLES20.glUniform4f(colorLoc, 0.13f, 0.83f, 0.93f, 0.18f)
            }

            GLES20.glEnableVertexAttribArray(posLoc)
            GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, 0, dynamicVertexBuffer)
            GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, vertexCount)
            GLES20.glDisableVertexAttribArray(posLoc)
        }
        GLES20.glDepthMask(true)
    }

    private fun drawReticle(pose: Pose) {
        val segments = 32
        val radius = 0.24f
        ensureDynamicVertexCapacity((segments + 2) * 3)
        dynamicVertexBuffer.clear()
        for (i in 0..segments) {
            val angle = (2.0 * PI * i) / segments
            dynamicVertexBuffer.put((radius * cos(angle)).toFloat())
            dynamicVertexBuffer.put(0.004f)
            dynamicVertexBuffer.put((radius * sin(angle)).toFloat())
        }
        dynamicVertexBuffer.flip()

        pose.toMatrix(modelMatrix, 0)
        Matrix.multiplyMM(mvMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, mvMatrix, 0)

        GLES20.glDepthMask(false)
        GLES20.glUseProgram(planeProgram)
        val posLoc = GLES20.glGetAttribLocation(planeProgram, "a_Position")
        val mvpLoc = GLES20.glGetUniformLocation(planeProgram, "u_MvpMatrix")
        val colorLoc = GLES20.glGetUniformLocation(planeProgram, "u_Color")

        GLES20.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniform4f(colorLoc, 0.13f, 0.83f, 0.93f, 0.92f)
        GLES20.glLineWidth(5f)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, 0, dynamicVertexBuffer)
        GLES20.glDrawArrays(GLES20.GL_LINE_STRIP, 0, segments + 1)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDepthMask(true)
    }

    private fun drawContactShadow(anchorPose: Pose, placement: ARPlacementState) {
        val segments = 24
        val radius = (0.34f * placement.scaleFactor).coerceIn(0.18f, 0.55f)
        ensureDynamicVertexCapacity((segments + 2) * 3)
        dynamicVertexBuffer.clear()
        dynamicVertexBuffer.put(0f)
        dynamicVertexBuffer.put(0.003f)
        dynamicVertexBuffer.put(0f)
        for (i in 0..segments) {
            val angle = (2.0 * PI * i) / segments
            dynamicVertexBuffer.put((radius * cos(angle)).toFloat())
            dynamicVertexBuffer.put(0.003f)
            dynamicVertexBuffer.put((radius * sin(angle)).toFloat())
        }
        dynamicVertexBuffer.flip()

        anchorPose.toMatrix(modelMatrix, 0)
        Matrix.multiplyMM(mvMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, mvMatrix, 0)

        GLES20.glDepthMask(false)
        GLES20.glUseProgram(planeProgram)
        val posLoc = GLES20.glGetAttribLocation(planeProgram, "a_Position")
        val mvpLoc = GLES20.glGetUniformLocation(planeProgram, "u_MvpMatrix")
        val colorLoc = GLES20.glGetUniformLocation(planeProgram, "u_Color")

        GLES20.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniform4f(colorLoc, 0.02f, 0.03f, 0.05f, 0.34f)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, 0, dynamicVertexBuffer)
        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_FAN, 0, segments + 2)
        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDepthMask(true)
    }

    private fun drawHumanQuad(
        anchorPose: Pose,
        cameraPose: Pose,
        placement: ARPlacementState,
        lightIntensity: Float
    ) {
        val heightMeters = placement.effectiveHeightMeters
        val aspect = if (humanHeightPx > 0) {
            (humanWidthPx.toFloat() / humanHeightPx.toFloat()).coerceIn(0.35f, 1.8f)
        } else {
            0.75f
        }
        val widthMeters = heightMeters * aspect

        val billboardYaw = if (placement.autoBillboardFacing) {
            val dx = cameraPose.tx() - anchorPose.tx()
            val dz = cameraPose.tz() - anchorPose.tz()
            (atan2(dx.toDouble(), dz.toDouble()) * (180.0 / PI)).toFloat()
        } else {
            0f
        }

        Matrix.setIdentityM(modelMatrix, 0)
        Matrix.translateM(
            modelMatrix,
            0,
            anchorPose.tx(),
            anchorPose.ty() + placement.verticalOffsetMeters,
            anchorPose.tz()
        )
        Matrix.rotateM(modelMatrix, 0, billboardYaw + placement.yawDegrees, 0f, 1f, 0f)
        Matrix.scaleM(modelMatrix, 0, widthMeters, heightMeters, 1f)

        Matrix.multiplyMM(mvMatrix, 0, viewMatrix, 0, modelMatrix, 0)
        Matrix.multiplyMM(mvpMatrix, 0, projectionMatrix, 0, mvMatrix, 0)

        GLES20.glDepthMask(false)
        GLES20.glUseProgram(humanProgram)

        val posLoc = GLES20.glGetAttribLocation(humanProgram, "a_Position")
        val uvLoc = GLES20.glGetAttribLocation(humanProgram, "a_TexCoord")
        val mvpLoc = GLES20.glGetUniformLocation(humanProgram, "u_MvpMatrix")
        val mvLoc = GLES20.glGetUniformLocation(humanProgram, "u_MvMatrix")
        val humanTexLoc = GLES20.glGetUniformLocation(humanProgram, "u_HumanTexture")
        val depthTexLoc = GLES20.glGetUniformLocation(humanProgram, "u_DepthTexture")
        val depthEnabledLoc = GLES20.glGetUniformLocation(humanProgram, "u_DepthEnabled")
        val lightLoc = GLES20.glGetUniformLocation(humanProgram, "u_LightIntensity")
        val uvOriginLoc = GLES20.glGetUniformLocation(humanProgram, "u_DepthUvOrigin")
        val uvDxLoc = GLES20.glGetUniformLocation(humanProgram, "u_DepthUvDx")
        val uvDyLoc = GLES20.glGetUniformLocation(humanProgram, "u_DepthUvDy")

        GLES20.glUniformMatrix4fv(mvpLoc, 1, false, mvpMatrix, 0)
        GLES20.glUniformMatrix4fv(mvLoc, 1, false, mvMatrix, 0)
        GLES20.glUniform1f(lightLoc, lightIntensity)

        val depthActive = controller.depthOcclusionManager.isDepthFrameCurrentlyActive &&
            controller.depthOcclusionManager.isDepthEnabledByUser &&
            uploadedDepthVersion > 0L
        GLES20.glUniform1f(depthEnabledLoc, if (depthActive) 1f else 0f)

        val u0 = basisUvBuffer.get(0)
        val v0 = basisUvBuffer.get(1)
        val ux = basisUvBuffer.get(2)
        val vx = basisUvBuffer.get(3)
        val uy = basisUvBuffer.get(4)
        val vy = basisUvBuffer.get(5)
        GLES20.glUniform2f(uvOriginLoc, u0, v0)
        GLES20.glUniform2f(uvDxLoc, ux - u0, vx - v0)
        GLES20.glUniform2f(uvDyLoc, uy - u0, vy - v0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE0)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, humanTextureId)
        GLES20.glUniform1i(humanTexLoc, 0)

        GLES20.glActiveTexture(GLES20.GL_TEXTURE1)
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, depthTextureId)
        GLES20.glUniform1i(depthTexLoc, 1)

        humanQuadVertices.position(0)
        GLES20.glEnableVertexAttribArray(posLoc)
        GLES20.glVertexAttribPointer(posLoc, 3, GLES20.GL_FLOAT, false, 0, humanQuadVertices)

        humanQuadUvs.position(0)
        GLES20.glEnableVertexAttribArray(uvLoc)
        GLES20.glVertexAttribPointer(uvLoc, 2, GLES20.GL_FLOAT, false, 0, humanQuadUvs)

        GLES20.glDrawArrays(GLES20.GL_TRIANGLE_STRIP, 0, 4)

        GLES20.glDisableVertexAttribArray(posLoc)
        GLES20.glDisableVertexAttribArray(uvLoc)
        GLES20.glDepthMask(true)
    }

    private fun ensureDynamicVertexCapacity(floatsNeeded: Int) {
        if (dynamicVertexBuffer.capacity() < floatsNeeded) {
            dynamicVertexBuffer = createFloatBuffer(FloatArray(floatsNeeded * 2))
        }
    }

    private fun recordArFps() {
        val now = SystemClock.elapsedRealtimeNanos()
        if (lastFrameAtNs > 0L) {
            val dt = (now - lastFrameAtNs) / 1_000_000_000f
            if (dt > 0f) {
                val instant = (1f / dt).coerceIn(0f, 120f)
                fpsEma = if (fpsEma == 0f) instant else fpsEma * 0.85f + instant * 0.15f
                measuredArFps = fpsEma
            }
        }
        lastFrameAtNs = now
    }

    private fun createFloatBuffer(data: FloatArray): FloatBuffer {
        return ByteBuffer.allocateDirect(data.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply {
                put(data)
                position(0)
            }
    }

    private fun buildProgram(vertexSrc: String, fragmentSrc: String): Int {
        val vs = compileShader(GLES20.GL_VERTEX_SHADER, vertexSrc)
        val fs = compileShader(GLES20.GL_FRAGMENT_SHADER, fragmentSrc)
        val prog = GLES20.glCreateProgram()
        GLES20.glAttachShader(prog, vs)
        GLES20.glAttachShader(prog, fs)
        GLES20.glLinkProgram(prog)
        GLES20.glDeleteShader(vs)
        GLES20.glDeleteShader(fs)
        return prog
    }

    private fun compileShader(type: Int, src: String): Int {
        val shader = GLES20.glCreateShader(type)
        GLES20.glShaderSource(shader, src)
        GLES20.glCompileShader(shader)
        return shader
    }

    private companion object {
        const val CAMERA_VERTEX_SHADER = """
            attribute vec2 a_Position;
            attribute vec2 a_TexCoord;
            varying vec2 v_TexCoord;
            void main() {
                gl_Position = vec4(a_Position, 0.0, 1.0);
                v_TexCoord = a_TexCoord;
            }
        """

        const val CAMERA_FRAGMENT_SHADER = """
            #extension GL_OES_EGL_image_external : require
            precision mediump float;
            uniform samplerExternalOES u_CameraTexture;
            varying vec2 v_TexCoord;
            void main() {
                gl_FragColor = texture2D(u_CameraTexture, v_TexCoord);
            }
        """

        const val SOLID_VERTEX_SHADER = """
            uniform mat4 u_MvpMatrix;
            attribute vec3 a_Position;
            void main() {
                gl_Position = u_MvpMatrix * vec4(a_Position, 1.0);
            }
        """

        const val SOLID_FRAGMENT_SHADER = """
            precision mediump float;
            uniform vec4 u_Color;
            void main() {
                gl_FragColor = u_Color;
            }
        """

        const val HUMAN_VERTEX_SHADER = """
            uniform mat4 u_MvpMatrix;
            uniform mat4 u_MvMatrix;
            attribute vec3 a_Position;
            attribute vec2 a_TexCoord;
            varying vec2 v_TexCoord;
            varying vec4 v_ClipPos;
            varying float v_ViewDepthM;
            void main() {
                vec4 worldPos = vec4(a_Position, 1.0);
                vec4 viewPos = u_MvMatrix * worldPos;
                v_ViewDepthM = -viewPos.z;
                vec4 clipPos = u_MvpMatrix * worldPos;
                v_ClipPos = clipPos;
                v_TexCoord = a_TexCoord;
                gl_Position = clipPos;
            }
        """

        const val HUMAN_FRAGMENT_SHADER = """
            precision mediump float;
            uniform sampler2D u_HumanTexture;
            uniform sampler2D u_DepthTexture;
            uniform float u_DepthEnabled;
            uniform float u_LightIntensity;
            uniform vec2 u_DepthUvOrigin;
            uniform vec2 u_DepthUvDx;
            uniform vec2 u_DepthUvDy;
            varying vec2 v_TexCoord;
            varying vec4 v_ClipPos;
            varying float v_ViewDepthM;

            void main() {
                vec4 humanSample = texture2D(u_HumanTexture, v_TexCoord);
                float alpha = humanSample.a;
                if (alpha < 0.04) discard;

                if (u_DepthEnabled > 0.5 && v_ClipPos.w > 0.001) {
                    vec2 ndc = v_ClipPos.xy / v_ClipPos.w;
                    vec2 screen01 = ndc * 0.5 + 0.5;
                    vec2 depthUv = u_DepthUvOrigin + screen01.x * u_DepthUvDx + screen01.y * u_DepthUvDy;
                    vec4 packedDepth = texture2D(u_DepthTexture, clamp(depthUv, 0.0, 1.0));
                    float realDepthM = (packedDepth.r * 255.0 + packedDepth.a * 65280.0) * 0.001;
                    if (realDepthM > 0.12 && realDepthM < 7.5) {
                        float visibility = smoothstep(v_ViewDepthM - 0.14, v_ViewDepthM - 0.02, realDepthM);
                        alpha *= visibility;
                        if (alpha < 0.03) discard;
                    }
                }

                vec3 litRgb = clamp(humanSample.rgb * mix(1.0, u_LightIntensity, 0.35), 0.0, 1.0);
                gl_FragColor = vec4(litRgb, alpha);
            }
        """
    }
}
