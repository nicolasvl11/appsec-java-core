import { useEffect, useRef } from 'react';
import { useNavigate, useSearchParams } from 'react-router-dom';
import { authService } from '../services/authService';

export default function OAuth2Redirect() {
  const [params] = useSearchParams();
  const navigate = useNavigate();

  const code = params.get('code');
  // The code works only once, and StrictMode runs effects twice in development.
  const exchanged = useRef(false);

  useEffect(() => {
    if (!code) {
      navigate('/login', { replace: true });
      return;
    }
    if (exchanged.current) return;
    exchanged.current = true;

    authService.exchangeOAuth2Code(code)
      .then((res) => {
        authService.saveToken(res.data.token);
        authService.saveRefreshToken(res.data.refreshToken);
        navigate('/dashboard', { replace: true });
      })
      .catch(() => navigate('/login', { replace: true }));
  }, [navigate, code]);

  return (
    <div
      className="min-h-screen flex items-center justify-center"
      style={{ backgroundColor: 'var(--color-bg)' }}
    >
      <div className="flex flex-col items-center gap-4">
        <svg className="animate-spin" width="28" height="28" viewBox="0 0 24 24" fill="none" aria-hidden="true" style={{ color: 'var(--color-secondary)' }}>
          <circle cx="12" cy="12" r="10" stroke="currentColor" strokeWidth="3" strokeOpacity="0.25" />
          <path d="M12 2a10 10 0 0 1 10 10" stroke="currentColor" strokeWidth="3" strokeLinecap="round" />
        </svg>
        <p className="text-sm font-medium" style={{ color: 'var(--color-text-subtle)' }}>
          Completing login…
        </p>
      </div>
    </div>
  );
}
