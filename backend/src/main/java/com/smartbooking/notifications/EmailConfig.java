package com.smartbooking.notifications;

import com.smartbooking.config.WorkerProcess;
import com.smartbooking.messaging.MessagingProperties;
import jakarta.mail.internet.MimeMessage;
import java.nio.charset.StandardCharsets;
import java.util.Properties;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.util.StringUtils;
import software.amazon.awssdk.auth.credentials.DefaultCredentialsProvider;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.sesv2.SesV2Client;
import software.amazon.awssdk.services.sesv2.SesV2ClientBuilder;

/**
 * Email providers (OUTBOX-05): SMTP for Mailpit locally, SES in AWS — the same business flows
 * either way. The SMTP client is built here rather than through {@code spring.mail.*}, so the API
 * process never gets a mail sender or a mail health check that could fail its readiness.
 */
@Configuration
@WorkerProcess
@EnableConfigurationProperties(NotificationProperties.class)
public class EmailConfig {

    @Bean
    @ConditionalOnProperty(prefix = "app.notifications", name = "provider", havingValue = "SMTP")
    EmailSender smtpEmailSender(NotificationProperties properties) {
        NotificationProperties.Smtp smtp = properties.smtp();
        JavaMailSenderImpl mail = new JavaMailSenderImpl();
        mail.setHost(smtp.host());
        mail.setPort(smtp.port());
        mail.setDefaultEncoding(StandardCharsets.UTF_8.name());
        Properties javaMail = mail.getJavaMailProperties();
        javaMail.put("mail.smtp.connectiontimeout", "5000");
        javaMail.put("mail.smtp.timeout", "10000");
        javaMail.put("mail.smtp.writetimeout", "10000");
        javaMail.put("mail.smtp.starttls.enable", Boolean.toString(smtp.startTls()));
        if (StringUtils.hasText(smtp.username())) {
            mail.setUsername(smtp.username());
            mail.setPassword(smtp.password());
            javaMail.put("mail.smtp.auth", "true");
        }
        return message -> {
            try {
                MimeMessage mime = mail.createMimeMessage();
                MimeMessageHelper helper = new MimeMessageHelper(mime, StandardCharsets.UTF_8.name());
                helper.setFrom(properties.from());
                helper.setTo(message.to());
                helper.setSubject(message.subject());
                helper.setText(message.body(), false);
                mail.send(mime);
                return mime.getMessageID();
            } catch (jakarta.mail.MessagingException e) {
                throw new IllegalStateException("Could not build email: " + e.getMessage(), e);
            }
        };
    }

    @Bean(destroyMethod = "close")
    @ConditionalOnProperty(prefix = "app.notifications", name = "provider", havingValue = "SES")
    SesV2Client sesClient(MessagingProperties messaging) {
        SesV2ClientBuilder builder = SesV2Client.builder()
                .credentialsProvider(DefaultCredentialsProvider.builder().build());
        if (StringUtils.hasText(messaging.region())) {
            builder.region(Region.of(messaging.region()));
        }
        return builder.build();
    }

    @Bean
    @ConditionalOnProperty(prefix = "app.notifications", name = "provider", havingValue = "SES")
    EmailSender sesEmailSender(SesV2Client ses, NotificationProperties properties) {
        return message -> ses.sendEmail(request -> request
                .fromEmailAddress(properties.from())
                .destination(d -> d.toAddresses(message.to()))
                .content(c -> c.simple(s -> s
                        .subject(t -> t.data(message.subject()).charset("UTF-8"))
                        .body(b -> b.text(t -> t.data(message.body()).charset("UTF-8"))))))
                .messageId();
    }
}
