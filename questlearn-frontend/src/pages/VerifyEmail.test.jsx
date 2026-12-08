import { beforeEach, describe, expect, it, vi } from 'vitest';
import { fireEvent, render, screen, waitFor } from '@testing-library/react';
import { MemoryRouter, Route, Routes } from 'react-router-dom';

const post = vi.hoisted(() => vi.fn());
const refreshProfile = vi.hoisted(() => vi.fn());
const auth = vi.hoisted(() => ({ user: null }));

vi.mock('../services/api.js', () => ({
  default: { post },
  apiError: (error, fallback) => error?.response?.data?.message || fallback,
}));

vi.mock('../context/AuthContext.jsx', () => ({
  useAuth: () => ({ user: auth.user, refreshProfile }),
}));

vi.mock('../context/ThemeContext.jsx', () => ({
  useTheme: () => ({ theme: 'light', setTheme: () => {} }),
}));

import VerifyEmail from './VerifyEmail.jsx';

function renderAt(path) {
  return render(
    <MemoryRouter initialEntries={[path]}>
      <Routes>
        <Route path="/verify-email" element={<VerifyEmail />} />
      </Routes>
    </MemoryRouter>,
  );
}

function choosePassword(value = 'chosen-at-confirmation') {
  fireEvent.change(screen.getByLabelText('Password'), { target: { value } });
  fireEvent.click(screen.getByRole('button', { name: /confirm and set password/i }));
}

describe('VerifyEmail', () => {
  beforeEach(() => {
    post.mockReset();
    refreshProfile.mockReset();
    auth.user = null;
  });

  it('only redeems the link once its holder has chosen a password', async () => {
    post.mockResolvedValue({
      data: { message: 'Email confirmed. Sign in with the password you just chose.' },
    });
    refreshProfile.mockResolvedValue({});

    renderAt('/verify-email?token=raw-token');

    // Nothing is sent on load: the password has to come from the person with the link.
    expect(screen.getByText(/choose your password/i)).not.toBeNull();
    expect(post).not.toHaveBeenCalled();

    choosePassword();

    await waitFor(() =>
      expect(post).toHaveBeenCalledWith('/auth/verify-email', {
        token: 'raw-token',
        password: 'chosen-at-confirmation',
      }),
    );
    await waitFor(() => expect(screen.getByText(/address confirmed/i)).not.toBeNull());
    expect(screen.getByText(/password you just chose/i)).not.toBeNull();
  });

  it('refreshes a signed-in profile after confirming', async () => {
    auth.user = { id: 3, emailVerified: false };
    post.mockResolvedValue({ data: { message: 'Email confirmed.' } });
    refreshProfile.mockResolvedValue({});

    renderAt('/verify-email?token=raw-token');
    choosePassword();

    await waitFor(() => expect(refreshProfile).toHaveBeenCalledTimes(1));
  });

  it('explains a link that no longer works and offers a fresh one', async () => {
    post.mockRejectedValue({
      response: { data: { message: 'This confirmation link is invalid or has expired.' } },
    });

    renderAt('/verify-email?token=stale-token');
    choosePassword();

    await waitFor(() => expect(screen.getByText(/invalid or has expired/i)).not.toBeNull());
    expect(screen.getByRole('button', { name: /send a new confirmation link/i })).not.toBeNull();
    expect(refreshProfile).not.toHaveBeenCalled();
  });

  it('asks for the inbox link when the page is opened without a token', () => {
    renderAt('/verify-email');

    expect(screen.getByText(/needs the link from your confirmation email/i)).not.toBeNull();
    expect(post).not.toHaveBeenCalled();
  });

  it('requests a fresh link without revealing whether the address exists', async () => {
    post.mockResolvedValue({
      data: { message: 'If that address belongs to an unconfirmed account, a new link is on its way.' },
    });

    renderAt('/verify-email');
    fireEvent.change(screen.getByLabelText('Email'), { target: { value: 'leo@questlearn.dev' } });
    fireEvent.click(screen.getByRole('button', { name: /send a new confirmation link/i }));

    await waitFor(() =>
      expect(post).toHaveBeenCalledWith('/auth/verify-email/request', {
        email: 'leo@questlearn.dev',
      }),
    );
    expect(await screen.findByText(/belongs to an unconfirmed account/i)).not.toBeNull();
  });
});
