package org.scrib.transcriber

internal object ExternalServicePolicy {
    const val DISABLED_ERROR_MESSAGE =
        "External transcription access is disabled in Transcriber Settings."

    fun isCallerAllowed(callingUid: Int, myUid: Int, externalAccessEnabled: Boolean): Boolean =
        callingUid == myUid || externalAccessEnabled
}
