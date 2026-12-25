package com.vortex.studio.core

object VortexNative {
    init {
        System.loadLibrary("vortex_ffi")
    }

    external fun init(dataDir: String, downloadDir: String): String
    external fun previewUrl(url: String): String
    external fun reportSniffedStreams(pageUrl: String, jsonQualities: String): String
    external fun startStream(jsonReq: String): String
    external fun startMagnet(uri: String, sequential: Boolean): String
    external fun startTorrentBytes(data: ByteArray, sequential: Boolean): String
    external fun getTasksJson(filter: String): String
    external fun pauseTask(id: Long): Boolean
    external fun resumeTask(id: Long): Boolean
    external fun removeTask(id: Long, deleteFiles: Boolean): Boolean
    external fun toggleSequential(id: Long): Boolean
    external fun getConfigJson(): String
    external fun updateConfig(jsonCfg: String): String
    external fun checkUpdate(currentVersion: String): String
}
