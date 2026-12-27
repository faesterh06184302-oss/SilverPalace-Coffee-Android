package com.silverpalace.coffee

fun nowS(): Double = System.nanoTime() / 1e9

fun sleepS(seconds: Double) {
    if (seconds > 0.0) Thread.sleep((seconds * 1000.0).toLong())
}
