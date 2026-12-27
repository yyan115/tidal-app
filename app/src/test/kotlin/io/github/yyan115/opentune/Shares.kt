package io.github.yyan115.opentune

/**
 * The number of test classes that share a long walk or many random runs. Gradle hands the classes
 * to its processes in turn, in the order of their names, and the classes of a walk follow each
 * other in that order. So every process gets one of them, and none is left with all of the long
 * tests. The build runs the unit tests of the app in as many processes.
 */
const val SHARES = 2

/**
 * The seeds of the class with the number [share], which counts from 0. The seed itself decides, and
 * not its place, so a class that is started again with a seed that it named runs that seed.
 */
fun Iterable<Long>.ofShare(share: Int): List<Long> = filter { it.mod(SHARES) == share }

/**
 * Whether the class with the number [share] takes this place. A walk that runs in several [parts],
 * one after the other, takes only the places of its [part].
 */
fun takesPlace(place: Int, share: Int, part: Int = 0, parts: Int = 1): Boolean =
    place % (parts * SHARES) == part % parts + parts * share
