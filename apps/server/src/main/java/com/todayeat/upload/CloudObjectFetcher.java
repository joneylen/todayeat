package com.todayeat.upload;

import java.io.IOException;

/**
 * Reads objects uploaded by the miniapp into WeChat Cloud Run object storage.
 * The accepted value is the cloud:// fileID returned by wx.cloud.uploadFile.
 */
interface CloudObjectFetcher {
    byte[] fetchUpload(String fileId) throws IOException;

    void deleteUpload(String fileId) throws IOException;
}
