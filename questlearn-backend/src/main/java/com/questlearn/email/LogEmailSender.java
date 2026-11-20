package com.questlearn.email;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The fallback when no transport is configured.
 *
 * <p>It writes the whole message, link included, at WARN: on a demo machine or a
 * school without SMTP this is how the reset link reaches a human. It is loud on
 * purpose, because the body is a live credential.</p>
 */
public class LogEmailSender implements EmailSender {

    private static final Logger log = LoggerFactory.getLogger(LogEmailSender.class);

    @Override
    public void send(EmailMessage message) {
        write(message, "no provider configured",
                "Set RESEND_API_KEY (or MAIL_HOST) to deliver this by email.");
    }

    /**
     * Writes a message that must not leave the process. Used by the fallback and by
     * {@code MailService} when the recipient is a reserved test address, so the link
     * is still available to a developer without Gmail bouncing a real delivery.
     */
    public static void write(EmailMessage message, String reason, String hint) {
        log.warn("""

                ---------- email not sent: {} ----------
                to:      {}
                subject: {}
                {}
                -------------------------------------------------------------
                {}
                """, reason, message.to(), message.subject(), message.text(), hint);
    }

    @Override
    public boolean isDeliveryConfigured() {
        return false;
    }
}
