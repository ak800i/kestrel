package dev.kestrel.privacy.network

import okhttp3.OkHttpClient

/** A release build has no made-up web: the evaluation's is in the debug source set. */
internal fun OkHttpClient.Builder.addFixtureWeb(): OkHttpClient.Builder = this
