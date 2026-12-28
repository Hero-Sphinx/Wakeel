package dev.wakeel.notify

import dev.wakeel.config.MailConfig
import io.micronaut.context.annotation.Factory
import jakarta.inject.Singleton
import jakarta.mail.Message
import jakarta.mail.Session
import jakarta.mail.Transport
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeMessage
import org.slf4j.LoggerFactory
import java.util.Properties

fun interface Mailer {
    fun send(to: String, subject: String, body: String)
}

@Factory
class MailerFactory {
    private val log = LoggerFactory.getLogger(MailerFactory::class.java)

    /** SMTP when configured (Gmail with an app password works); otherwise emails go to the log. */
    @Singleton
    fun mailer(config: MailConfig): Mailer {
        if (!config.configured) return Mailer { to, subject, body -> log.info("[mail] to {}: {}\n{}", to, subject, body) }
        val props = Properties().apply {
            put("mail.smtp.host", config.host)
            put("mail.smtp.port", config.port.toString())
            put("mail.smtp.auth", "true")
            put("mail.smtp.starttls.enable", "true")
            put("mail.smtp.connectiontimeout", "10000")
            put("mail.smtp.timeout", "10000")
        }
        val session = Session.getInstance(props)
        return Mailer { to, subject, body ->
            val msg = MimeMessage(session).apply {
                setFrom(InternetAddress(config.from.ifBlank { config.user }, "Wakeel"))
                setRecipients(Message.RecipientType.TO, InternetAddress.parse(to))
                setSubject(subject, "UTF-8")
                setText(body, "UTF-8")
            }
            Transport.send(msg, config.user, config.password)
        }
    }
}
