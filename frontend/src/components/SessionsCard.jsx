import { useEffect, useState } from 'react';
import apiClient from '../services/apiClient';

const API = '/api/v1/users/me/sessions';

const match = (text, options) => options.find(([pattern]) => pattern.test(text))?.[1];

/** Short name such as "Firefox on Windows". The header can be forged, so it is only a hint. */
function deviceName(userAgent) {
  if (!userAgent) return 'Unknown device';
  const browser = match(userAgent, [[/Edg/, 'Edge'], [/OPR/, 'Opera'], [/Firefox|FxiOS/, 'Firefox'], [/Chrome|CriOS/, 'Chrome'], [/Safari/, 'Safari']]);
  const system = match(userAgent, [[/Android/, 'Android'], [/iPhone|iPad/, 'iOS'], [/Windows/, 'Windows'], [/Mac OS/, 'macOS'], [/Linux/, 'Linux']]);
  if (browser && system) return `${browser} on ${system}`;
  return browser ?? system ?? userAgent.slice(0, 40);
}

const formatTime = (iso) => new Date(iso).toLocaleString(undefined, { dateStyle: 'medium', timeStyle: 'short' });

export default function SessionsCard() {
  const [sessions, setSessions] = useState(null);
  const [error, setError] = useState('');

  useEffect(() => {
    apiClient.get(API)
      .then((res) => setSessions(res.data))
      .catch(() => setError('Failed to load sessions'));
  }, []);

  async function close(id) {
    setError('');
    try {
      await apiClient.delete(`${API}/${id}`);
    } catch (err) {
      // 404 means that it was already closed.
      if (err.response?.status !== 404) {
        setError('Failed to close the session');
        return;
      }
    }
    setSessions((list) => list.filter((s) => s.id !== id));
  }

  return (
    <div className="rounded-2xl p-6 border" style={{ backgroundColor: 'var(--color-surface)', borderColor: 'var(--color-border)', boxShadow: '0 4px 24px -8px rgba(0,0,0,0.06)' }}>
      <h3 className="text-lg font-bold mb-1" style={{ color: 'var(--color-primary)', fontFamily: "'Playfair Display', serif" }}>Active Sessions</h3>
      <p className="text-sm mb-5" style={{ color: 'var(--color-text-subtle)' }}>
        Close any session you do not recognise and change your password. A closed session can keep working for up to 15 minutes.
      </p>

      {error && (
        <div role="alert" className="mb-4 px-4 py-3 rounded-lg text-sm font-medium" style={{ backgroundColor: '#fee2e2', color: '#991b1b' }}>
          {error}
        </div>
      )}

      <ul className="space-y-3">
        {sessions?.map((s) => (
          <li key={s.id} className="flex items-center justify-between gap-4 rounded-xl p-4" style={{ backgroundColor: 'var(--color-bg)', border: '1px solid var(--color-border)' }}>
            <div className="min-w-0">
              <p className="text-sm font-semibold truncate" style={{ color: 'var(--color-text)' }}>{deviceName(s.userAgent)}</p>
              <p className="text-xs" style={{ color: 'var(--color-text-subtle)' }}>
                {s.ip ?? 'Unknown address'} · last used {formatTime(s.lastUsedAt)}
              </p>
            </div>
            <button
              type="button"
              onClick={() => close(s.id)}
              aria-label={`Close session: ${deviceName(s.userAgent)}, ${s.ip ?? 'unknown address'}`}
              className="px-4 py-2 rounded-lg text-sm font-semibold border-2 cursor-pointer hover:opacity-70"
              style={{ borderColor: 'var(--color-border)', color: 'var(--color-text)' }}
            >
              Close
            </button>
          </li>
        ))}
      </ul>
    </div>
  );
}
