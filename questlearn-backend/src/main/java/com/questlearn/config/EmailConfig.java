package com.questlearn.config;

import com.questlearn.email.EmailSender;
import com.questlearn.email.LogEmailSender;
import com.questlearn.email.ResendEmailSender;
import com.questlearn.email.SmtpEmailSender;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Locale;

/**
 * Picks the email transport.
 *
 * <p>{@code EMAIL_PROVIDER} can force {@code resend}, {@code smtp} or {@code log};
 * the default {@code auto} uses Resend when {@code RESEND_API_KEY} is set, SMTP
 * when {@code MAIL_HOST} is set, and otherwise the log fallback. Asking for a
 * provider without configuring it fails at startup instead of silently dropping
 * mail.</p>
 *
 * <p>Under the {@code test}, {@code it} or {@code e2e} profile, {@code auto} always
 * means the log fallback. An explicit {@code smtp}/{@code resend} choice fails
 * startup unless {@code EMAIL_ALLOW_REAL_DELIVERY=true}, so a developer's real
 * credentials in a local {@code .env} cannot turn a test into outbound mail.</p>
 */
@Configuration
public class EmailConfig {

    private static final Logger log = LoggerFactory.getLogger(EmailConfig.class);

    /**
     * Profiles that must never send a real message by accident. The test runner and
     * the integration suite activate these; the browser suite uses the {@code e2e}
     * profile when its backend is started explicitly for it.
     */
    private static final String[] TEST_PROFILES = {"test", "it", "e2e"};

    @Bean
    public EmailSender emailSender(
            @Value("${questlearn.email.provider:auto}") String provider,
            @Value("${questlearn.email.resend-api-key:}") String resendApiKey,
            @Value("${questlearn.email.resend-base-url:https://api.resend.com}") String resendBaseUrl,
            @Value("${spring.mail.host:}") String mailHost,
            @Value("${questlearn.email.allow-real-delivery:false}") boolean allowRealDelivery,
            ObjectProvider<JavaMailSender> mailSenderProvider,
            Environment environment) {

        String choice = provider == null ? "auto" : provider.trim().toLowerCase(Locale.ROOT);
        boolean hasResendKey = resendApiKey != null && !resendApiKey.isBlank();
        boolean hasSmtpHost = mailHost != null && !mailHost.isBlank();
        boolean testProfile = environment.matchesProfiles(TEST_PROFILES);

        // Test profiles fail closed: auto becomes the log fallback, and asking for a
        // real transport requires an explicit opt-in. This stops a local .env with
        // Gmail credentials from turning a test run into real outbound mail.
        if (testProfile && !allowRealDelivery) {
            if (choice.equals("smtp") || choice.equals("resend")) {
                throw new IllegalStateException(
                        "Refusing to send real email while a test profile is active. "
                                + "Use EMAIL_PROVIDER=log, or set EMAIL_ALLOW_REAL_DELIVERY=true "
                                + "to opt in deliberately.");
            }
            log.warn("Test profile active ({}): transactional email is written to the log. "
                            + "Set EMAIL_ALLOW_REAL_DELIVERY=true to use a real provider.",
                    String.join(",", environment.getActiveProfiles()));
            return new LogEmailSender();
        }

        if (choice.equals("resend") || (choice.equals("auto") && hasResendKey)) {
            if (!hasResendKey) {
                throw new IllegalStateException(
                        "EMAIL_PROVIDER=resend needs RESEND_API_KEY to be set.");
            }
            return new ResendEmailSender(resendClientBuilder(), resendBaseUrl, resendApiKey);
        }

        if (choice.equals("smtp") || (choice.equals("auto") && hasSmtpHost)) {
            JavaMailSender mailSender = mailSenderProvider.getIfAvailable();
            if (!hasSmtpHost || mailSender == null) {
                throw new IllegalStateException(
                        "EMAIL_PROVIDER=smtp needs MAIL_HOST (and its credentials) to be set.");
            }
            return new SmtpEmailSender(mailSender);
        }

        if (!choice.equals("auto") && !choice.equals("log")) {
            throw new IllegalStateException(
                    "Unknown EMAIL_PROVIDER '" + provider + "'. Use resend, smtp, log or auto.");
        }
        return new LogEmailSender();
    }

    /**
     * A short read timeout: a mail provider having a bad day must not hold a
     * registration request open.
     */
    private RestClient.Builder resendClientBuilder() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(10));
        return RestClient.builder().requestFactory(requestFactory);
    }
}
