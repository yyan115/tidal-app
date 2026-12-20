package io.github.yyan115.opentune.data

/**
 * Marks a function that writes what it is given to the debug log, so that the rule of failures
 * counts a call to it as logging.
 */
@Target(AnnotationTarget.FUNCTION)
@Retention(AnnotationRetention.BINARY)
annotation class WritesLog
