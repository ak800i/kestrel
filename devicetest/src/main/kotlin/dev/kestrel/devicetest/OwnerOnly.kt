package dev.kestrel.devicetest

/**
 * Marks a device test, or a class of them, that may hold the owner's kind of data for a moment, such as a Copilot profile
 * in Kestrel's settings or a signed-in account, or that needs the owner's, such as a test that pins a model that the
 * stored profiles offer. The clean test AVDs, such as kestrel-api37b, never hold either, not even for one test
 * (docs/testing.md, the test AVDs), so `scripts\connected-test.ps1` leaves these tests out there through the runner's
 * argument `notAnnotation`; they run on kestrel-api37 and the Galaxy A71.
 */
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION, AnnotationTarget.CLASS)
annotation class OwnerOnly
