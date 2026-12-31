package io.github.yyan115.opentune.core

/**
 * The [answer] of a list of the account that came with an entry which cannot be read, together
 * with what the copy [kept] on the phone holds and the answer does not. The entry that was left
 * out can be any of those, so none of them is taken away. Each stays behind the item that it
 * followed. [key] names an item.
 */
fun <T> withKept(answer: List<T>, kept: List<T>, key: (T) -> Any): List<T> {
    val answered = answer.mapTo(HashSet(), key)
    val behind = HashMap<Any?, MutableList<T>>()
    var last: Any? = null
    for (item in kept) {
        val name = key(item)
        if (name in answered) {
            last = name
        } else {
            behind.getOrPut(last) { mutableListOf() }.add(item)
        }
    }
    return buildList {
        behind.remove(null)?.let(::addAll)
        for (item in answer) {
            add(item)
            behind.remove(key(item))?.let(::addAll)
        }
    }
}
