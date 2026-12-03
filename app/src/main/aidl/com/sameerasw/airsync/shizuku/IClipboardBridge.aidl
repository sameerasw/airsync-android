package com.sameerasw.airsync.shizuku;

import com.sameerasw.airsync.shizuku.IClipCallback;

interface IClipboardBridge {
    // Shizuku reserved transaction code for UserService teardown
    void destroy() = 16777114;
    void setCallback(IClipCallback callback) = 1;
    String readClip() = 2;
}
