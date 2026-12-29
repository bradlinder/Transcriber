package org.scrib.transcriber

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.ComponentCallbacks2
import android.content.Context
import android.content.res.Configuration
import android.util.Log
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe cache for the WeSpeaker CAM++ ONNX Runtime session.
 *
 * Reuses the compiled [OrtSession] across diarization runs when the model file and
 * adaptive thread count match, serializes inference safely, recreates cleanly if the
 * model path or file contents change, and releases native memory on Android low-memory
 * trim callbacks (deferring close if an inference pass is currently active).
 */
internal object DiarizationSessionCache {

    private const val TAG = "DiarizationSessionCache"

    private data class SessionKey(
        val modelPath: String,
        val lastModifiedMs: Long,
        val fileLength: Long,
        val intraOpThreads: Int
    )

    private val stateLock = Any()
    private val inferenceLock = Any()
    private val memoryCallbackRegistered = AtomicBoolean(false)

    private var cachedKey: SessionKey? = null
    private var cachedSession: OrtSession? = null
    private var cachedOptions: OrtSession.SessionOptions? = null
    private var activeUsers = 0
    private var pendingRelease = false

    fun preferredThreadCount(): Int = CpuConfig.preferredThreadCount

    fun registerMemoryCallbacks(context: Context) {
        if (!memoryCallbackRegistered.compareAndSet(false, true)) return
        try {
            val app = context.applicationContext ?: return
            app.registerComponentCallbacks(object : ComponentCallbacks2 {
                override fun onConfigurationChanged(newConfig: Configuration) {}

                override fun onLowMemory() {
                    Log.i(TAG, "onLowMemory received; releasing cached WeSpeaker ONNX session")
                    release()
                }

                override fun onTrimMemory(level: Int) {
                    if (level >= ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW ||
                        level == ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN
                    ) {
                        Log.i(TAG, "onTrimMemory(level=$level); releasing cached WeSpeaker ONNX session")
                        release()
                    }
                }
            })
        } catch (t: Throwable) {
            // Allow JVM unit tests or restricted contexts to proceed without failing
            memoryCallbackRegistered.set(false)
            Log.d(TAG, "Could not register memory trim callbacks: ${t.message}")
        }
    }

    fun <T> withSession(
        modelPath: String,
        intraOpThreads: Int = preferredThreadCount(),
        block: (OrtSession, OrtEnvironment) -> T
    ): T {
        val threads = intraOpThreads.coerceAtLeast(1)
        val modelFile = File(modelPath)
        val targetKey = SessionKey(
            modelPath = modelPath,
            lastModifiedMs = modelFile.lastModified(),
            fileLength = modelFile.length(),
            intraOpThreads = threads
        )

        synchronized(inferenceLock) {
            val env = OrtEnvironment.getEnvironment()
            val session = acquireSession(env, targetKey)
            return try {
                block(session, env)
            } finally {
                releaseActiveUser()
            }
        }
    }

    fun release() {
        var sessionToClose: OrtSession? = null
        var optionsToClose: OrtSession.SessionOptions? = null
        synchronized(stateLock) {
            if (activeUsers > 0) {
                pendingRelease = true
                return
            }
            sessionToClose = cachedSession
            optionsToClose = cachedOptions
            cachedSession = null
            cachedOptions = null
            cachedKey = null
            pendingRelease = false
        }
        closeQuietly(sessionToClose, optionsToClose)
    }

    internal fun isCachedFor(modelPath: String): Boolean = synchronized(stateLock) {
        cachedSession != null && cachedKey?.modelPath == modelPath
    }

    internal fun cachedThreadCount(): Int? = synchronized(stateLock) {
        if (cachedSession != null) cachedKey?.intraOpThreads else null
    }

    private fun acquireSession(env: OrtEnvironment, targetKey: SessionKey): OrtSession {
        var staleSession: OrtSession? = null
        var staleOptions: OrtSession.SessionOptions? = null

        synchronized(stateLock) {
            val existing = cachedSession
            if (existing != null && cachedKey == targetKey) {
                activeUsers++
                return existing
            }
            staleSession = existing
            staleOptions = cachedOptions
            cachedSession = null
            cachedOptions = null
            cachedKey = null
            pendingRelease = false
        }

        closeQuietly(staleSession, staleOptions)

        val opts = OrtSession.SessionOptions()
        try {
            opts.setIntraOpNumThreads(targetKey.intraOpThreads)
            val created = env.createSession(targetKey.modelPath, opts)
            synchronized(stateLock) {
                cachedKey = targetKey
                cachedSession = created
                cachedOptions = opts
                activeUsers++
            }
            Log.i(
                TAG,
                "Initialized WeSpeaker ONNX session (threads=${targetKey.intraOpThreads}, model=${File(targetKey.modelPath).name})"
            )
            return created
        } catch (t: Throwable) {
            try { opts.close() } catch (_: Throwable) {}
            throw t
        }
    }

    private fun releaseActiveUser() {
        var sessionToClose: OrtSession? = null
        var optionsToClose: OrtSession.SessionOptions? = null
        synchronized(stateLock) {
            activeUsers = (activeUsers - 1).coerceAtLeast(0)
            if (activeUsers == 0 && pendingRelease) {
                sessionToClose = cachedSession
                optionsToClose = cachedOptions
                cachedSession = null
                cachedOptions = null
                cachedKey = null
                pendingRelease = false
            }
        }
        closeQuietly(sessionToClose, optionsToClose)
    }

    private fun closeQuietly(session: OrtSession?, options: OrtSession.SessionOptions?) {
        try { session?.close() } catch (_: Throwable) {}
        try { options?.close() } catch (_: Throwable) {}
    }
}
