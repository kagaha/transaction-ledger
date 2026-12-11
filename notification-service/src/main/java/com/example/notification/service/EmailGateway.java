package com.example.notification.service;

import io.github.resilience4j.circuitbreaker.annotation.CircuitBreaker;
import io.github.resilience4j.retry.annotation.Retry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.SimpleMailMessage;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.stereotype.Component;

/**
 * The only place that talks to the mail server, which makes it the one call that can fail for reasons
 * outside our control. Resilience4j protects it:
 *
 *  - @Retry: a failed send is tried again (500ms, then 1s) before giving up
 *  - @CircuitBreaker: after repeated failures the circuit "opens" and further calls fail instantly,
 *    instead of every notification waiting for a timeout. After 15 seconds a few calls are let through to
 *    test whether the mail server is back.
 *
 * The settings are in application.yaml under resilience4j.*, with the name "email".
 * These annotations only work when the method is called from ANOTHER Spring bean (here: the dispatcher),
 * because Spring wraps this class in a proxy.
 */
@Component
public class EmailGateway {

    private final JavaMailSender mailSender;
    private final String from;

    public EmailGateway(JavaMailSender mailSender,
                        @Value("${notification.mail.from}") String from) {
        this.mailSender = mailSender;
        this.from = from;
    }

    @Retry(name = "email")
    @CircuitBreaker(name = "email")
    public void send(String to, String subject, String body) {
        SimpleMailMessage message = new SimpleMailMessage();
        message.setFrom(from);
        message.setTo(to);
        message.setSubject(subject);
        message.setText(body);
        mailSender.send(message);
    }
}
