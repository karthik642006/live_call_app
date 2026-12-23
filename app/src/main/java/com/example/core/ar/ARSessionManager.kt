package com.example.core.ar

import android.app.Activity
import android.content.Context
import android.util.Log
import com.google.ar.core.ArCoreApk
import com.google.ar.core.Config
import com.google.ar.core.Frame
import com.google.ar.core.Session
import com.google.ar.core.exceptions.CameraNotAvailableException
import com.google.ar.core.exceptions.UnavailableApkTooOldException
import com.google.ar.core.exceptions.UnavailableArcoreNotInstalledException
import com.google.ar.core.exceptions.UnavailableDeviceNotCompatibleException
import com.google.ar.core.exceptions.UnavailableSdkTooOldException
import com.google.ar.core.exceptions.UnavailableUserDeclinedInstallationException

/**
 * Owns the ARCore [Session] lifecycle, device availability probing, and safe configuration
 * (horizontal + vertical planes, auto focus, and automatic Depth API when hardware supports it).
 */
class ARSessionManager(
    context: Context
) {
    private val appContext = context.applicationContext
    private val lock = Any()

    @Volatile
    var session: Session? = null
        private set

    @Volatile
    var isDepthSupported: Boolean = false
        private set

    private var installRequestedOnce = false
    private var attachedTextureId: Int = -1
    private var viewportRotation: Int = 0
    private var viewportWidth: Int = 0
    private var viewportHeight: Int = 0
    private var isResumed: Boolean = false

    sealed class ResumeOutcome {
        data class Ready(val depthSupported: Boolean) : ResumeOutcome()
        data object InstallPromptShown : ResumeOutcome()
        data class Unsupported(val reason: String) : ResumeOutcome()
        data class Error(val message: String) : ResumeOutcome()
    }

    fun checkCompatibility(): ArCoreApk.Availability {
        return runCatching {
            ArCoreApk.getInstance().checkAvailability(appContext)
        }.getOrDefault(ArCoreApk.Availability.UNSUPPORTED_DEVICE_NOT_CAPABLE)
    }

    fun resumeSession(activity: Activity?): ResumeOutcome = synchronized(lock) {
        val availability = checkCompatibility()
        if (availability.isUnsupported) {
            return ResumeOutcome.Unsupported(
                "This device does not support Google Play Services for AR (ARCore)."
            )
        }

        if (session == null) {
            if (activity != null) {
                try {
                    val installStatus = ArCoreApk.getInstance().requestInstall(
                        activity,
                        !installRequestedOnce
                    )
                    if (installStatus == ArCoreApk.InstallStatus.INSTALL_REQUESTED) {
                        installRequestedOnce = true
                        return ResumeOutcome.InstallPromptShown
                    }
                } catch (_: UnavailableUserDeclinedInstallationException) {
                    return ResumeOutcome.Unsupported(
                        "Google Play Services for AR installation was declined."
                    )
                } catch (_: UnavailableDeviceNotCompatibleException) {
                    return ResumeOutcome.Unsupported(
                        "This device hardware is not compatible with ARCore."
                    )
                } catch (err: Exception) {
                    return ResumeOutcome.Error(
                        err.localizedMessage ?: "Unable to verify ARCore services."
                    )
                }
            }

            try {
                val created = Session(appContext)
                configureSession(created, depthEnabled = true)
                session = created
            } catch (_: UnavailableArcoreNotInstalledException) {
                return ResumeOutcome.Unsupported(
                    "Google Play Services for AR is required for AR telepresence."
                )
            } catch (_: UnavailableDeviceNotCompatibleException) {
                return ResumeOutcome.Unsupported(
                    "ARCore is unsupported on this smartphone."
                )
            } catch (_: UnavailableApkTooOldException) {
                return ResumeOutcome.Unsupported(
                    "Please update Google Play Services for AR to use AR mode."
                )
            } catch (_: UnavailableSdkTooOldException) {
                return ResumeOutcome.Unsupported(
                    "ARCore SDK requires a newer AR runtime."
                )
            } catch (err: Exception) {
                return ResumeOutcome.Error(
                    err.localizedMessage ?: "Failed to create ARCore session."
                )
            }
        }

        val activeSession = session ?: return ResumeOutcome.Error("AR session unavailable")
        if (attachedTextureId >= 0) {
            activeSession.setCameraTextureName(attachedTextureId)
        }
        if (viewportWidth > 0 && viewportHeight > 0) {
            activeSession.setDisplayGeometry(viewportRotation, viewportWidth, viewportHeight)
        }

        return try {
            activeSession.resume()
            isResumed = true
            ResumeOutcome.Ready(depthSupported = isDepthSupported)
        } catch (err: CameraNotAvailableException) {
            Log.e(TAG, "Rear camera unavailable for ARCore", err)
            ResumeOutcome.Error("Camera is busy or unavailable for AR mode.")
        } catch (err: Exception) {
            Log.e(TAG, "ARCore resume failed", err)
            ResumeOutcome.Error(err.localizedMessage ?: "Unable to resume AR camera.")
        }
    }

    fun configureSession(activeSession: Session, depthEnabled: Boolean) {
        val depthSupported = runCatching {
            activeSession.isDepthModeSupported(Config.DepthMode.AUTOMATIC)
        }.getOrDefault(false)
        isDepthSupported = depthSupported

        val config = Config(activeSession).apply {
            planeFindingMode = Config.PlaneFindingMode.HORIZONTAL_AND_VERTICAL
            updateMode = Config.UpdateMode.LATEST_CAMERA_IMAGE
            focusMode = Config.FocusMode.AUTO
            lightEstimationMode = Config.LightEstimationMode.AMBIENT_INTENSITY
            depthMode = if (depthSupported && depthEnabled) {
                Config.DepthMode.AUTOMATIC
            } else {
                Config.DepthMode.DISABLED
            }
        }
        activeSession.configure(config)
    }

    fun setDepthEnabled(enabled: Boolean): Unit = synchronized(lock) {
        val activeSession = session ?: return
        runCatching {
            configureSession(activeSession, depthEnabled = enabled)
        }.onFailure { err ->
            Log.w(TAG, "Unable to toggle depth mode", err)
        }
    }

    fun setCameraTextureName(textureId: Int): Unit = synchronized(lock) {
        attachedTextureId = textureId
        session?.setCameraTextureName(textureId)
    }

    fun setDisplayGeometry(rotation: Int, width: Int, height: Int): Unit = synchronized(lock) {
        viewportRotation = rotation
        viewportWidth = width
        viewportHeight = height
        session?.setDisplayGeometry(rotation, width, height)
    }

    fun updateFrame(): Frame? = synchronized(lock) {
        val s = session ?: return null
        if (!isResumed) return null
        return runCatching { s.update() }.getOrNull()
    }

    fun pauseSession(): Unit = synchronized(lock) {
        isResumed = false
        runCatching { session?.pause() }
            .onFailure { Log.w(TAG, "Error pausing AR session", it) }
    }

    fun closeSession(): Unit = synchronized(lock) {
        isResumed = false
        attachedTextureId = -1
        runCatching { session?.pause() }
        runCatching { session?.close() }
        session = null
        isDepthSupported = false
    }

    private companion object {
        const val TAG = "ARSessionManager"
    }
}
