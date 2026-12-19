package org.apache.logging.log4j

interface Logger {
    fun error(message: String, cause: Throwable?) {}
    fun warn(message: String, cause: Throwable?) {}
    fun info(message: String, cause: Throwable?) {}
    fun debug(message: String, cause: Throwable?) {}
}
