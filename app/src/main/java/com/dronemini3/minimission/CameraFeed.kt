package com.dronemini3.minimission

import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import dji.sdk.keyvalue.value.common.ComponentIndexType
import dji.v5.manager.datacenter.MediaDataCenter
import dji.v5.manager.interfaces.ICameraStreamManager

/**
 * Podglad obrazu z kamery drona na zywo: SDK dekoduje strumien wideo prosto na Surface.
 * Surface zyje tylko, gdy widok jest widoczny - ukrycie widoku zwalnia strumien.
 */
class CameraFeed(view: SurfaceView) : SurfaceHolder.Callback {

    init {
        view.holder.addCallback(this)
    }

    override fun surfaceCreated(holder: SurfaceHolder) = Unit

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        runCatching {
            MediaDataCenter.getInstance().cameraStreamManager.putCameraStreamSurface(
                ComponentIndexType.LEFT_OR_MAIN, holder.surface, width, height, ICameraStreamManager.ScaleType.CENTER_INSIDE,
            )
        }.onFailure { Log.e(TAG, "Camera stream failed", it) }
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        runCatching { MediaDataCenter.getInstance().cameraStreamManager.removeCameraStreamSurface(holder.surface) }
    }

    companion object {
        private const val TAG = "CameraFeed"
    }
}
