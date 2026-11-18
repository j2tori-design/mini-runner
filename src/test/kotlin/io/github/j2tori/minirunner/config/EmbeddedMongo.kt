package io.github.j2tori.minirunner.config

import de.flapdoodle.embed.mongo.distribution.Version
import de.flapdoodle.embed.mongo.transitions.Mongod
import de.flapdoodle.embed.mongo.transitions.RunningMongodProcess
import de.flapdoodle.reverse.TransitionWalker

/** 로컬 실행·테스트 전용 내장 MongoDB. 테스트 소스에만 있어 운영 jar에는 포함되지 않는다. */
object EmbeddedMongo {
    private var running: TransitionWalker.ReachedState<RunningMongodProcess>? = null

    @Synchronized
    fun uri(): String {
        val state = running ?: Mongod.instance().start(Version.Main.V7_0).also { s ->
            running = s
            Runtime.getRuntime().addShutdownHook(Thread { s.close() })
        }
        val address = state.current().serverAddress
        return "mongodb://${address.host}:${address.port}/mini_runner"
    }

    fun startAndRegister() {
        val uri = uri()
        System.setProperty("spring.mongodb.uri", uri)
        System.setProperty("spring.data.mongodb.uri", uri)
    }
}
