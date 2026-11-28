package io.github.pkdgood.metasearchlayer.lab

import kotlin.system.exitProcess

fun main(args: Array<String>) {
    System.err.println("사용법: lab <명령> ... (명령은 묶음 F에서 더한다)")
    exitProcess(if (args.isEmpty()) 2 else 1)
}
