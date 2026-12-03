package ru.ifmo.soa

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication
import org.springframework.scheduling.annotation.EnableScheduling

@SpringBootApplication
@EnableScheduling
class SoaApplication

fun main(args: Array<String>) {
    runApplication<SoaApplication>(*args)
}
