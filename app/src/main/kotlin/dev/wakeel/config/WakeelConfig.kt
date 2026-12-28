package dev.wakeel.config

import io.micronaut.context.annotation.ConfigurationProperties

/** Which parts of Wakeel this process runs. In Kubernetes the same image runs as two roles. */
enum class Role { ALL, SERVICES, AGENT;
    val runsServices get() = this != AGENT
    val runsAgent get() = this != SERVICES
}

@ConfigurationProperties("wakeel")
class WakeelConfig {
    var role: String = "all"
    var appUrl: String = "http://localhost:8080"
    var callTokenSecret: String = ""
    var embeddedPostgres: Boolean = false
    var seedDemo: Boolean = false
    var demoPassword: String = ""
    /** Behind a proxy (Render, an ingress), read the client address from X-Forwarded-For. */
    var trustProxy: Boolean = false
    /** Set when the website proxies the API (Vercel): API calls must carry it, and then carry the visitor's address too. */
    var proxySecret: String = ""
    /** Customer messages answered per day across the whole site; 0 means no cap. The day starts at 08:00 UTC. */
    var chatDailyCap: Int = 0
    /** Put the demo businesses back to their starting data once a day, at 08:00 UTC (03:00 in Toronto). */
    var demoReset: Boolean = false
    var offerMinutes: Long = 120
    var jobsEnabled: Boolean = true

    val roleValue: Role get() = Role.valueOf(role.uppercase())
    val baseUrl: String get() = appUrl.trimEnd('/')
}

@ConfigurationProperties("wakeel.grpc")
class GrpcConfig {
    var port: Int = 50051
    var target: String = ""
}

@ConfigurationProperties("wakeel.db")
class DbConfig {
    var url: String = ""
    var user: String = ""
    var password: String = ""
    var poolSize: Int = 5
}

@ConfigurationProperties("wakeel.gemini")
class GeminiConfig {
    var apiKey: String = ""
    var model: String = "gemini-2.5-flash"
}

@ConfigurationProperties("wakeel.mail")
class MailConfig {
    var host: String = ""
    var port: Int = 587
    var user: String = ""
    var password: String = ""
    var from: String = ""
    val configured: Boolean get() = host.isNotBlank() && user.isNotBlank() && password.isNotBlank()
}
