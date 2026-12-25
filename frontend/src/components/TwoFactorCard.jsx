import { useState } from 'react';
import { QRCodeSVG } from 'qrcode.react';
import apiClient from '../services/apiClient';

const API = '/api/v1/users/me/2fa';
const EMPTY = { password: '', code: '' };

function Field({ id, label, ...props }) {
  return (
    <div>
      <label htmlFor={id} className="block text-sm font-semibold mb-1.5" style={{ color: 'var(--color-text)' }}>{label}</label>
      <input
        id={id}
        required
        className="block w-full px-4 py-2.5 rounded-lg text-sm border-2 transition-all duration-200 focus:outline-none"
        style={{ backgroundColor: 'var(--color-bg)', color: 'var(--color-text)', borderColor: 'var(--color-border)' }}
        {...props}
      />
    </div>
  );
}

export default function TwoFactorCard({ initiallyEnabled }) {
  const [enabled, setEnabled] = useState(initiallyEnabled);
  const [setup, setSetup] = useState(null);
  const [recoveryCodes, setRecoveryCodes] = useState(null);
  const [form, setForm] = useState(EMPTY);
  const [error, setError] = useState('');
  const [submitting, setSubmitting] = useState(false);

  const field = (key) => ({
    value: form[key],
    onChange: (e) => setForm((f) => ({ ...f, [key]: e.target.value })),
  });

  async function submit(e, action) {
    e.preventDefault();
    if (submitting) return;
    setError('');
    setSubmitting(true);
    try {
      await action();
      setForm(EMPTY);
    } catch (err) {
      setError(err.response?.data?.detail || err.response?.data?.errors?.[0] || 'Something went wrong. Try again.');
    } finally {
      setSubmitting(false);
    }
  }

  const start = async () => {
    const res = await apiClient.post(`${API}/setup`, { password: form.password });
    setSetup(res.data);
  };

  const confirm = async () => {
    const res = await apiClient.post(`${API}/confirm`, { code: form.code.trim() });
    setRecoveryCodes(res.data.recoveryCodes);
    setSetup(null);
    setEnabled(true);
  };

  const disable = async () => {
    await apiClient.post(`${API}/disable`, { password: form.password, code: form.code.trim() });
    setRecoveryCodes(null);
    setEnabled(false);
  };

  const button = (label) => (
    <button
      type="submit"
      disabled={submitting}
      className="px-6 py-2.5 rounded-lg text-sm font-semibold text-white transition-all duration-200 hover:shadow-lg disabled:opacity-70 disabled:cursor-not-allowed cursor-pointer"
      style={{ backgroundColor: 'var(--color-secondary)' }}
    >
      {submitting ? 'Please wait…' : label}
    </button>
  );

  return (
    <div className="rounded-2xl p-6 border" style={{ backgroundColor: 'var(--color-surface)', borderColor: 'var(--color-border)', boxShadow: '0 4px 24px -8px rgba(0,0,0,0.06)' }}>
      <h3 className="text-lg font-bold mb-1" style={{ color: 'var(--color-primary)', fontFamily: "'Playfair Display', serif" }}>Two-Factor Authentication</h3>
      <p className="text-sm mb-5" style={{ color: 'var(--color-text-subtle)' }}>
        {enabled
          ? 'Enabled. Logging in needs your password and a code from your authenticator app.'
          : 'Protect your account with a code from an authenticator app.'}
      </p>

      {error && (
        <div role="alert" className="mb-4 px-4 py-3 rounded-lg text-sm font-medium" style={{ backgroundColor: '#fee2e2', color: '#991b1b' }}>
          {error}
        </div>
      )}

      {recoveryCodes && (
        <div className="mb-5 px-4 py-3 rounded-lg text-sm" style={{ backgroundColor: 'var(--color-bg)', color: 'var(--color-text)', border: '1px solid var(--color-border)' }}>
          <p className="font-semibold mb-2">Save these recovery codes now. They will not be shown again.</p>
          <p className="mb-3" style={{ color: 'var(--color-text-subtle)' }}>
            Each one works once if you lose your phone. Your sessions were closed, so you will be asked to log in again shortly.
          </p>
          <ul className="grid grid-cols-1 sm:grid-cols-2 gap-1 font-mono">
            {recoveryCodes.map((code) => <li key={code}>{code}</li>)}
          </ul>
        </div>
      )}

      {!enabled && !setup && (
        <form onSubmit={(e) => submit(e, start)} className="space-y-4">
          <Field id="tf-password" label="Confirm your password" type="password" autoComplete="current-password" {...field('password')} />
          {button('Set up')}
        </form>
      )}

      {setup && (
        <form onSubmit={(e) => submit(e, confirm)} className="space-y-4">
          <p className="text-sm" style={{ color: 'var(--color-text)' }}>Scan this code with your authenticator app, or type the key by hand.</p>
          <div className="inline-block p-3 rounded-lg" style={{ backgroundColor: '#ffffff' }}>
            <QRCodeSVG value={setup.otpauthUri} size={168} title="QR code for your authenticator app" />
          </div>
          <p className="font-mono text-sm break-all" style={{ color: 'var(--color-text)' }}>{setup.secret}</p>
          <Field id="tf-code" label="6-digit code" inputMode="numeric" autoComplete="one-time-code" {...field('code')} />
          {button('Enable')}
        </form>
      )}

      {enabled && (
        <form onSubmit={(e) => submit(e, disable)} className="space-y-4">
          <Field id="tf-off-password" label="Password to disable" type="password" autoComplete="current-password" {...field('password')} />
          <Field id="tf-off-code" label="Authenticator or recovery code" autoComplete="one-time-code" {...field('code')} />
          {button('Disable')}
        </form>
      )}
    </div>
  );
}
