package dev.kestrel.privacy.web;

import dev.kestrel.privacy.web.IPartSink;

/** All that the process :reader can ask of the main process, for the one page that it renders now. */
oneway interface IPageHost {
    /** Asks for a GET of address. The main process decides whether it makes the request. */
    void get(String address, IPartSink sink);
}
