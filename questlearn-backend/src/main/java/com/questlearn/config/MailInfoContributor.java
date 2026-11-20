package com.questlearn.config;

import com.questlearn.email.EmailSender;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.info.Info;
import org.springframework.boot.actuate.info.InfoContributor;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Tells an operator, and the browser suite's preflight, whether mail can leave the
 * process. It exposes no address, credential or provider payload.
 *
 * <p>{@code deliveryConfigured} is false for the log fallback. {@code
 * testRecipientsBlocked} is true when {@code MailService} will log messages to the
 * reserved test domains instead of handing them to SMTP/Resend, so the suite can
 * run safely even on a machine whose {@code .env} has real Gmail credentials.</p>
 */
@Component
public class MailInfoContributor implements InfoContributor {

    private final EmailSender sender;
    private final boolean testRecipientsBlocked;

    public MailInfoContributor(
            EmailSender sender,
            @Value("${questlearn.email.block-test-recipients:true}") boolean testRecipientsBlocked) {
        this.sender = sender;
        this.testRecipientsBlocked = testRecipientsBlocked;
    }

    @Override
    public void contribute(Info.Builder builder) {
        Map<String, Object> mail = new LinkedHashMap<>();
        mail.put("deliveryConfigured", sender.isDeliveryConfigured());
        mail.put("testRecipientsBlocked", testRecipientsBlocked);
        builder.withDetail("mail", mail);
    }
}
