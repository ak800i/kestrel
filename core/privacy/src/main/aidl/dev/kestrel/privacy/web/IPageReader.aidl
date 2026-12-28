package dev.kestrel.privacy.web;

import android.os.ParcelFileDescriptor;
import android.os.SharedMemory;
import dev.kestrel.privacy.web.IPageHost;

/** What the main process calls in the process :reader. */
oneway interface IPageReader {
    /**
     * Renders the page at address, whose HTML is in page, and writes what came of it into result (RenderResult). A process
     * reads one page only.
     */
    void read(String address, String charset, in SharedMemory page, in ParcelFileDescriptor result, IPageHost host);
}
