import { useRef, useState } from 'react';
import { Link, useSearchParams } from 'react-router-dom';
import { motion } from 'framer-motion';
import { AlertCircle, ArrowRight, CheckCircle2, Eye, EyeOff, MailCheck } from 'lucide-react';
import api, { apiError } from '../services/api.js';
import AuthShell from '../components/auth/AuthShell.jsx';
import { useAuth } from '../context/AuthContext.jsx';

function VerificationAside() {
  return (
    <div className="max-w-[520px]">
      <p className="eyebrow">One small step</p>
      <h1 className="mt-4 font-display text-[clamp(2.35rem,4.5vw,3.4rem)] font-semibold leading-[1.02] tracking-[-0.05em] text-foreground">
        Prove the address
        <br />
        is yours.
      </h1>
      <p className="mt-4 max-w-md text-[14px] leading-7 text-fg-muted">
        Confirming your email is how QuestLearn knows a real person owns the account. Sign-up only
        parks the details; opening this link is what sets the account up, because the password is
        chosen here, by whoever can read the inbox.
      </p>

      <div className="mt-8 rounded-[20px] border border-line bg-card p-5 shadow-card">
        <div className="flex items-center gap-2.5">
          <span className="grid h-9 w-9 place-items-center rounded-xl bg-brand-tint text-gold-text">
            <MailCheck size={16} />
          </span>
          <p className="text-[12px] font-semibold text-foreground">What confirmation does</p>
        </div>
        <ul className="mt-3 space-y-1.5 text-[12px] leading-5 text-fg-muted">
          <li>• Ties the address to the person using the account.</li>
          <li>• Lets you choose the password you sign in with.</li>
          <li>• Makes password recovery reach the right inbox.</li>
        </ul>
      </div>

      <div className="mt-6 flex items-start gap-2.5 rounded-xl border border-line bg-background/50 p-3.5">
        <p className="text-[11px] leading-5 text-fg-subtle">
          If you did not sign up, ignore this link. Nobody can sign in to the address until someone
          reading its inbox sets a password, and the link expires on its own.
        </p>
      </div>
    </div>
  );
}

export default function VerifyEmail() {
  const { user, refreshProfile } = useAuth();
  const [params] = useSearchParams();
  const token = params.get('token') || '';
  const [status, setStatus] = useState(token ? 'choosing' : 'missing');
  const [password, setPassword] = useState('');
  const [showPassword, setShowPassword] = useState(false);
  const [busy, setBusy] = useState(false);
  const [message, setMessage] = useState('');
  const [error, setError] = useState('');
  const [email, setEmail] = useState('');
  const [resending, setResending] = useState(false);
  const [resendNotice, setResendNotice] = useState('');
  const [resendError, setResendError] = useState('');
  const submitting = useRef(false);

  const confirm = async (event) => {
    event.preventDefault();
    // The token is single use; one in-flight request at a time keeps a double click
    // from burning the link before the first answer arrives.
    if (submitting.current) return;
    submitting.current = true;
    setBusy(true);
    setError('');
    try {
      const { data } = await api.post('/auth/verify-email', { token, password });
      setStatus('done');
      setMessage(data?.message || 'Email confirmed. Sign in with the password you just chose.');
      setPassword('');
      if (user) {
        refreshProfile().catch(() => {
          /* The banner will clear on the next profile load. */
        });
      }
    } catch (verifyError) {
      setError(
        apiError(
          verifyError,
          'That confirmation link could not be used. Request a new one and try again.',
        ),
      );
    } finally {
      submitting.current = false;
      setBusy(false);
    }
  };

  const resend = async (event) => {
    event.preventDefault();
    setResending(true);
    setResendError('');
    setResendNotice('');
    try {
      const { data } = await api.post('/auth/verify-email/request', { email });
      setResendNotice(data?.message || 'If that address needs confirming, a new link is on its way.');
    } catch (resendFailure) {
      setResendError(apiError(resendFailure, 'Could not request a new link. Try again in a moment.'));
    } finally {
      setResending(false);
    }
  };

  const home = user ? '/' : '/login';
  const homeLabel = user ? 'Go to your dashboard' : 'Go to sign in';
  const showResendForm = status !== 'done' && (!token || Boolean(error));

  return (
    <AuthShell aside={<VerificationAside />}>
      <motion.section
        initial={{ opacity: 0, y: 14 }}
        animate={{ opacity: 1, y: 0 }}
        transition={{ duration: 0.4, ease: [0.22, 1, 0.36, 1] }}
        className="panel-raised p-6 sm:p-8"
      >
        <p className="eyebrow">Email confirmation</p>
        <h2 className="mt-3 font-display text-[27px] font-semibold leading-tight tracking-[-0.04em] text-foreground">
          {status === 'done'
            ? 'Address confirmed'
            : token
              ? 'Choose your password'
              : 'Confirm your email'}
        </h2>

        {status === 'missing' && (
          <>
            <p className="mt-2 text-[13px] leading-6 text-fg-muted">
              This page needs the link from your confirmation email. Open that link, or enter your
              address below to ask for a fresh one.
            </p>
            <Link to={home} className="btn-primary mt-6 h-11 w-full text-[14px]">
              {homeLabel}
              <ArrowRight size={15} />
            </Link>
          </>
        )}

        {status === 'choosing' && (
          <>
            <p className="mt-2 text-[13px] leading-6 text-fg-muted">
              This link proves the address is yours. Choose the password you will sign in with — it
              is the only password the account will ever have.
            </p>
            <form onSubmit={confirm} className="mt-5 space-y-3">
              <label className="label" htmlFor="confirm-password">
                Password
              </label>
              <div className="relative">
                <input
                  id="confirm-password"
                  type={showPassword ? 'text' : 'password'}
                  autoComplete="new-password"
                  required
                  minLength={8}
                  className="field pr-11"
                  placeholder="At least 8 characters"
                  value={password}
                  onChange={(event) => setPassword(event.target.value)}
                />
                <button
                  type="button"
                  onClick={() => setShowPassword((visible) => !visible)}
                  aria-label={showPassword ? 'Hide password' : 'Show password'}
                  className="absolute right-1 top-1/2 grid h-9 w-9 -translate-y-1/2 place-items-center rounded-lg text-fg-subtle transition-colors hover:text-foreground"
                >
                  {showPassword ? <EyeOff size={15} /> : <Eye size={15} />}
                </button>
              </div>
              {error && (
                <p
                  role="alert"
                  className="flex items-start gap-2 rounded-xl border border-danger/25 bg-danger/[0.07] px-3.5 py-2.5 text-[12px] leading-5 text-danger"
                >
                  <AlertCircle size={15} className="mt-0.5 shrink-0" />
                  {error}
                </p>
              )}
              <button type="submit" disabled={busy} className="btn-primary h-11 w-full text-[14px]">
                {busy ? 'Confirming…' : 'Confirm and set password'}
                {!busy && <ArrowRight size={15} />}
              </button>
            </form>
          </>
        )}

        {status === 'done' && (
          <>
            <p className="mt-2 flex items-start gap-2 text-[13px] leading-6 text-fg-muted">
              <CheckCircle2 size={16} className="mt-0.5 shrink-0 text-success" />
              {message}
            </p>
            <Link to={home} className="btn-primary mt-6 h-11 w-full text-[14px]">
              {homeLabel}
              <ArrowRight size={15} />
            </Link>
          </>
        )}

        {showResendForm && (
          <form
            onSubmit={resend}
            className="mt-5 space-y-3 rounded-xl border border-line bg-background/40 p-4"
          >
            <p className="text-[11px] leading-5 text-fg-subtle">
              {token ? 'Need a new link instead?' : 'Ask for a new link:'}
            </p>
            <label className="label" htmlFor="verify-email">
              Email
            </label>
            <input
              id="verify-email"
              type="email"
              autoComplete="email"
              required
              className="field"
              placeholder="you@questlearn.dev"
              value={email}
              onChange={(event) => setEmail(event.target.value)}
            />
            <button type="submit" disabled={resending} className="btn-ghost h-10 w-full text-[12px]">
              {resending ? 'Sending…' : 'Send a new confirmation link'}
            </button>
            {resendNotice && (
              <p role="status" className="text-[11px] leading-5 text-fg-muted">
                {resendNotice}
              </p>
            )}
            {resendError && (
              <p role="alert" className="text-[11px] leading-5 text-danger">
                {resendError}
              </p>
            )}
          </form>
        )}
      </motion.section>
    </AuthShell>
  );
}
