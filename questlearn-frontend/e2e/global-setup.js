import { request } from '@playwright/test';
import { ADMIN, demoPassword } from './fixtures.js';

/**
 * Refuse to start the browser suite when its backend could send real email.
 *
 * <p>Accounts created by the specs use reserved addresses such as
 * {@code e2e.receipts.<id>.32@questlearn.dev}. Those domains do not accept mail,
 * so a real SMTP or Resend send becomes a bounce in the operator's inbox. The
 * backend reports two facts on the admin-only {@code /actuator/info}: whether a
 * real transport is configured, and whether reserved test recipients are logged
 * instead. A log-only backend passes; a real transport passes only when the
 * recipient guard is on.</p>
 */

const API = process.env.E2E_API_URL || 'http://localhost:8091';

export default async function globalSetup() {
  const api = await request.newContext({ baseURL: API });
  try {
    let login;
    try {
      login = await api.post('/api/v1/auth/login', {
        data: { email: ADMIN.email, password: demoPassword() },
      });
    } catch (error) {
      throw new Error(
        `The mail guard could not reach the API at ${API}. Start the backend before running Playwright. (${error.message})`,
      );
    }
    if (!login.ok()) {
      throw new Error(
        `The mail guard could not sign in as ${ADMIN.email} (HTTP ${login.status()}). Check DEMO_PASSWORD and the seeded admin.`,
      );
    }

    const { token } = await login.json();
    const infoResponse = await api.get('/actuator/info', {
      headers: { Authorization: `Bearer ${token}` },
    });
    if (!infoResponse.ok()) {
      throw new Error(
        `The mail guard could not read /actuator/info (HTTP ${infoResponse.status()}). This jar may predate the mail guard; restart it with EMAIL_PROVIDER=log or SPRING_PROFILES_ACTIVE=e2e.`,
      );
    }

    const info = await infoResponse.json();
    const mail = info.mail;
    if (
      !mail ||
      typeof mail.deliveryConfigured !== 'boolean' ||
      typeof mail.testRecipientsBlocked !== 'boolean'
    ) {
      throw new Error(
        'The backend does not report its mail settings. Restart it with the current jar and EMAIL_PROVIDER=log, or with SPRING_PROFILES_ACTIVE=e2e.',
      );
    }

    if (mail.deliveryConfigured && !mail.testRecipientsBlocked) {
      throw new Error(
        'Refusing to run: this backend can send real email and the test-recipient guard is off. Start it with EMAIL_PROVIDER=log (or SPRING_PROFILES_ACTIVE=e2e), or set EMAIL_BLOCK_TEST_RECIPIENTS=true.',
      );
    }

    console.log(
      `[e2e] mail guard: deliveryConfigured=${mail.deliveryConfigured}, ` +
        `testRecipientsBlocked=${mail.testRecipientsBlocked}`,
    );
  } finally {
    await api.dispose();
  }
}
