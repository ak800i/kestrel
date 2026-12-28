package dev.kestrel.privacy.web;

import android.os.SharedMemory;

/** Takes the answer to one IPageHost.get. */
oneway interface IPartSink {
    /** body is null when the answer has none, as for every status but 200. */
    void answer(int status, String mediaType, String charset, in SharedMemory body);
}
